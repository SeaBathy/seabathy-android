package au.opendepth.app.map

import au.opendepth.app.model.RoutePoint
import au.opendepth.app.nav.DistanceUnit
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.util.GeoMath
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.atan
import kotlin.math.floor

class DepthProfileTest {

    /** Metres along the ground from [a] to [b], as the profile measures them. */
    private fun metres(a: RoutePoint, b: RoutePoint) = GeoMath.distanceNm(a.lat to a.lng, b.lat to b.lng) * GeoMath.METRES_PER_NM

    /** Degrees of latitude in [m] metres, by the same earth as [GeoMath]. */
    private fun latDegrees(m: Double): Double {
        val metresPerDegree = GeoMath.distanceNm(0.0 to 0.0, 1.0 to 0.0) * GeoMath.METRES_PER_NM
        return m / metresPerDegree
    }

    // A line due north off Sydney, [lengthM] long.
    private val start = RoutePoint(-34.0, 151.6)
    private fun northLine(lengthM: Double) = listOf(start, RoutePoint(start.lat + latDegrees(lengthM), start.lng))

    /** Metres north of the start, for depths that follow distance along the line. */
    private fun along(lat: Double) = metres(start, RoutePoint(lat, start.lng))

    // A three-point route off the Gold Coast.
    private val route = listOf(RoutePoint(-27.95, 153.45), RoutePoint(-27.95, 153.50), RoutePoint(-27.90, 153.50))

    @Test
    fun `one point or no length gives nothing`() {
        assertNull(DepthProfile.build(listOf(start)) { _, _ -> -10.0 })
        assertNull(DepthProfile.build(emptyList()) { _, _ -> -10.0 })
        assertNull(DepthProfile.build(listOf(start, start)) { _, _ -> -10.0 })
    }

    @Test
    fun `a long line is capped at 400 samples, spaced evenly`() {
        val p = DepthProfile.build(route) { _, _ -> -20.0 }!!
        assertEquals(DepthProfile.MAX_SAMPLES, p.distancesM.size)
        val spacing = p.totalM / (p.distancesM.size - 1)
        assertTrue(spacing >= DepthProfile.MIN_SPACING_M)
        for (i in 1 until p.distancesM.size) assertEquals(spacing, p.distancesM[i] - p.distancesM[i - 1], 1e-6)
    }

    @Test
    fun `a short line is sampled no closer than 5 m`() {
        // 102 m: 20 steps of 5.1 m.
        val p = DepthProfile.build(northLine(102.0)) { _, _ -> -20.0 }!!
        assertEquals(21, p.distancesM.size)
        for (i in 1 until p.distancesM.size) assertTrue(p.distancesM[i] - p.distancesM[i - 1] >= DepthProfile.MIN_SPACING_M - 1e-6)
        // Shorter than the spacing: its two ends.
        assertEquals(2, DepthProfile.build(northLine(3.0)) { _, _ -> -20.0 }!!.distancesM.size)
    }

    @Test
    fun `distances rise to the line's length, with each leg's end`() {
        val p = DepthProfile.build(route) { _, _ -> -20.0 }!!
        val total = GeoMath.totalNm(route.map { it.lat to it.lng }) * GeoMath.METRES_PER_NM
        assertEquals(0.0, p.distancesM.first(), 0.0)
        assertEquals(total, p.distancesM.last(), 1e-6)
        assertEquals(total, p.totalM, 1e-6)
        for (i in 1 until p.distancesM.size) assertTrue(p.distancesM[i] > p.distancesM[i - 1])
        assertEquals(2, p.legEndsM.size)
        assertEquals(metres(route[0], route[1]), p.legEndsM[0], 1e-6)
        assertEquals(total, p.legEndsM[1], 1e-6)
        // The samples lie on the legs: the last is the end point.
        assertEquals(route.last().lat, p.lats.last(), 1e-12)
        assertEquals(route.last().lng, p.lngs.last(), 1e-12)
    }

    @Test
    fun `no depth is a gap, and coverage says how much has depths`() {
        // Only the first leg (west of 153.4999) has depths: about half the line.
        val p = DepthProfile.build(route) { _, lng -> if (lng < 153.4999) -12.0 else null }!!
        assertTrue(p.depthsM.first().isFinite())
        assertTrue(p.depthsM.last().isNaN())
        val share = p.legEndsM[0] / p.totalM
        assertEquals(share, p.coveredFraction, 0.01)
        // Read more often than drawn on this 10 km line: the samples with depths differ by at most one.
        assertEquals(p.depthsM.count { it.isFinite() }.toDouble() / p.depthsM.size, p.coveredFraction, 1.0 / p.depthsM.size)
        // A short line is read only at its samples.
        val short = DepthProfile.build(northLine(1000.0)) { lat, _ -> if (along(lat) < 400) -12.0 else null }!!
        assertEquals(short.depthsM.count { it.isFinite() }.toDouble() / short.depthsM.size, short.coveredFraction, 0.0)
    }

    @Test
    fun `a shoal narrower than the samples' spacing on a long line still shows, as the route card finds it`() {
        // 20 km: drawn every 50.1 m, read every 25 m. A 30 m wide 1.5 m shoal lies between samples 100 and 101.
        val line = northLine(20_000.0)
        val p = DepthProfile.build(line) { lat, _ -> if (along(lat) in 5_023.0..5_053.0) -1.5 else -20.0 }!!
        assertEquals(DepthProfile.MAX_SAMPLES, p.distancesM.size)
        assertTrue(p.distancesM[100] < 5_023.0 && p.distancesM[101] > 5_053.0)
        assertEquals(1.5, p.shallowest!!.depthM, 1e-9)
        assertTrue(p.shallowest!!.distanceM in 5_023.0..5_053.0)
        // The graph shows it, and it is under a 2 m draft + margin.
        assertTrue(p.depthsM.slice(100..101).any { it == 1.5 })
        assertEquals(1, p.shallowerThan(2.0).size)
        assertEquals(1.0, p.coveredFraction, 0.0)
        // The same least depth as the route and measure cards.
        val card = RouteDepthCheck.compute(line) { lat, _ -> if (along(lat) in 5_023.0..5_053.0) -1.5 else -20.0 }!!
        assertEquals(-card.shallowestMetres, p.shallowest!!.depthM, 1e-9)
    }

    @Test
    fun `nothing anywhere gives no shallowest and no slope`() {
        val p = DepthProfile.build(route) { _, _ -> null }!!
        assertNull(p.shallowest)
        assertNull(p.steepestDeg)
        assertNull(p.deepestM)
        assertEquals(0.0, p.coveredFraction, 0.0)
        assertNull(p.summary(NavUnits()))
    }

    @Test
    fun `shallowest picks the least depth and where it is`() {
        // 25 m everywhere but a 3.5 m bank around 153.47 on the first leg.
        val p = DepthProfile.build(route) { lat, lng -> if (lat < -27.949 && lng in 153.469..153.471) -3.5 else -25.0 }!!
        val s = p.shallowest!!
        assertEquals(3.5, s.depthM, 1e-9)
        assertEquals(153.47, s.lng, 0.002)
        assertEquals(-27.95, s.lat, 1e-9)
        assertEquals(metres(route[0], RoutePoint(s.lat, s.lng)), s.distanceM, 1.0)
        assertEquals(25.0, p.deepestM!!, 1e-9)
    }

    @Test
    fun `drying ground is a negative depth`() {
        val p = DepthProfile.build(northLine(150.0)) { lat, _ -> if (along(lat) > 100) 0.6 else -2.0 }!!
        assertEquals(-0.6, p.shallowest!!.depthM, 1e-9)
        assertEquals("150 m · dries 0.6 m to 2.0 m · steepest " + p.steepestDeg!!.let { String.format(java.util.Locale.US, "%.0f", it) } + "°", p.summary(NavUnits()))
    }

    @Test
    fun `a 10 m drop over 100 m is about 5_7 degrees`() {
        val p = DepthProfile.build(northLine(100.0)) { lat, _ -> -(10.0 * along(lat) / 100.0) }!!
        assertEquals(Math.toDegrees(atan(0.1)), p.steepestDeg!!, 0.05)
        assertEquals("100 m · 0.0–10.0 m · steepest 6°", p.summary(NavUnits()))
    }

    @Test
    fun `steps of a coarse grid read at the nearest cell are not taken as cliffs`() {
        // 1 m deeper every 50 m cell: sampled every 5 m the depth jumps 1 m in 5 m (11°) at each cell edge.
        val p = DepthProfile.build(northLine(500.0)) { lat, _ -> -(10.0 + floor((along(lat) + 2.5) / 50.0)) }!!
        val naive = Math.toDegrees(atan(1.0 / 5.0))
        val real = Math.toDegrees(atan(1.0 / 50.0))
        assertTrue("steepest ${p.steepestDeg}", p.steepestDeg!! < naive / 3)
        assertTrue("steepest ${p.steepestDeg}", p.steepestDeg!! >= real - 0.01)
    }

    @Test
    fun `flat seabed has no slope, a gap breaks the slope`() {
        assertEquals(0.0, DepthProfile.build(northLine(100.0)) { _, _ -> -8.0 }!!.steepestDeg!!, 0.0)
        // Two depths with a gap between them: no neighbours, no slope.
        assertNull(DepthProfile.steepestDegrees(doubleArrayOf(0.0, 5.0, 10.0), doubleArrayOf(2.0, Double.NaN, 9.0)))
        assertNull(DepthProfile.steepestDegrees(doubleArrayOf(0.0), doubleArrayOf(2.0)))
        assertEquals(45.0, DepthProfile.steepestDegrees(doubleArrayOf(0.0, 5.0), doubleArrayOf(2.0, 7.0))!!, 1e-9)
    }

    @Test
    fun `stretches shallower than the boat needs`() {
        val distances = doubleArrayOf(0.0, 10.0, 20.0, 30.0, 40.0, 50.0)
        val depths = doubleArrayOf(5.0, 1.5, 1.0, 4.0, Double.NaN, 1.0)
        val p = DepthProfile(distances, depths, DoubleArray(6), DoubleArray(6), doubleArrayOf(50.0), 50.0, null, null, 5.0 / 6)
        val spans = p.shallowerThan(2.0)
        assertEquals(2, spans.size)
        assertEquals(5.0, spans[0].start, 1e-9)
        assertEquals(25.0, spans[0].endInclusive, 1e-9)
        assertEquals(45.0, spans[1].start, 1e-9)
        assertEquals(50.0, spans[1].endInclusive, 1e-9)
        assertTrue(p.shallowerThan(0.5).isEmpty())
    }

    @Test
    fun `nearest sample to a distance`() {
        // Samples every 5.1 m.
        val p = DepthProfile.build(northLine(102.0)) { _, _ -> -8.0 }!!
        assertEquals(0, p.indexNear(-5.0))
        assertEquals(2, p.indexNear(11.0))
        assertEquals(3, p.indexNear(13.0))
        assertEquals(20, p.indexNear(500.0))
        assertEquals("51 m · 8.0 m", p.readout(10, NavUnits()))
    }

    @Test
    fun `the top layer that has a depth answers and is marked`() {
        val top = DepthProfile.Layer("Survey", "Survey credit") { _, lng -> if (lng > 153.47) -4.0 else null }
        val broken = DepthProfile.Layer("Broken", "") { _, _ -> throw IllegalStateException("closed") }
        val under = DepthProfile.Layer("GMRT", "GMRT credit") { _, _ -> -30.0 }
        val used = BooleanArray(3)
        assertEquals(-30.0, DepthProfile.firstAnswer(listOf(top, broken, under), -27.95, 153.45, used)!!, 0.0)
        assertArrayEquals(booleanArrayOf(false, false, true), used)
        assertEquals(-4.0, DepthProfile.firstAnswer(listOf(top, broken, under), -27.95, 153.48, used)!!, 0.0)
        assertArrayEquals(booleanArrayOf(true, false, true), used)
        assertNull(DepthProfile.firstAnswer(listOf(broken), -27.95, 153.48, BooleanArray(1)))
    }

    @Test
    fun `distance axis in the user's unit, small for short lines`() {
        assertEquals("nm", DepthProfile.distanceAxis(500.0, DistanceUnit.NAUTICAL_MILES).first)
        assertEquals("m", DepthProfile.distanceAxis(150.0, DistanceUnit.NAUTICAL_MILES).first)
        assertEquals("km", DepthProfile.distanceAxis(2000.0, DistanceUnit.KILOMETRES).first)
        assertEquals("m", DepthProfile.distanceAxis(900.0, DistanceUnit.KILOMETRES).first)
        assertEquals("mi", DepthProfile.distanceAxis(2000.0, DistanceUnit.STATUTE_MILES).first)
        assertEquals("ft", DepthProfile.distanceAxis(100.0, DistanceUnit.STATUTE_MILES).first)
        assertEquals(1.0 / GeoMath.METRES_PER_NM, DepthProfile.distanceAxis(500.0, DistanceUnit.NAUTICAL_MILES).second, 1e-12)
    }

    @Test
    fun `summary over a long line in nautical miles`() {
        val p = DepthProfile.build(route) { _, lng -> -(4.1 + (lng - 153.45) * 400) }!!
        val text = p.summary(NavUnits())
        assertNotNull(text)
        assertTrue(text!!, text.startsWith(String.format(java.util.Locale.US, "%.2f nm · 4.1–24.1 m · steepest ", p.totalM / GeoMath.METRES_PER_NM)))
    }
}
