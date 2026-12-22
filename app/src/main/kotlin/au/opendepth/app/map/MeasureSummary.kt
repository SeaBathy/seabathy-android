package au.opendepth.app.map

import au.opendepth.app.model.RoutePoint
import au.opendepth.app.nav.DistanceUnit
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.nav.RoutePlan
import au.opendepth.app.util.GeoMath

/**
 * What the measure card says about a measured line: its length and the last leg's bearing, the
 * time at the planning speed and the fuel at the boat's burn rate. Worked out with [RoutePlan], so
 * a measured line and the same route always agree. Pure Kotlin, unit-tested.
 */
class MeasureSummary private constructor(
    val plan: RoutePlan,
    val speedKn: Double,
    /** Where the speed comes from, as the route card says it: "cruise", "GPS". */
    val speedSource: String
) {
    val distanceNm: Double get() = plan.totalNm
    val hours: Double? get() = plan.totalHours
    val fuelLitres: Double? get() = plan.totalFuelLitres

    /** The last leg drawn: for a single measurement, the first point to the second. */
    private val lastLeg = plan.legs.last()

    /**
     * "5.48 nm (10.2 km)  —  045°T": the length (miles for those who chose miles) and the last
     * leg's bearing in the reference chosen, [variation] (east-positive degrees) giving magnetic.
     */
    fun distanceLine(units: NavUnits, variation: (lat: Double, lng: Double) -> Double): String {
        val format = NavFormat(units)
        val length = if (units.distance == DistanceUnit.STATUTE_MILES) format.distance(distanceNm) else GeoMath.formatDistance(distanceNm)
        return "$length  —  ${format.bearing(lastLeg.bearingTrue, variation(lastLeg.from.lat, lastLeg.from.lng))}"
    }

    /** "55 min at 6.0 kn (cruise) · fuel 12.0 L", the fuel only with a burn rate set; null with no speed. */
    fun timeLine(units: NavUnits): String? {
        val time = hours ?: return null
        val format = NavFormat(units)
        val fuel = fuelLitres?.let { " · fuel ${format.fuel(it)}" }.orEmpty()
        return "${format.duration(time)} at ${format.speed(speedKn)} ($speedSource)$fuel"
    }

    companion object {
        /** The card's text with one point down. */
        const val ONE_POINT = "Tap another point…"

        /** Said when no depth layer shown has depths under the line. */
        const val NO_DEPTHS = "No depth layer under the line (only layers turned on are read)"

        /** The summary of the line through [points] at [speedKn] (from [speedSource]) burning [burnLph]; null under two points. */
        fun of(points: List<RoutePoint>, speedKn: Double, speedSource: String, burnLph: Double): MeasureSummary? {
            if (points.size < 2) return null
            return MeasureSummary(RoutePlan(points, speedKn, burnLph), speedKn, speedSource)
        }

        /**
         * The whole card: nothing with no points, a prompt with one, else the distance line, the
         * time line when there is a speed, and [depthLine] when there is one.
         */
        fun text(
            points: List<RoutePoint>,
            speedKn: Double,
            speedSource: String,
            burnLph: Double,
            units: NavUnits,
            variation: (lat: Double, lng: Double) -> Double,
            depthLine: String?
        ): String? {
            if (points.isEmpty()) return null
            val summary = of(points, speedKn, speedSource, burnLph) ?: return ONE_POINT
            return listOfNotNull(summary.distanceLine(units, variation), summary.timeLine(units), depthLine).joinToString("\n")
        }
    }
}
