package au.opendepth.app.conditions

/**
 * The kinds of feature on the sea conditions' line source, and which map layer draws each. Each
 * layer lists its kinds outright, so a new kind is drawn only by the layer made for it (a front
 * never turns up as a dark temperature line). Pure Kotlin, unit-tested.
 */
object ContourKinds {
    /** Temperature lines, a major and a minor step. */
    val TEMPERATURE = listOf("temp", "minor")
    /** The plain line layer: temperature lines, the target band's edges and warm eddy outlines. */
    val LINES = TEMPERATURE + listOf("band", "warm", "warm_light")
    /** The dashed layer: cold eddy outlines. */
    val COLD = listOf("cold", "cold_light")
    /** Temperature fronts, major to minor: solid. */
    val TEMP_FRONTS = listOf("front1", "front2", "front3")
    /** Chlorophyll fronts, major to minor: dashed. */
    val CHL_FRONTS = listOf("chl1", "chl2", "chl3")
    val FRONTS = TEMP_FRONTS + CHL_FRONTS
    /** Eddy middles, the points labelled "W" and "C". */
    val EDDY_POINTS = listOf("warm", "cold")
    /** Eddy forecast paths ([EddyForecast]): thin and dashed, red and blue on the sea level map, light over the others. */
    val EDDY_PATHS = listOf("path_warm", "path_cold", "path_warm_light", "path_cold_light")
    /** The days marked along them: points labelled "+3 d" and "+7 d". */
    val EDDY_DAYS = listOf("eddy_day")
    /** Where the currents meet ([Convergence]): dashed, the strongest wider. */
    val MEET = listOf(Convergence.KIND_STRONG, Convergence.KIND_PLAIN)

    /** The kind of a [kind] front of [grade]. */
    fun front(kind: FrontLines.Kind, grade: FrontLines.Grade): String =
        (if (kind == FrontLines.Kind.TEMP) TEMP_FRONTS else CHL_FRONTS)[grade.rank - 1]
}
