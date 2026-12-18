package au.opendepth.app.map

import au.opendepth.app.model.RoutePoint
import au.opendepth.app.nav.BearingReference
import au.opendepth.app.nav.DepthUnit
import au.opendepth.app.nav.DistanceUnit
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.nav.RoutePlan
import au.opendepth.app.util.GeoMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class MeasureSummaryTest {

    private val noVariation = { _: Double, _: Double -> 0.0 }

    // Off Sydney, the Gold Coast and the Whitsundays.
    private val sydney = listOf(RoutePoint(-33.85, 151.30), RoutePoint(-33.90, 151.40))
    private val goldCoast = listOf(RoutePoint(-27.95, 153.45), RoutePoint(-27.90, 153.52), RoutePoint(-27.80, 153.50))
    private val whitsundays = listOf(RoutePoint(-20.30, 148.90), RoutePoint(-20.25, 148.95))
    private val short = listOf(RoutePoint(-33.85, 151.30), RoutePoint(-33.8504, 151.3003))

    /** The card's text before 1.6.4, kept here to prove the first line reads the same. */
    private fun oldSummary(points: List<RoutePoint>): String {
        val nauticalMiles = GeoMath.totalNm(points.map { it.lat to it.lng })
        val bearing = GeoMath.bearingDegrees(points[points.size - 2], points.last())
        return String.format(Locale.US, "%s  —  %03.0f°T", GeoMath.formatDistance(nauticalMiles), bearing)
    }

    @Test
    fun `distance and bearing read as the old summary did`() {
        for (line in listOf(sydney, goldCoast, whitsundays, short)) {
            val summary = MeasureSummary.of(line, 6.0, "cruise", 0.0)!!
            assertEquals(oldSummary(line), summary.distanceLine(NavUnits(), noVariation))
        }
    }

    @Test
    fun `hours and litres are the route plan's totals`() {
        val summary = MeasureSummary.of(goldCoast, 20.0, "cruise", 30.0)!!
        val plan = RoutePlan(goldCoast, 20.0, 30.0)
        assertEquals(plan.totalNm, summary.distanceNm, 0.0)
        assertEquals(plan.totalHours!!, summary.hours!!, 0.0)
        assertEquals(plan.totalFuelLitres!!, summary.fuelLitres!!, 0.0)
        assertEquals(summary.distanceNm / 20.0, summary.hours!!, 1e-12)
        assertEquals(summary.hours!! * 30.0, summary.fuelLitres!!, 1e-12)
    }

    @Test
    fun `time line names the speed and its source, with fuel`() {
        val summary = MeasureSummary.of(goldCoast, 20.0, "cruise", 30.0)!!
        val format = NavFormat(NavUnits())
        val expected = "${format.duration(summary.hours)} at 20.0 kn (cruise) · fuel ${format.fuel(summary.fuelLitres)}"
        assertEquals(expected, summary.timeLine(NavUnits()))
    }

    @Test
    fun `no fuel without a burn rate`() {
        val line = MeasureSummary.of(sydney, 6.0, "GPS", 0.0)!!.timeLine(NavUnits())!!
        assertTrue(line, line.endsWith("at 6.0 kn (GPS)"))
        assertFalse(line.contains("fuel"))
    }

    @Test
    fun `no speed gives no time line`() {
        val summary = MeasureSummary.of(sydney, 0.0, "cruise", 30.0)!!
        assertNull(summary.hours)
        assertNull(summary.fuelLitres)
        assertNull(summary.timeLine(NavUnits()))
        val text = MeasureSummary.text(sydney, 0.0, "cruise", 30.0, NavUnits(), noVariation, depthLine = null)!!
        assertEquals(1, text.lines().size)
    }

    @Test
    fun `magnetic bearings take off the variation`() {
        val summary = MeasureSummary.of(sydney, 6.0, "cruise", 0.0)!!
        val trueText = summary.distanceLine(NavUnits(), noVariation)
        val magnetic = summary.distanceLine(NavUnits(bearing = BearingReference.MAGNETIC)) { _, _ -> 12.7 }
        val trueDegrees = trueText.substringAfter("—  ").take(3).toInt()
        assertTrue(magnetic, magnetic.endsWith("°M"))
        assertEquals(String.format(Locale.US, "%03d°M", Math.floorMod(Math.round(summary.plan.legs.last().bearingTrue - 12.7).toInt(), 360)), magnetic.substringAfter("—  "))
        assertTrue(trueDegrees != magnetic.substringAfter("—  ").take(3).toInt())
    }

    @Test
    fun `the bearing is the last leg's, from where it starts`() {
        var askedAt: Pair<Double, Double>? = null
        MeasureSummary.of(goldCoast, 6.0, "cruise", 0.0)!!.distanceLine(NavUnits(bearing = BearingReference.MAGNETIC)) { lat, lng ->
            askedAt = lat to lng
            11.0
        }
        assertEquals(-27.90 to 153.52, askedAt)
    }

    @Test
    fun `miles are used when chosen`() {
        val line = MeasureSummary.of(sydney, 6.0, "cruise", 0.0)!!.distanceLine(NavUnits(distance = DistanceUnit.STATUTE_MILES), noVariation)
        assertTrue(line, line.contains(" mi  —  "))
    }

    @Test
    fun `the card text with no points, one point and a depth line`() {
        assertNull(MeasureSummary.text(emptyList(), 6.0, "cruise", 0.0, NavUnits(), noVariation, null))
        assertEquals(MeasureSummary.ONE_POINT, MeasureSummary.text(sydney.take(1), 6.0, "cruise", 0.0, NavUnits(), noVariation, "Least depth 3.0 m"))
        val text = MeasureSummary.text(sydney, 6.0, "cruise", 25.0, NavUnits(), noVariation, "Least depth 3.0 m")!!
        val lines = text.lines()
        assertEquals(3, lines.size)
        assertEquals(oldSummary(sydney), lines[0])
        assertTrue(lines[1].contains("fuel"))
        assertEquals("Least depth 3.0 m", lines[2])
    }

    // The depth line, worded as the route card's.

    private val format = NavFormat(NavUnits())

    @Test
    fun `least depth plain, with tide, part surveyed and under the boat's needs`() {
        val check = RouteDepthCheck(-4.2, -27.9, 153.5, 1.0)
        assertEquals("Least depth 4.2 m", check.cardNote(null, 2.0, format))
        assertEquals("Least depth 4.7 m incl. tide", check.cardNote(0.5, 2.0, format))
        val partial = check.copy(coveredFraction = 0.64)
        assertEquals("Least depth 4.2 m (64% surveyed)  ⚠ under your 5.0 m", partial.cardNote(null, 5.0, format))
        assertEquals("Least depth 4.2 m (64% surveyed)  ⚠ under your 5.0 m", partial.cardNote(null, 5.0, format, what = "Line"))
    }

    @Test
    fun `drying ground names the line`() {
        val dries = RouteDepthCheck(0.4, -27.9, 153.5, 1.0)
        assertEquals("⚠ Route crosses drying ground (+0.4 m)", dries.cardNote(1.2, 2.0, format))
        assertEquals("⚠ Line crosses drying ground (+0.4 m)", dries.cardNote(null, 2.0, format, what = "Line"))
    }

    @Test
    fun `depth line in feet`() {
        val feet = NavFormat(NavUnits(depth = DepthUnit.FEET))
        assertEquals("Least depth 9.8 ft  ⚠ under your 13.1 ft", RouteDepthCheck(-3.0, -33.9, 151.3, 1.0).cardNote(null, 4.0, feet))
    }
}
