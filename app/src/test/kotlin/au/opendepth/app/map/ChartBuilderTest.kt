package au.opendepth.app.map

import au.opendepth.app.model.ChartFineLines
import au.opendepth.app.model.ChartSpec
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.hypot

class ChartBuilderTest {

    /** Cells about 11 m apart, off Hardy Reef in the Whitsundays. */
    private val placement = object : DepthContours.Placement {
        override fun lng(x: Double) = 149.20 + x * 1e-4
        override fun lat(y: Double) = -19.74 - y * 1e-4
        override fun col(lng: Double) = (lng - 149.20) / 1e-4
        override fun row(lat: Double) = (-19.74 - lat) / 1e-4
    }

    /** A reef that dries in the middle, sloping off to 40 m. */
    private fun reef(cols: Int = 60, rows: Int = 50): DepthContours.Grid {
        val values = FloatArray(cols * rows) { i ->
            val r = hypot(i % cols - cols / 2.0, i / cols - rows / 2.0)
            (1.0 - r * 1.6).coerceAtLeast(-40.0).toFloat()
        }
        return DepthContours.Grid(values, cols, rows, "test", placement)
    }

    private fun tempFile(): File = Files.createTempDirectory("chart").toFile().resolve("chart.geojson")

    private fun features(file: File): List<JsonObject> =
        JsonParser.parseString(file.readText()).asJsonObject.getAsJsonArray("features").map { it.asJsonObject }

    private fun kind(feature: JsonObject) = feature.getAsJsonObject("properties").get("k").asString

    @Test
    fun `a chart in the soft style has coloured water, labelled lines and land`() {
        val out = tempFile()
        val result = ChartBuilder.build(reef(), ChartSpec(lines = "5"), cellMetres = 11.0, out = out)
        val features = features(out)
        val areas = features.filter { kind(it) == "a" }
        val lines = features.filter { kind(it) == "l" }
        assertTrue(areas.isNotEmpty())
        assertTrue(lines.isNotEmpty())
        val colours = areas.map { it.getAsJsonObject("properties").get("c").asString }.toSet()
        assertTrue("#FFEF73" in colours) // land
        assertTrue("#9CCD00" in colours) // the drying strip
        assertTrue("#FFFFFF" in colours) // deep water
        val labels = lines.map { it.getAsJsonObject("properties").get("t").asString }.toSet()
        assertTrue(labels.containsAll(listOf("5", "10", "20")))
        assertEquals(lines.size, result.lines)
        assertTrue(result.bounds.west >= 149.2 && result.bounds.east <= 149.21)
        assertTrue(result.bounds.north <= -19.74 && result.bounds.south >= -19.75)
    }

    @Test
    fun `soundings are written when asked for, and never on land`() {
        val out = tempFile()
        val result = ChartBuilder.build(reef(), ChartSpec(lines = "10", soundings = true), cellMetres = 11.0, out = out)
        val soundings = features(out).filter { kind(it) == "s" }
        assertEquals(result.soundings, soundings.size)
        assertTrue(soundings.isNotEmpty())
        soundings.forEach { assertTrue(it.getAsJsonObject("properties").get("d").asDouble > 0) }
    }

    @Test
    fun `fine lines that wait for zooming in get colour areas for both`() {
        val out = tempFile()
        ChartBuilder.build(reef(), ChartSpec(fineLines = ChartFineLines.CLOSE), cellMetres = 11.0, out = out)
        val zooms = features(out).filter { kind(it) == "a" }.map { it.getAsJsonObject("properties").get("z").asInt }.toSet()
        assertEquals(setOf(ChartBuilder.ZOOMED_OUT, ChartBuilder.ZOOMED_IN), zooms)
    }

    @Test
    fun `a stopped chart leaves no file`() {
        val out = tempFile()
        var asks = 0
        try {
            ChartBuilder.build(reef(), ChartSpec(), cellMetres = 11.0, out = out, cancelled = { ++asks > 3 })
            fail("it did not stop")
        } catch (expected: ChartBuilder.Stopped) {
        }
        assertFalse(out.exists())
        assertFalse(File(out.parentFile, out.name + ".part").exists())
    }

    @Test
    fun `an area with no water says so`() {
        val land = DepthContours.Grid(FloatArray(100) { 3f }, 10, 10, "land", placement)
        try {
            ChartBuilder.build(land, ChartSpec(), cellMetres = 11.0, out = tempFile())
            fail("land made a chart")
        } catch (expected: ChartLevels.SpecError) {
            assertTrue(expected.message!!.contains("no water"))
        }
    }

    @Test
    fun `smoothing never makes the water deeper`() {
        val values = reef().values
        val smooth = ChartBuilder.smoothed(values, 60, 50, passes = 3)
        for (i in values.indices) assertTrue(smooth[i] >= values[i])
        // ...but it does smooth the deep side.
        assertTrue(smooth.indices.any { smooth[it] > values[it] })
    }
}
