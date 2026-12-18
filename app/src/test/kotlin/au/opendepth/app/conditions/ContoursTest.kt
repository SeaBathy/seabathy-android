package au.opendepth.app.conditions

import au.opendepth.app.fishing.PlotterLines
import au.opendepth.app.nav.DistanceUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sqrt

class ContoursTest {
    private val axis = DoubleArray(5) { it.toDouble() }
    private val grid = GeoGrid(axis, axis)

    @Test
    fun straightLineThroughARamp() {
        val values = FloatArray(25) { (it % 5).toFloat() } // rises to the east
        val lines = Contours.lines(grid, values, doubleArrayOf(2.5))
        assertEquals(1, lines.size)
        val line = lines[0]
        assertEquals(5, line.size)
        for (i in 0 until line.size) assertEquals(2.5, line.points[2 * i], 1e-9)
    }

    @Test
    fun ringAroundAPeakCloses() {
        val values = FloatArray(25) { i -> (10 - hypot(i % 5 - 2.0, i / 5 - 2.0) * 3).toFloat() }
        val lines = Contours.lines(grid, values, doubleArrayOf(7.0))
        assertEquals(1, lines.size)
        val p = lines[0].points
        assertEquals(p[0], p[p.size - 2], 1e-9)
        assertEquals(p[1], p[p.size - 1], 1e-9)
    }

    @Test
    fun landBreaksLines() {
        val values = FloatArray(25) { (it % 5).toFloat() }
        for (c in 0 until 5) values[2 * 5 + c] = Float.NaN
        val lines = Contours.lines(grid, values, doubleArrayOf(2.5), minPoints = 2)
        assertEquals(2, lines.size)
    }

    @Test
    fun levelsAndSteps() {
        assertArrayEquals(doubleArrayOf(21.0, 21.5, 22.0), Contours.levels(20.8, 22.2, 0.5), 1e-9)
        assertEquals(0.25, Contours.autoStep(2.0), 1e-9)
        assertEquals(1.0, Contours.autoStep(9.0), 1e-9)
        assertEquals(2.0, Contours.autoStep(20.0), 1e-9)
    }

    @Test
    fun oneEddyPerPeak() {
        val values = FloatArray(25) { i -> if (i == 12) 25f else if (i == 6) -15f else 2f }
        val eddies = Contours.eddies(grid, values, radius = 1)
        assertTrue(eddies.any { it.warm && it.lat == 2.0 && it.lng == 2.0 })
        assertTrue(eddies.any { !it.warm && it.lat == 1.0 && it.lng == 1.0 })
        // Beside land or on the edge: none.
        values[13] = Float.NaN
        assertTrue(Contours.eddies(grid, values, radius = 1).none { it.warm })
        values[0] = -40f
        assertTrue(Contours.eddies(grid, values, radius = 1).none { it.lat == 0.0 })
    }

    @Test
    fun geoJsonHasKinds() {
        val values = FloatArray(25) { (it % 5).toFloat() }
        val json = Contours.geoJson(Contours.lines(grid, values, doubleArrayOf(2.5)).map { it to ("temp" to "2.5°") })
        assertTrue(json.contains("\"kind\":\"temp\""))
        assertTrue(json.contains("[2.5000,0.0000]"))
    }

    // Off Sydney, on the sea level grid's 0.25 degree spacing.
    private val seaGrid = GeoGrid(DoubleArray(33) { -38.0 + it * 0.25 }, DoubleArray(33) { 151.0 + it * 0.25 })

    /** Gaussian bumps of [amplitude] cm and [sigmaKm] at each (lat, lng). */
    private fun bumps(amplitude: Double, sigmaKm: Double, vararg at: Pair<Double, Double>): FloatArray =
        FloatArray(seaGrid.size) { i ->
            val lat = seaGrid.lats[i / seaGrid.cols]
            val lng = seaGrid.lngs[i % seaGrid.cols]
            at.sumOf { (cLat, cLng) ->
                val dy = (lat - cLat) * 111.2
                val dx = (lng - cLng) * 111.2 * cos(Math.toRadians(cLat))
                amplitude * exp(-(dx * dx + dy * dy) / (2 * sigmaKm * sigmaKm))
            }.toFloat()
        }

    @Test
    fun eddySizeOfAGaussianMatchesItsWidestClosedOutline() {
        val values = bumps(30.0, 60.0, -34.0 to 155.0)
        val centre = Contours.eddies(seaGrid, values).single()
        val size = (Contours.eddySize(seaGrid, values, centre))!!
        // The last outline is 1 cm: radius sigma * sqrt(2 ln(30 / 1)).
        val expected = 2 * 60.0 * sqrt(2 * ln(30.0))
        assertTrue("$size vs $expected", kotlin.math.abs(size - expected) / expected < 0.15)
        // Too wide to count past [maxKm]: the last outline inside it.
        val capped = (Contours.eddySize(seaGrid, values, centre, maxKm = 200.0))!!
        assertTrue(capped <= 200.0 && capped < size)
    }

    @Test
    fun eddySizeIsNullWhenCutOffByTheEdgeOrLand() {
        val values = bumps(30.0, 60.0, -38.0 to 155.0)
        assertNull(Contours.eddySize(seaGrid, values, EddyCentre(-38.0, 155.0, 30.0)))
        val landed = bumps(30.0, 60.0, -34.0 to 155.0)
        landed[seaGrid.index(16, 17)] = Float.NaN
        assertNull(Contours.eddySize(seaGrid, landed, EddyCentre(-34.0, 155.0, 30.0)))
        // Further off, land only stops the outlines that would reach it.
        val farther = bumps(30.0, 60.0, -34.0 to 155.0)
        farther[seaGrid.index(16, 22)] = Float.NaN
        val near = (Contours.eddySize(seaGrid, farther, EddyCentre(-34.0, 155.0, 30.0)))!!
        assertTrue(near < 2 * 60.0 * sqrt(2 * ln(30.0)) * 0.85)
    }

    @Test
    fun twoWarmEddiesStopBeforeEachOther() {
        val values = bumps(30.0, 40.0, -34.0 to 154.0, -34.0 to 156.0)
        val centres = Contours.eddies(seaGrid, values)
        assertEquals(2, centres.size)
        val alone = 2 * 40.0 * sqrt(2 * ln(30.0))
        for (c in centres) {
            val size = (Contours.eddySize(seaGrid, values, c, others = centres))!!
            // About 184 km apart: neither reaches the other.
            assertTrue("$size", size < alone * 0.85 && size < 184.0)
        }
    }

    @Test
    fun coldEddiesAreMeasuredTheSameWay() {
        val warm = bumps(30.0, 60.0, -34.0 to 155.0)
        val cold = FloatArray(warm.size) { -warm[it] }
        val centre = Contours.eddies(seaGrid, cold).single()
        assertTrue(!centre.warm)
        val coldSize = (Contours.eddySize(seaGrid, cold, centre))!!
        val warmSize = (Contours.eddySize(seaGrid, warm, Contours.eddies(seaGrid, warm).single()))!!
        assertEquals(warmSize, coldSize, 1e-9)
        val two = bumps(30.0, 40.0, -34.0 to 154.0, -34.0 to 156.0).let { v -> FloatArray(v.size) { -v[it] } }
        val centres = Contours.eddies(seaGrid, two)
        for (c in centres) assertTrue((Contours.eddySize(seaGrid, two, c, others = centres))!! < 184.0)
    }

    @Test
    fun eddyLabelCarriesItsSizeInTheUsersUnit() {
        assertEquals("85 nm", Contours.eddySizeText(157.4, DistanceUnit.NAUTICAL_MILES))
        assertEquals("157 km", Contours.eddySizeText(157.4, DistanceUnit.KILOMETRES))
        assertEquals("98 mi", Contours.eddySizeText(157.4, DistanceUnit.STATUTE_MILES))
        val json = Contours.geoJson(emptyList(), listOf(EddyCentre(-34.0, 155.0, 18.0))) { "+18 cm · 85 nm" }
        assertTrue(json.contains("\"label\":\"W +18 cm · 85 nm\""))
        assertEquals("Warm eddy +18 cm · 85 nm", PlotterLines.seaLines(json, "°C").second.single().name)
    }

    @Test
    fun seaLevelColoursComeFromInsideTheAreaOnly() {
        val values = FloatArray(seaGrid.size) { i -> if (seaGrid.lngs[i % seaGrid.cols] > 157.0) 60f else 8f }
        val sat = SatelliteGrid(SatelliteKind.SEA_LEVEL, seaGrid, 0L, values)
        val inside = (Contours.scaleValues(ColourChoice.SEA_LEVEL, sat, -37.0, 152.0, -31.0, 156.0))!!
        assertTrue(inside.filter { it.isFinite() }.all { it == 8f })
        assertTrue(inside[seaGrid.index(0, 0)].isNaN())
        val scale = ColourScale.forChoice(ColourChoice.SEA_LEVEL, inside)
        assertTrue(ColourScale.forChoice(ColourChoice.SEA_LEVEL, values).high > scale.high)
        // Other kinds keep all their values.
        val salt = SatelliteGrid(SatelliteKind.SALINITY, seaGrid, 0L, values)
        assertTrue(Contours.scaleValues(ColourChoice.SALINITY, salt, -37.0, 152.0, -31.0, 156.0) === values)
    }

    @Test
    fun seaLevelIsFetchedADegreePastTheArea() {
        val url = ConditionsClient.satelliteUrls(SatelliteKind.SEA_LEVEL, -34.0, 151.0, -33.0, 152.0).first()
        assertTrue(url, url.contains("(-35.000)") && url.contains("(-32.000)") && url.contains("(150.000)") && url.contains("(153.000)"))
        // Others keep their one-cell reach.
        val salt = ConditionsClient.satelliteUrls(SatelliteKind.SALINITY, -34.0, 151.0, -33.0, 152.0).first()
        assertTrue(salt, salt.contains("(-34.250)") && salt.contains("(152.250)"))
    }
}
