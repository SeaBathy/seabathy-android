package au.opendepth.app.nav

/** A survey depth (metres, negative down) in words. Pure, unit-tested. */
object DepthWords {

    /**
     * Higher than this never dries and covers with the tide, even where tides are the biggest in
     * the world (about 16 m in the Bay of Fundy, 12 m in north-west Australia): it is land.
     */
    const val LAND_ABOVE_M = 16.0

    /** "14.0 m", "+0.4 m dries" for ground the tide covers, "land, +19.8 m" for ground it never does. */
    fun of(surveyMetres: Double, format: NavFormat): String = when {
        surveyMetres > LAND_ABOVE_M -> "land, +" + format.depth(surveyMetres)
        surveyMetres > 0 -> "+" + format.depth(surveyMetres) + " dries"
        else -> format.depth(-surveyMetres)
    }
}
