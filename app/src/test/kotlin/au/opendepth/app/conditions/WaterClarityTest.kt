package au.opendepth.app.conditions

import au.opendepth.app.nav.DepthUnit
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavUnits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WaterClarityTest {

    @Test
    fun `the clarity comes from NASA's Aqua, blended over ten days, with its 8-day picture as the backup`() {
        val urls = ConditionsClient.satelliteUrls(SatelliteKind.WATER_CLARITY, -27.5, 153.2, -27.0, 153.6)
        // Not from S-NPP, whose last day is in November 2026.
        assertTrue(urls.none { "NPP" in it })
        assertEquals(2, urls.size)
        val first = urls[0]
        assertTrue(first, first.startsWith("https://coastwatch.pfeg.noaa.gov/erddap/griddap/erdMH1kd4901day_R2022NRT.csv?Kd_490"))
        // Ten days, north first (as the dataset stores it, with no altitude), and a cell beyond the area.
        assertTrue(first, "Kd_490%5Blast-9:1:last%5D%5B(-26.958):1:(-27.542)%5D" in first)
        assertTrue(urls[1], urls[1].startsWith("https://coastwatch.pfeg.noaa.gov/erddap/griddap/erdMH1kd4908day_R2022NRT.csv?Kd_490%5Blast%5D"))
        assertTrue(first, "%5B(153.158):1:(153.642)%5D" in first)
        // A big area is thinned to keep the download small.
        val wide = ConditionsClient.satelliteUrls(SatelliteKind.WATER_CLARITY, -30.0, 150.0, -20.0, 160.0).first()
        assertTrue(wide, ":3:" in wide)
    }

    @Test
    fun `cloud holes in the days are filled from the 8-day picture`() {
        val now = java.time.Instant.parse("2026-12-12T00:00:00Z").toEpochMilli()
        val head = "time,latitude,longitude,Kd_490\nUTC,degrees_north,degrees_east,m-1\n"
        val daily = head + "2026-12-09T12:00:00Z,-27.0,153.2,0.1\n2026-12-09T12:00:00Z,-27.0,153.24,NaN\n" +
            "2026-12-09T12:00:00Z,-27.04,153.2,NaN\n2026-12-09T12:00:00Z,-27.04,153.24,NaN\n"
        val eight = head + "2026-12-07T00:00:00Z,-27.0,153.2,0.5\n2026-12-07T00:00:00Z,-27.0,153.24,0.2\n" +
            "2026-12-07T00:00:00Z,-27.04,153.2,0.3\n2026-12-07T00:00:00Z,-27.04,153.24,NaN\n"
        val client = ConditionsClient(pause = {}, clock = { now }, satelliteHttp = { url -> if ("8day" in url) eight else daily },
            satelliteBytes = { throw java.io.IOException("Copernicus down") })
        val grid = client.satellite(SatelliteKind.WATER_CLARITY, -27.04, 153.2, -27.0, 153.24)
        val byPoint = (0 until grid.grid.rows).flatMap { r -> (0 until grid.grid.cols).map { c ->
            (grid.grid.lats[r] to grid.grid.lngs[c]) to grid.values[grid.grid.index(r, c)] } }.toMap()
        // The day's own value stays; the holes take the 8-day picture's; a hole in both stays empty.
        assertEquals(0.1f, byPoint.getValue(-27.0 to 153.2), 1e-6f)
        assertEquals(0.2f, byPoint.getValue(-27.0 to 153.24), 1e-6f)
        assertEquals(0.3f, byPoint.getValue(-27.04 to 153.2), 1e-6f)
        assertTrue(byPoint.getValue(-27.04 to 153.24).isNaN())
        assertEquals(java.time.Instant.parse("2026-12-09T12:00:00Z").toEpochMilli(), grid.dateMillis)
    }

    @Test
    fun `days are blended on a log scale, as Kd490 spans orders of magnitude`() {
        val csv = "time,altitude,latitude,longitude,kd_490\nUTC,m,degrees_north,degrees_east,m^-1\n" +
            "2026-11-09T12:00:00Z,0.0,-27.0,153.2,0.1\n2026-11-09T12:00:00Z,0.0,-27.0,153.24,NaN\n" +
            "2026-11-11T12:00:00Z,0.0,-27.0,153.2,1.0\n2026-11-11T12:00:00Z,0.0,-27.0,153.24,0.05\n"
        val grid = ConditionsClient.parseErddapCsv(csv, SatelliteKind.WATER_CLARITY)
        // The geometric mean of 0.1 and 1.0; a cloudy day leaves the other day's value.
        assertEquals(0.3162f, grid.values[0], 1e-4f)
        assertEquals(0.05f, grid.values[1], 1e-6f)
        assertEquals(java.time.Instant.parse("2026-11-11T12:00:00Z").toEpochMilli(), grid.dateMillis)
    }

    @Test
    fun `visibility is about 1_7 over Kd490, kept within what means anything`() {
        assertEquals(8.5f, WaterClarity.visibilityMetres(0.2f), 1e-4f)
        assertEquals(34f, WaterClarity.visibilityMetres(0.05f), 1e-4f)
        assertEquals(WaterClarity.MAX_VISIBILITY_M.toFloat(), WaterClarity.visibilityMetres(0.016f), 0f)
        assertEquals(WaterClarity.MIN_VISIBILITY_M.toFloat(), WaterClarity.visibilityMetres(30f), 0f)
        assertTrue(WaterClarity.visibilityMetres(Float.NaN).isNaN())
        assertTrue(WaterClarity.visibilityMetres(0f).isNaN())
    }

    @Test
    fun `the colours run from murky to clear on a fixed log scale`() {
        val scale = ColourScale.forChoice(ColourChoice.WATER_CLARITY, floatArrayOf(0.1f, 0.2f))
        assertTrue(scale.logarithmic)
        assertEquals(1.0, scale.low, 0.0)
        assertEquals(30.0, scale.high, 0.0)
        assertEquals(0.0, scale.position(1.0), 1e-9)
        assertEquals(1.0, scale.position(30.0), 1e-9)
        // Halfway on a log scale is the geometric middle, about 5.5 m.
        assertEquals(0.5, scale.position(Math.sqrt(30.0)), 1e-9)
        assertEquals(WaterClarity.COLOURS.first(), scale.colour(0.5))
        assertEquals(WaterClarity.COLOURS.last(), scale.colour(45.0))
        assertTrue(ColourChoice.WATER_CLARITY.fixedRange)
    }

    @Test
    fun `it is a satellite picture of past days, so no flow lines and no time slider`() {
        assertEquals(SatelliteKind.WATER_CLARITY, ColourChoice.WATER_CLARITY.satellite)
        assertTrue(!ColourChoice.WATER_CLARITY.forecast)
        assertEquals(ArrowChoice.NONE, ArrowChoice.SAME.resolve(ColourChoice.WATER_CLARITY))
    }

    @Test
    fun `clarity reaches one cell to the shore, like chlorophyll, not two`() {
        // One row of 4 km cells: clear water offshore, then the blank cells along the shore.
        val grid = GeoGrid(doubleArrayOf(-27.0), doubleArrayOf(153.0, 153.04, 153.08, 153.12))
        fun kind(k: SatelliteKind) = SatelliteGrid(k, grid, 0L, floatArrayOf(0.05f, Float.NaN, Float.NaN, Float.NaN))
        val area = ConditionsArea(
            "a", "Test", -27.1, 153.0, -26.9, 153.12, 0L, null,
            mapOf(SatelliteKind.WATER_CLARITY to kind(SatelliteKind.WATER_CLARITY), SatelliteKind.SEA_LEVEL to kind(SatelliteKind.SEA_LEVEL))
        )
        val clarity = area.toShore(SatelliteKind.WATER_CLARITY)!!.values
        assertEquals(0.05f, clarity[1], 1e-6f)
        assertTrue(clarity[2].isNaN())
        // The coarse layers still go two cells.
        assertTrue(!area.toShore(SatelliteKind.SEA_LEVEL)!!.values[2].isNaN())
    }

    @Test
    fun `visibility is worded in whole units, or a tenth when under 3 m`() {
        val metres = NavFormat(NavUnits())
        assertEquals("8 m", WaterClarity.text(8.4, metres))
        assertEquals("2.5 m", WaterClarity.text(2.46, metres))
        val feet = NavFormat(NavUnits(depth = DepthUnit.FEET))
        assertEquals("26.2 ft", WaterClarity.text(8.0, feet))
    }
}
