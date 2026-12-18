package au.opendepth.app.conditions

import kotlin.math.pow

/**
 * Chlorophyll from the E.U. Copernicus Marine Service's gap-free daily ocean colour
 * (OCEANCOLOUR_GLO_BGC_L4_NRT_009_102, about 4 km), the same product the water clarity comes
 * from: several satellites merged, with the gaps clouds leave filled in, so every bit of sea has
 * a value every day. NOAA's 5-day blend of single satellites is the backup ([ConditionsClient]).
 *
 * Read from the service's open map tiles ([CopernicusTiles]) in a plain grey scale on a log
 * scale. The shades don't follow the range asked for (0.01 to 30 mg/m³) exactly, so the grey
 * levels were fitted to the service's own point values (GetFeatureInfo) in December 2026: 16
 * points over two tiles off Sydney and the Gold Coast, from 0.06 to 1.3 mg/m³, the worst 5% out.
 * Land comes back clear.
 *
 * No open service has chlorophyll by the hour: one picture a day is the most there is.
 */
object CopernicusChlorophyll {
    const val HOST = CopernicusTiles.HOST
    private const val LAYER =
        "OCEANCOLOUR_GLO_BGC_L4_NRT_009_102/cmems_obs-oc_glo_bgc-plankton_nrt_l4-gapfree-multi-4km_P1D_202311/CHL"
    private const val STYLE = "cmap:gray,range:0.01/30,logScale"

    /** log10 of mg/m³ for a grey level (see above): log10(chl) = LOG_AT_ZERO + grey × LOG_PER_LEVEL. */
    const val LOG_PER_LEVEL = 0.014881
    const val LOG_AT_ZERO = -1.942064

    /** Finer tiles than this add nothing to 4 km data. */
    private const val MAX_ZOOM = 7
    private const val MAX_TILES = 12

    /** How far back to look for the newest day: it usually comes out a day or two late. */
    const val DAYS_BACK = 6

    /** Points a side, at most, and the finest spacing (the data's own, about 4 km). */
    private const val SIDE = 120
    private const val STEP_DEG = 1.0 / 24
    private const val DAY_MS = 86_400_000L

    /** Chlorophyll in mg/m³ for a pixel; NaN for land and no data (clear). */
    fun mgPerM3(argb: Int): Float {
        val grey = CopernicusTiles.grey(argb) ?: return Float.NaN
        return 10.0.pow(LOG_AT_ZERO + grey * LOG_PER_LEVEL).toFloat()
    }

    /**
     * The newest day's chlorophyll over the area, a cell wider each side. [fetch] gets a tile's
     * bytes, failing for a day the service doesn't have with [ConditionsClient.ServiceRefusedException].
     */
    fun picture(
        south: Double, west: Double, north: Double, east: Double, now: Long,
        pause: (Long) -> Unit = { Thread.sleep(it) }, fetch: (String) -> ByteArray
    ): SatelliteGrid {
        val picture = CopernicusTiles.newest(
            LAYER, STYLE, south, west, north, east, now, DAYS_BACK, STEP_DEG, SIDE, MAX_ZOOM, MAX_TILES, "chlorophyll",
            ::mgPerM3, fetch, pause
        )
        // Each day's picture is the mean of that day.
        return SatelliteGrid(SatelliteKind.CHLOROPHYLL, picture.grid, picture.day + DAY_MS / 2, picture.values, SatelliteGrid.COPERNICUS)
    }
}
