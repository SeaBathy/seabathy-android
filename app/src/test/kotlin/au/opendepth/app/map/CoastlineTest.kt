package au.opendepth.app.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class CoastlineTest {

    /** A `.land` file with one polygon: [rings] of (lon, lat) points, as AT5 Chart Maker's make_land.py writes. */
    private fun landFile(vararg rings: List<Pair<Double, Double>>): ByteArray {
        val out = ByteArrayOutputStream()
        fun int32(v: Int) { for (s in 0..24 step 8) out.write((v shr s) and 0xFF) }
        fun varint(buf: ByteArrayOutputStream, value: Long) {
            var v = value
            while (v >= 0x80) { buf.write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7 }
            buf.write(v.toInt())
        }
        fun zz(v: Long) = (v shl 1) xor (v shr 63)
        val payload = ByteArrayOutputStream()
        varint(payload, rings.size.toLong())
        for (r in rings) {
            varint(payload, r.size.toLong())
            var px = 0L
            var py = 0L
            for ((lon, lat) in r) {
                val x = Math.round(lon * 1e7)
                val y = Math.round(lat * 1e7)
                varint(payload, zz(x - px)); varint(payload, zz(y - py))
                px = x; py = y
            }
        }
        val all = rings.flatMap { it }
        out.write("S2ALAND1".toByteArray())
        int32(1)
        int32(Math.round(all.minOf { it.first } * 1e7).toInt())
        int32(Math.round(all.minOf { it.second } * 1e7).toInt())
        int32(Math.round(all.maxOf { it.first } * 1e7).toInt())
        int32(Math.round(all.maxOf { it.second } * 1e7).toInt())
        int32(payload.size())
        out.write(payload.toByteArray())
        return out.toByteArray()
    }

    private fun isLand(data: Coastline.Data, lon: Double, lat: Double) = data.isLand(Coastline.worldX(lon), Coastline.worldY(lat))

    @Test
    fun `reads an island with a lake in it`() {
        val island = listOf(148.0 to -20.0, 149.0 to -20.0, 149.0 to -21.0, 148.0 to -21.0, 148.0 to -20.0)
        val lake = listOf(148.4 to -20.4, 148.6 to -20.4, 148.6 to -20.6, 148.4 to -20.6, 148.4 to -20.4)
        val data = Coastline.parse(landFile(island, lake))
        assertEquals(2, data.rings.size)
        assertTrue(isLand(data, 148.2, -20.2))
        assertFalse(isLand(data, 148.5, -20.5))   // in the lake
        assertFalse(isLand(data, 150.0, -20.5))   // at sea
        assertEquals(1, data.near(148.1, -20.3, 148.2, -20.2).size.coerceAtMost(1))
        assertTrue(data.near(160.0, -30.0, 161.0, -29.0).isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `refuses a file that isn't a coastline`() {
        Coastline.parse("NOTALAND00000000".toByteArray())
    }

    @Test
    fun `the bundled coastline knows land from sea`() {
        val file = File("src/main/assets/${Coastline.ASSET}")
        if (!file.exists()) return
        val data = Coastline.parse(file.readBytes())
        assertTrue(data.rings.size > 1000)
        // Hobart's city centre and Mackay's are land; Hardy Reef, off the Whitsundays, and the Coral Sea are not.
        assertTrue(isLand(data, 147.3257, -42.8826))
        assertTrue(isLand(data, 149.1866, -21.1434))
        assertFalse(isLand(data, 150.0, -19.75))
        assertFalse(isLand(data, 152.0, -18.0))
    }
}
