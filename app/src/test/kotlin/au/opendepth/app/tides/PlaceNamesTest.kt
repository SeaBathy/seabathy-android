package au.opendepth.app.tides

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.roundToInt

/** The built-in place names that suggest a name for a new tide spot, offline. */
class PlaceNamesTest {

    private fun list(vararg places: Triple<Double, Double, String>, magic: Int = 0x5342504E): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { d ->
            d.writeInt(magic)
            d.writeInt(1)
            d.writeInt(places.size)
            for ((lat, lng, name) in places.sortedWith(compareBy({ it.first }, { it.second }))) {
                d.writeInt((lat * 1e4).roundToInt())
                d.writeInt((lng * 1e4).roundToInt())
                val b = name.toByteArray(Charsets.UTF_8)
                d.writeByte(b.size)
                d.write(b)
            }
        }
        return out.toByteArray()
    }

    private val sample = list(
        Triple(-20.2680, 148.7180, "Airlie Beach"),
        Triple(-20.2850, 148.7880, "Shute Harbour"),
        Triple(-19.7500, 149.9200, "Hardy Reef"),
        Triple(-17.0000, 179.9900, "East of the line"),
        Triple(-17.0000, -179.9900, "West of the line"),
    )

    private fun nearest(lat: Double, lng: Double, bytes: ByteArray = sample) = PlaceNames.nearest(ByteArrayInputStream(bytes), lat, lng)

    @Test
    fun `the nearest named place is suggested`() {
        assertEquals("Shute Harbour", nearest(-20.290, 148.780))
        assertEquals("Airlie Beach", nearest(-20.262, 148.722))
        assertEquals("Hardy Reef", nearest(-19.760, 149.930))
    }

    @Test
    fun `nothing within 20 km gives no name`() {
        assertNull(nearest(-19.0, 151.0))
        assertNull(nearest(-21.0, 148.75)) // about 80 km south
    }

    @Test
    fun `the 180 degree line is crossed`() {
        assertEquals("West of the line", nearest(-17.0, -179.995))
        assertEquals("East of the line", nearest(-17.0, 179.995))
    }

    @Test
    fun `a wrong or cut-short file gives no name`() {
        assertNull(nearest(-20.268, 148.718, list(Triple(-20.268, 148.718, "Airlie Beach"), magic = 1)))
        val cut = sample.copyOf(sample.size - 3)
        // Cut inside the last place: everything before it was read, but the read ends early.
        assertNull(nearest(-17.0, -179.99, cut))
        assertNull(nearest(Double.NaN, 148.7))
    }

    @Test
    fun `the shipped list names spots along the coast`() {
        val file = listOf(File("src/main/assets/${PlaceNames.ASSET}"), File("app/src/main/assets/${PlaceNames.ASSET}")).first { it.exists() }
        val bytes = file.readBytes()
        // Whitsundays, Gold Coast, Hobart, Sydney Harbour, Auckland, Honolulu.
        for ((lat, lng) in listOf(-20.27 to 148.72, -28.00 to 153.43, -42.88 to 147.33, -33.85 to 151.25, -36.84 to 174.77, 21.30 to -157.86)) {
            assertNotNull("no name at $lat, $lng", nearest(lat, lng, bytes))
        }
        // Mid-ocean: nothing.
        assertNull(nearest(-30.0, -120.0, bytes))
    }
}
