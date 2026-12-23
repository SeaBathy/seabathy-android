package com.seabathy.bathypicker.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** WA's Department of Transport's BAG surveys: the part in a box is copied out of the file, and which are newer than a saved area. */
class BagTest {
    private lateinit var dir: File
    private lateinit var pool: ExecutorService

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("bag").toFile()
        pool = Executors.newFixedThreadPool(4)
    }

    @After
    fun tearDown() {
        pool.shutdownNow()
        dir.deleteRecursively()
    }

    private val width = 400
    private val height = 300
    private val offset = 5888L

    /** A file as they are published: a header, depths from the south row up, then the uncertainties. */
    private fun survey(cell: Double = 5.0): Surveys.SFile {
        val bytes = offset + 8L * width * height
        val b = ByteBuffer.allocate(bytes.toInt()).order(ByteOrder.LITTLE_ENDIAN)
        b.position(offset.toInt())
        for (r in 0 until height) for (c in 0 until width) b.putFloat(if (c < 20) Bag.NODATA else -(r + c / 1000f))
        val file = File(dir, "survey.bag").apply { writeBytes(b.array()) }
        return Surveys.SFile().apply {
            url = file.toURI().toString()
            this.bytes = bytes
            crs = "EPSG:7850"
            proj = Proj.parse(crs)
            bag = Bag.Layout().apply {
                width = this@BagTest.width
                height = this@BagTest.height
                offset = this@BagTest.offset
                x0 = 400_000.0
                y0 = 6_250_000.0
                this.cell = cell
            }
            bbox = box(0, 0, width, height, this)
            cells = listOf(bbox)
        }
    }

    /** The box in degrees round the middles of the cells given. */
    private fun box(c0: Int, r0: Int, c1: Int, r1: Int, f: Surveys.SFile): DoubleArray {
        val a = lonLat(f, c0, r0)
        val b = lonLat(f, c1, r1)
        return doubleArrayOf(minOf(a[0], b[0]), minOf(a[1], b[1]), maxOf(a[0], b[0]), maxOf(a[1], b[1]))
    }

    /** The middle of a cell in degrees, by stepping towards it (Proj only goes the other way). */
    private fun lonLat(f: Surveys.SFile, c: Int, r: Int): DoubleArray {
        val at = doubleArrayOf(116.0, -33.9)
        val p = DoubleArray(2)
        repeat(30) {
            f.proj.forward(at[0], at[1], p)
            at[0] += (f.bag.x0 + c * f.bag.cell - p[0]) / 92_000
            at[1] += (f.bag.y0 + r * f.bag.cell - p[1]) / 111_000
        }
        return at
    }

    private fun save(f: Surveys.SFile, box: DoubleArray, res: Double, counter: AtomicLong = AtomicLong()) =
        Bag.save(f, box, res, File(dir, "cut.tif"), pool, { false }, counter) { }

    private fun at(t: RemoteTiff, f: Surveys.SFile, c: Int, r: Int): Float {
        val x = Math.floor((f.bag.x0 + c * f.bag.cell - t.gt[0]) / t.gt[1]).toInt()
        val y = Math.floor((f.bag.y0 + r * f.bag.cell - t.gt[3]) / t.gt[5]).toInt()
        val raw = File(java.net.URI(t.url)).readBytes()
        val level = t.levels[0]
        val data = raw.size - 4 * level.width * level.height
        return ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).getFloat(data + 4 * (y * level.width + x))
    }

    @Test
    fun `the part in the box is copied with every depth in its place`() {
        val f = survey()
        val count = AtomicLong()
        val t = RemoteTiff.open(save(f, box(100, 50, 180, 90, f), 5.0, count)!!.url, null)
        assertEquals(7850, t.epsg)
        assertEquals(5.0, t.gt[1], 1e-9)
        assertTrue(t.hasNodata && t.isNodata(Bag.NODATA))
        for ((c, r) in listOf(100 to 50, 180 to 90, 137 to 71)) assertEquals(-(r + c / 1000f), at(t, f, c, r), 1e-4f)
        // Only a little more than the box: not the file.
        assertTrue(t.levels[0].width in 81..95 && t.levels[0].height in 41..55)
        assertTrue(count.get() < 60L * width * 4)
    }

    @Test
    fun `a coarser build reads every so many cells and keeps them in place`() {
        val f = survey(cell = 1.0)
        val t = RemoteTiff.open(save(f, box(60, 40, 260, 200, f), 4.2)!!.url, null)
        assertEquals(4.0, t.gt[1], 1e-9)
        // A cell of the copy holds the depth at its middle.
        val x = t.gt[0] + 10.5 * t.gt[1]
        val y = t.gt[3] + 7.5 * t.gt[5]
        val c = Math.round((x - f.bag.x0) / 1.0).toInt()
        val r = Math.round((y - f.bag.y0) / 1.0).toInt()
        assertEquals(-(r + c / 1000f), at(t, f, c, r), 1e-4f)
    }

    @Test
    fun `the engine reads the copy's rows and its gaps as no data`() {
        val f = survey()
        val t = RemoteTiff.open(save(f, box(0, 0, 60, 40, f), 5.0)!!.url, null)
        val level = t.levels[0]
        val index = t.tileRow(level, 0, null)
        val raw = File(java.net.URI(t.url)).readBytes()
        val first = t.pack(level, 0, raw, 0, null).let { t.decode(level, it, 0, it.size) }
        assertNotNull(index)
        assertTrue(t.isNodata(first[0]))
    }

    @Test
    fun `only the columns with data cells are read, and the rest is no data`() {
        val f = survey()
        f.cells = listOf(box(200, 100, 220, 120, f))
        val count = AtomicLong()
        val t = RemoteTiff.open(save(f, box(30, 20, 380, 280, f), 5.0, count)!!.url, null)
        for ((c, r) in listOf(200 to 100, 220 to 120, 185 to 110, 235 to 90)) assertEquals(-(r + c / 1000f), at(t, f, c, r), 1e-4f)
        assertEquals(Bag.NODATA, at(t, f, 300, 200), 0f)
        assertEquals(Bag.NODATA, at(t, f, 40, 110), 0f)
        // Less than half of the rows in the box, and what the estimate says is what comes.
        assertTrue(count.get() < 130L * width * 4)
        val s = Surveys.Survey().apply { files = listOf(f) }
        assertEquals(Bag.readBytes(s, box(30, 20, 380, 280, f), 5.0), count.get().toDouble(), 0.0)
    }

    @Test
    fun `a file published again is not read as depths, and nothing is left behind`() {
        val f = survey()
        f.bytes -= 4
        assertThrows(IOException::class.java) { save(f, box(100, 50, 180, 90, f), 5.0) }
        assertFalse(File(dir, "cut.tif").exists())
        assertNull(save(survey(), doubleArrayOf(150.0, -30.0, 150.1, -29.9), 5.0))
    }

    private fun entry(id: String, added: String, res: Double = 5.0, url: String = "${Bag.HOST}$id.bag", extra: String = "") =
        """{"id":"$id","name":"$id LiDAR","kind":"bag","year":2024,"res_m":$res,"added":"$added",$extra
        "files":[{"url":"$url","bytes":10000000,"crs":"EPSG:7850","bbox":[115.0,-34.0,115.2,-33.8],
        "bag":{"width":1000,"height":1000,"offset":5888,"x0":315000.0,"y0":6240000.0,"cell":5.0}}],
        "bbox":[115.0,-34.0,115.2,-33.8],"licence":"CC BY 4.0"}"""

    private fun list(vararg e: String) =
        Surveys.parse("""{"schema":"bathypicker-surveys/v1","built":"2026-12-23","surveys":[${e.joinToString(",")}]}""", "test")!!

    @Test
    fun `only files on the department's own server with a layout that fits are listed`() {
        assertEquals(Surveys.BAG, list(entry("a", "2026-12-23")).list.single().kind)
        assertTrue(Surveys.parse(
            """{"schema":"bathypicker-surveys/v1","built":"2026-12-23","surveys":[${entry("a", "x", url = "https://example.com/a.bag")},
            ${entry("b", "x").replace("\"width\":1000", "\"width\":100000")}]}""", "test")?.list.orEmpty().isEmpty())
    }

    @Test
    fun `newer means added since the list the file was made from, and used by a build`() {
        val s = list(
            entry("old", "2026-11-01"), entry("same", "2026-12-23"), entry("new", "2027-01-10"),
            entry("coarse", "2027-01-10", res = 30.0), entry("off", "2027-01-10", extra = "\"default_off\":true,")
        )
        val here = doubleArrayOf(115.05, -33.95, 115.1, -33.9)
        fun newer(since: String, sameDay: Boolean, sources: String = "") = s.newer(here, since, sameDay, sources).map { it.id }
        assertEquals(listOf("new"), newer("2026-12-23", false))
        assertEquals(setOf("same", "new"), newer("2026-12-23", true).toSet())
        assertEquals(emptyList<String>(), newer("2026-12-23", false, "  new LiDAR (2024), 5 m"))
        assertEquals(emptyList<String>(), newer("2027-01-10", false))
        assertTrue(s.newer(doubleArrayOf(120.0, -34.0, 120.1, -33.9), "2020-01-01", true, "").isEmpty())
    }
}
