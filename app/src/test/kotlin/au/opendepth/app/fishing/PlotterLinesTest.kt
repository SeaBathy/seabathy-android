package au.opendepth.app.fishing

import au.opendepth.app.conditions.ConditionsFeature
import au.opendepth.app.conditions.GeoGrid
import au.opendepth.app.conditions.SatelliteCredits
import au.opendepth.app.conditions.SatelliteGrid
import au.opendepth.app.conditions.SatelliteKind
import au.opendepth.app.map.DepthContours
import au.opendepth.app.nav.DepthUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlotterLinesTest {

    private val placement = object : DepthContours.Placement {
        override fun lng(x: Double) = 153.0 + x * 1e-3
        override fun lat(y: Double) = -27.0 - y * 1e-3
        override fun col(lng: Double) = (lng - 153.0) / 1e-3
        override fun row(lat: Double) = (-27.0 - lat) / 1e-3
    }

    @Test
    fun `a contour is traced at exactly the depth asked for, in degrees`() {
        // Deepening 1 m a column eastward, from 5 m to 54 m.
        val cols = 50
        val rows = 20
        val values = FloatArray(cols * rows) { i -> -(5f + i % cols) }
        val lines = PlotterLines.contourAt(values, cols, rows, 20.0, placement)
        assertEquals(1, lines.size)
        val line = lines.single()
        // Column 15 is 20 m deep: the line runs north-south along it.
        for (i in line.indices step 2) assertEquals(153.015, line[i], 1e-9)
        assertEquals(-27.0, line.maxOf { if (it < 0) it else Double.NEGATIVE_INFINITY }, 1e-9)
        // No water that deep: nothing.
        assertTrue(PlotterLines.contourAt(values, cols, rows, 80.0, placement).isEmpty())
        assertTrue(PlotterLines.contourAt(values, cols, rows, 0.0, placement).isEmpty())
    }

    @Test
    fun `depths are typed in the depth unit and kept as metres`() {
        assertEquals(listOf(10.0, 20.0, 30.0), PlotterLines.parseDepths("30, 10;20 20 nonsense", DepthUnit.METRES))
        assertEquals(listOf(20.0, 40.0), PlotterLines.parseDepths("20m 40 m", DepthUnit.METRES))
        val feet = PlotterLines.parseDepths("60 ft, 100", DepthUnit.FEET)
        assertEquals(18.288, feet[0], 1e-5)
        assertEquals(30.48, feet[1], 1e-5)
        assertEquals("60, 100", PlotterLines.depthsText(feet, DepthUnit.FEET))
        assertTrue(PlotterLines.parseDepths("", DepthUnit.METRES).isEmpty())
        assertEquals(PlotterLines.MAX_DEPTHS, PlotterLines.parseDepths((1..40).joinToString(","), DepthUnit.METRES).size)
    }

    @Test
    fun `suggested depths are a few round numbers within the water on screen`() {
        assertEquals(listOf(10.0, 20.0, 30.0, 40.0), PlotterLines.suggestDepths(4.0, 48.0, DepthUnit.METRES))
        assertEquals(listOf(200.0, 400.0, 600.0, 800.0), PlotterLines.suggestDepths(120.0, 900.0, DepthUnit.METRES))
        assertTrue(PlotterLines.suggestDepths(20.0, 20.0, DepthUnit.METRES).isEmpty())
        assertEquals("20 m contour", PlotterLines.contourName(20.0, DepthUnit.METRES))
        assertEquals("60 ft contour", PlotterLines.contourName(18.288, DepthUnit.FEET))
    }

    @Test
    fun `the sea conditions' lines are named for a plotter`() {
        val json = """{"type":"FeatureCollection","features":[
            {"type":"Feature","properties":{"kind":"temp","label":"21.5°"},"geometry":{"type":"LineString","coordinates":[[153.1,-27.1],[153.2,-27.2]]}},
            {"type":"Feature","properties":{"kind":"minor","label":"21.25°"},"geometry":{"type":"LineString","coordinates":[[153.1,-27.1],[153.2,-27.2]]}},
            {"type":"Feature","properties":{"kind":"band","label":"22.0°C"},"geometry":{"type":"LineString","coordinates":[[153.1,-27.1],[153.2,-27.2]]}},
            {"type":"Feature","properties":{"kind":"cold_light","label":"-20 cm"},"geometry":{"type":"LineString","coordinates":[[153.1,-27.1],[153.2,-27.2]]}},
            {"type":"Feature","properties":{"kind":"warm","label":"W +25 cm"},"geometry":{"type":"Point","coordinates":[153.3,-27.3]}},
            {"type":"Feature","properties":{"kind":"temp","label":"20°"},"geometry":{"type":"LineString","coordinates":[[153.1,-27.1]]}}
        ]}"""
        val (lines, points) = PlotterLines.seaLines(json, "°C")
        assertEquals(listOf("21.5 °C", "21.25 °C", "Band edge 22.0 °C", "Cold eddy edge -20 cm"), lines.map { it.name })
        assertEquals(153.2, lines[0].points[2], 1e-9)
        assertEquals(-27.2, lines[0].points[3], 1e-9)
        assertEquals("Warm eddy +25 cm", points.single().name)
        assertEquals(-27.3, points.single().lat, 1e-9)
        assertEquals(153.3, points.single().lng, 1e-9)
        assertTrue(PlotterLines.seaLines("not json", "°C").first.isEmpty())
    }

    @Test
    fun `fronts are named with their grade, and the difference on majors`() {
        fun line(kind: String, label: String) =
            """{"type":"Feature","properties":{"kind":"$kind","label":"$label"},"geometry":{"type":"LineString","coordinates":[[153.1,-27.1],[153.2,-27.2]]}}"""
        val json = """{"type":"FeatureCollection","features":[""" + listOf(
            line("front1", "1.4°"), line("front2", ""), line("front3", ""), line("chl1", "×2.3"), line("chl2", ""), line("chl3", "")
        ).joinToString(",") + "]}"
        assertEquals(
            listOf(
                "Temperature front 1.4 °C (major)", "Temperature front (medium)", "Temperature front (minor)",
                "Chlorophyll front ×2.3 (major)", "Chlorophyll front (medium)", "Chlorophyll front (minor)"
            ),
            PlotterLines.seaLines(json, "°C").first.map { it.name }
        )
        assertEquals("Temperature front 2.5 °F (major)", PlotterLines.seaLines(
            """{"type":"FeatureCollection","features":[${line("front1", "2.5°")}]}""", "°F"
        ).first.single().name)
    }

    private fun picture(kind: SatelliteKind, source: String? = null) =
        SatelliteGrid(kind, GeoGrid(doubleArrayOf(-27.0, -26.9), doubleArrayOf(153.0, 153.1)), 0L, FloatArray(4) { 1f }, source)

    @Test
    fun `each sea line says what it was worked out from`() {
        fun line(kind: String, extra: String = "") =
            """{"type":"Feature","properties":{"kind":"$kind","label":""$extra},"geometry":{"type":"LineString","coordinates":[[153.1,-27.1],[153.2,-27.2]]}}"""
        val json = """{"type":"FeatureCollection","features":[""" + listOf(
            line("temp"), line("band"), line("warm_light"), line("cold"), line("front1"), line("chl2"),
            line("path_warm", ""","until":"25 Dec""""), line("meet1", ""","from":"model","day":"19 Dec""""),
            line("meet2", ""","from":"forecast""""),
            """{"type":"Feature","properties":{"kind":"eddy_day","label":"+3 d","eddy":"warm"},"geometry":{"type":"Point","coordinates":[153.3,-27.3]}}""",
            """{"type":"Feature","properties":{"kind":"cold","label":"C -20 cm"},"geometry":{"type":"Point","coordinates":[153.3,-27.3]}}"""
        ).joinToString(",") + "]}"
        val (lines, points) = PlotterLines.seaLines(json, "°C")
        val s = PlotterLines.SeaSource.entries.associateBy { it.name }
        assertEquals(
            listOf("TEMPERATURE_LINES", "TEMPERATURE_LINES", "SEA_LEVEL", "SEA_LEVEL", "SEA_TEMP", "CHLOROPHYLL", "EDDY_FORECAST", "OCEAN_MODEL", "FORECAST").map { s.getValue(it) },
            lines.map { it.source }
        )
        assertEquals(listOf(PlotterLines.SeaSource.EDDY_FORECAST, PlotterLines.SeaSource.SEA_LEVEL), points.map { it.source })
    }

    @Test
    fun `the file credits Copernicus Marine for the model's lines and its chlorophyll, and Open-Meteo for the forecast's`() {
        val satellites = mapOf(
            SatelliteKind.SEA_TEMP to picture(SatelliteKind.SEA_TEMP, SatelliteGrid.CORAL_TEMP),
            SatelliteKind.SEA_LEVEL to picture(SatelliteKind.SEA_LEVEL),
            SatelliteKind.CHLOROPHYLL to picture(SatelliteKind.CHLOROPHYLL, SatelliteGrid.COPERNICUS)
        )
        val temp = setOf(SatelliteKind.SEA_TEMP)
        val model = PlotterLines.seaCredit(setOf(PlotterLines.SeaSource.EDDY_FORECAST, PlotterLines.SeaSource.OCEAN_MODEL), satellites, temp)!!
        assertTrue(model.contains(ConditionsFeature.EDDY_FORECAST_CREDIT))
        assertTrue(model.contains("AVISO+"))
        assertFalse(model.contains("Open-Meteo"))
        assertFalse(model.contains("moi-00279"))
        // Credited once, however many of its lines.
        assertEquals(1, Regex("moi-00016").findAll(model).count())

        val chl = PlotterLines.seaCredit(setOf(PlotterLines.SeaSource.CHLOROPHYLL), satellites, temp)!!
        assertTrue(chl.contains(SatelliteCredits.COPERNICUS_OCEAN_COLOUR))
        assertFalse(chl.contains("moi-00016"))
        // NOAA's blend instead: credited as that, not as Copernicus Marine's.
        val noaa = PlotterLines.seaCredit(setOf(PlotterLines.SeaSource.CHLOROPHYLL), mapOf(SatelliteKind.CHLOROPHYLL to picture(SatelliteKind.CHLOROPHYLL)), temp)!!
        assertFalse(noaa.contains("moi-00279"))
        assertTrue(noaa.contains("NOAA CoastWatch"))

        val forecast = PlotterLines.seaCredit(setOf(PlotterLines.SeaSource.FORECAST), satellites, temp)!!
        assertTrue(forecast.contains("Open-Meteo.com"))
        assertTrue(forecast.contains("CC BY 4.0"))

        // The temperature lines name the backup that made the picture.
        val lines = PlotterLines.seaCredit(setOf(PlotterLines.SeaSource.TEMPERATURE_LINES), satellites, temp)!!
        assertTrue(lines.contains(SatelliteCredits.CORAL_TEMP_SST))
        assertFalse(lines.contains("MUR"))

        assertNull(PlotterLines.seaCredit(emptySet(), satellites, temp))
    }
}
