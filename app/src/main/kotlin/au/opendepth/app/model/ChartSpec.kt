package au.opendepth.app.model

import au.opendepth.app.nav.DepthUnit

/** How the water between a chart's contour lines is coloured (the styles of AT5 Chart Maker). */
enum class ChartColours {
    /** Pale yellow land, a green drying strip, blue getting lighter at every line, white deep water. */
    SOFT,

    /** Colours modelled on paper chart (S-52) day colours: four bands. */
    PAPER,

    /** The same bands in darker colours, easier on the eyes at night. */
    PAPER_DUSK,

    /** Gentle blue steps, white deep water. */
    SOFT_BLUE,

    /** The user's own list of depths and colours. */
    CUSTOM
}

/** When the lines between the bold ones (and the colour steps on them) appear as the chart is zoomed in. */
enum class ChartFineLines { ALWAYS, MEDIUM, CLOSE }

/**
 * A chart made on the phone from a depth layer: how it is drawn. Every
 * depth here is in [unit], the depth unit chosen when the chart was first
 * made, and the chart is labelled in it, as a paper chart is in metres or
 * feet. Saved with the chart's layer, so the chart can be made again with
 * changes.
 *
 * Gson fills a field missing from what was saved with zero or null, so
 * [normalised] is applied before use.
 */
data class ChartSpec(
    val unit: DepthUnit = DepthUnit.METRES,
    /** "auto", a spacing ("5") or a list ("2, 5, 10, 20"). */
    val lines: String = AUTO,
    /** A spacing widens by itself in deep water, as on a paper chart. */
    val widerInDeep: Boolean = true,
    /** Lines at multiples of this are bold, and show when zoomed out. */
    val boldEvery: Double = 5.0,
    val fineLines: ChartFineLines = ChartFineLines.ALWAYS,
    /** Lines only between these depths; [linesTo] 0 is every depth. */
    val linesFrom: Double = 0.0,
    val linesTo: Double = 0.0,
    /** Water outside the line depths is left clear (the drying strip and land still show). */
    val onlyWithinLines: Boolean = false,
    /** The water between the lines is coloured. Off gives lines only. */
    val areas: Boolean = true,
    val colours: ChartColours = ChartColours.SOFT,
    /** Soft styles: water deeper than this is white. */
    val whiteFrom: Double = 20.0,
    /** For [ChartColours.CUSTOM]: "min:83B295, 0:73B6EF, 2:98C5F2" (min is the drying strip). */
    val customColours: String = DEFAULT_CUSTOM,
    /** Land is drawn (from the built-in coastline, or the depth file's ground above its zero). */
    val land: Boolean = true,
    /**
     * Land and shore from the depth file itself rather than the built-in coastline (Australian waters),
     * e.g. for a lake or dam. Off by default (and off in charts saved before this existed).
     */
    val fileShore: Boolean = false,
    /** Water shallower than this is drawn green, as it dries at low tide. 0 for none. */
    val dryingStrip: Double = 1.5,
    /** Water shallower than this is red, with a bold line. 0 for none. */
    val safetyDepth: Double = 0.0,
    /** A depth range in a stand-out colour, e.g. a favourite fishing depth. Equal for none. */
    val highlightFrom: Double = 0.0,
    val highlightTo: Double = 0.0,
    val highlightColour: Int = DEFAULT_HIGHLIGHT,
    /** Depths written along the lines. */
    val labels: Boolean = true,
    /** The shallowest depth in each patch of seabed, written as a number. */
    val soundings: Boolean = false,
    /** 0 off, 1 light, 2 strong. Smoothing never makes water deeper than the depth file says. */
    val smoothing: Int = 1,
    /** Small deeper patches less than this many metres across are left out (0 keeps all). Shallow patches are always kept. */
    val leaveOutDipsMetres: Double = 0.0,
    /** Made from what was on screen rather than the whole layer. */
    val onScreen: Boolean = false
) {
    /** Fixes what an older or damaged save could hold. */
    @Suppress("USELESS_ELVIS", "UNNECESSARY_SAFE_CALL")
    fun normalised(): ChartSpec {
        val unit = unit ?: DepthUnit.METRES
        val defaults = defaultsFor(unit)
        return copy(
            unit = unit,
            lines = lines?.trim()?.ifBlank { AUTO } ?: AUTO,
            boldEvery = boldEvery.takeIf { it > 0 && it.isFinite() } ?: defaults.boldEvery,
            fineLines = fineLines ?: ChartFineLines.CLOSE,
            linesFrom = linesFrom.takeIf { it >= 0 && it.isFinite() } ?: 0.0,
            linesTo = linesTo.takeIf { it >= 0 && it.isFinite() } ?: 0.0,
            colours = colours ?: ChartColours.SOFT,
            whiteFrom = whiteFrom.takeIf { it > 0 && it.isFinite() } ?: defaults.whiteFrom,
            customColours = customColours ?: DEFAULT_CUSTOM,
            dryingStrip = dryingStrip.takeIf { it >= 0 && it.isFinite() } ?: 0.0,
            safetyDepth = safetyDepth.takeIf { it >= 0 && it.isFinite() } ?: 0.0,
            highlightFrom = highlightFrom.takeIf { it >= 0 && it.isFinite() } ?: 0.0,
            highlightTo = highlightTo.takeIf { it >= 0 && it.isFinite() } ?: 0.0,
            highlightColour = if (highlightColour == 0) DEFAULT_HIGHLIGHT else highlightColour,
            smoothing = smoothing.coerceIn(0, 2),
            leaveOutDipsMetres = leaveOutDipsMetres.takeIf { it >= 0 && it.isFinite() } ?: 0.0
        )
    }

    companion object {
        const val AUTO = "auto"
        const val DEFAULT_CUSTOM = "min:83B295, 0:73B6EF, 2:98C5F2, 5:BAD5E1, 10:D4EAEE"
        const val DEFAULT_HIGHLIGHT = 0xFFB347

        /**
         * The soft chart style with depths in [unit]: AT5 Chart Maker's
         * defaults (bold every 5 m, white from 20 m, a 1.5 m drying strip),
         * as round numbers of the unit.
         */
        fun defaultsFor(unit: DepthUnit): ChartSpec = when (unit) {
            DepthUnit.METRES -> ChartSpec(unit = unit)
            DepthUnit.FEET -> ChartSpec(
                unit = unit, boldEvery = 10.0, whiteFrom = 60.0, dryingStrip = 5.0,
                customColours = "min:83B295, 0:73B6EF, 6:98C5F2, 18:BAD5E1, 30:D4EAEE"
            )
            DepthUnit.FATHOMS -> ChartSpec(
                unit = unit, boldEvery = 5.0, whiteFrom = 10.0, dryingStrip = 1.0,
                customColours = "min:83B295, 0:73B6EF, 1:98C5F2, 3:BAD5E1, 5:D4EAEE"
            )
        }
    }
}

/**
 * A chart layer's own record: how it is drawn ([spec]), the depth layer it
 * was made from, and the area it covers, in degrees.
 */
data class ChartInfo(
    val spec: ChartSpec = ChartSpec(),
    val fromLayerId: String = "",
    val fromLayerName: String = "",
    val west: Double = 0.0,
    val south: Double = 0.0,
    val east: Double = 0.0,
    val north: Double = 0.0,
    /** The size of the depth cells it was traced from, in metres. */
    val cellMetres: Double = 0.0
) {
    val bounds: GeoBounds? get() = GeoBounds(west, south, east, north).takeIf { it.isValid }
}
