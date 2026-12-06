package com.seabathy.bathypicker.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * A survey much finer than the output keeps the shallowest value under each output pixel, so a
 * small shoal isn't averaged or smoothed into the seabed around it; and a block painted in parts
 * (to keep memory down) gives the same pixels as one painted whole. Made-up survey, offline.
 */
class ShoalestReductionTest {

    private lateinit var dir: File
    private lateinit var pool: ExecutorService

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("shoalest").toFile()
        pool = Executors.newFixedThreadPool(4)
    }

    @After
    fun tearDown() {
        Builder.maxWindowPx = 8L shl 20
        pool.shutdownNow()
        dir.deleteRecursively()
    }

    private val box = doubleArrayOf(150.000, -30.004, 150.004, -30.000)
    private val r = 0.00002                       // about 2.2 m a pixel
    private val west = 149.9995
    private val north = -29.9995
    // A shoal 2 x 2 pixels (about 4 m across) on a flat seabed, onto a 10 m grid.
    private val shoalLng = 150.00212
    private val shoalLat = -30.00192

    private fun isShoal(x: Int, y: Int) = x in 130..131 && y in 120..121

    /** A plan laying one survey (values from [value], [sign] as in surveys.json) onto a 10 m grid. */
    private fun plan(resampling: String, sign: Int, value: (Int, Int) -> Float): Planner.Plan {
        val file = File(dir, "survey-${System.nanoTime()}.tif")
        FakeNet.tiff(file, 250, 250, west, north, r, r, 3.4e38f) { x, y -> value(x, y) }
        val sf = Surveys.SFile()
        sf.url = file.toURI().toString()
        sf.crs = "EPSG:4326"
        sf.proj = Proj.parse(sf.crs)
        sf.bbox = doubleArrayOf(west, north - 250 * r, west + 250 * r, north)
        sf.cells = listOf(sf.bbox)
        val survey = Surveys.Survey()
        survey.id = "s"
        survey.name = "Made-up survey"
        survey.resM = 2.2
        survey.sign = sign
        survey.shiftM = 0.0
        survey.bbox = sf.bbox
        survey.files = listOf(sf)
        val plan = Planner.Plan()
        plan.p = Planner.parse(box, null, "wgs84", "auto", resampling)
        plan.crs = "wgs84"
        plan.resM = 10.0
        plan.finestM = 2.2
        plan.filename = "t.tif"
        plan.chosen.add(survey)
        plan.surveyTiffs[sf.url] = RemoteTiff.open(sf.url, null)
        return plan
    }

    /** Builds the plan and returns a reader of the finished file's pixels (x, y). */
    private fun build(plan: Planner.Plan): Pair<RemoteTiff, (Int, Int) -> Float> {
        val job = Job().also { assertTrue(it.start()) }
        val out = File(dir, "out-${System.nanoTime()}.tif")
        val b = Builder(plan, job, TileSource(pool, 64L shl 20), pool)
        b.workDir = dir
        RandomAccessFile(out, "rw").use { raf -> b.run(raf.channel, raf.channel) }
        val t = RemoteTiff.open(out.toURI().toString(), null)
        val L = t.levels[0]
        return t to { x, y ->
            val idx = t.tileRow(L, y / L.tileH, null)
            val tx = x / L.tileW
            val raw = Http.range(t.url, idx[0][tx], idx[1][tx].toInt(), null)
            t.decode(L, raw, 0, raw.size)[(y % L.tileH) * L.tileW + (x % L.tileW)]
        }
    }

    private fun at(built: Pair<RemoteTiff, (Int, Int) -> Float>, lon: Double, lat: Double): Float {
        val t = built.first
        return built.second(((lon - t.gt[0]) / t.gt[1]).toInt(), ((lat - t.gt[3]) / t.gt[5]).toInt())
    }

    @Test
    fun `a shoal smaller than the output pixel keeps its depth`() {
        val built = build(plan("auto", 1) { x, y -> if (isShoal(x, y)) -2f else -15f })
        assertEquals(-2f, at(built, shoalLng, shoalLat), 1e-4f)
        assertEquals(-15f, at(built, 150.001, -30.001), 1e-4f)
    }

    @Test
    fun `a positive-down survey flipped by its sign keeps its shallowest value too`() {
        val built = build(plan("auto", -1) { x, y -> if (isShoal(x, y)) 2f else 15f })
        assertEquals(-2f, at(built, shoalLng, shoalLat), 1e-4f)
        assertEquals(-15f, at(built, 150.001, -30.001), 1e-4f)
    }

    @Test
    fun `the AusSeabed build keeps the shoal although it resamples with cubic`() {
        val smoothed = build(plan("cubic", 1) { x, y -> if (isShoal(x, y)) -2f else -15f })
        val v = at(smoothed, shoalLng, shoalLat)
        assertTrue("cubic alone smooths the shoal away ($v)", v < -10f)

        val p = plan("cubic", 1) { x, y -> if (isShoal(x, y)) -2f else -15f }
        p.shoalest = true
        assertEquals(-2f, at(build(p), shoalLng, shoalLat), 1e-4f)
    }

    @Test
    fun `a block painted in parts gives the same pixels as one painted whole`() {
        val value = { x: Int, y: Int -> if (isShoal(x, y)) -2f else -15f - 0.01f * x - 0.02f * y }
        val whole = build(plan("auto", 1, value))
        Builder.maxWindowPx = 5_000
        val parts = build(plan("auto", 1, value))
        val L = whole.first.levels[0]
        assertEquals(L.width, parts.first.levels[0].width)
        assertEquals(L.height, parts.first.levels[0].height)
        for (y in 0 until L.height) for (x in 0 until L.width) {
            assertEquals("pixel $x, $y", whole.second(x, y), parts.second(x, y), 0f)
        }
    }
}
