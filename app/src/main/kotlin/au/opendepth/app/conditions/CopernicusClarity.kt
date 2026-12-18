package au.opendepth.app.conditions

import java.io.IOException

/**
 * Water clarity from the E.U. Copernicus Marine Service's gap-free daily ocean colour
 * (OCEANCOLOUR_GLO_BGC_L4_NRT_009_102, about 4 km): several satellites merged, with the
 * gaps clouds leave filled in, so every bit of sea has a value every day, as NOAA's S-NPP
 * pictures seemed to before that satellite ended in November 2026. Its Secchi depth (ZSD)
 * is the visibility the app shows.
 *
 * Read from the service's open map tiles, asked for in a plain grey scale whose shade gives
 * the value back: checked against the service's own point values in December 2026, within
 * about 0.3 m. Land comes back clear. The tiles are read by [CopernicusTiles].
 */
object CopernicusClarity {
    const val HOST = CopernicusTiles.HOST
    private const val LAYER =
        "OCEANCOLOUR_GLO_BGC_L4_NRT_009_102/cmems_obs-oc_glo_bgc-transp_nrt_l4-gapfree-multi-4km_P1D_202311/ZSD"
    private const val STYLE = "cmap:gray,range:0/50"

    /** Visibility for a grey level: fitted to the service's point values (21 points, worst 0.32 m out). */
    const val METRES_PER_LEVEL = 0.21177
    const val METRES_AT_ZERO = 0.9886

    /** Finer tiles than this add nothing to 4 km data. */
    private const val MAX_ZOOM = 7
    private const val MAX_TILES = 12

    const val BUSY_PAUSE_MS = CopernicusTiles.BUSY_PAUSE_MS

    /** How far back to look for the newest day: it usually comes out a day or two late. */
    const val DAYS_BACK = 6

    /** Points a side, at most, and the finest spacing (the data's own, about 4 km). */
    private const val SIDE = 120
    private const val STEP_DEG = 1.0 / 24
    private const val DAY_MS = 86_400_000L

    /** The PNG reader the tiles go through ([CopernicusTiles.Png]). */
    object Png {
        fun decode(bytes: ByteArray): CopernicusTiles.Png = CopernicusTiles.Png.decode(bytes)
    }

    /** Visibility in metres for a pixel; NaN for land and no data (clear). */
    fun metres(argb: Int): Float {
        val grey = CopernicusTiles.grey(argb) ?: return Float.NaN
        return (grey * METRES_PER_LEVEL + METRES_AT_ZERO).toFloat()
    }

    /**
     * The newest day's picture over the area, as Kd490 (the app's measure of clarity, so the
     * visibility shown is this Secchi depth). [fetch] gets a tile's bytes, failing for a day
     * the service doesn't have with [ConditionsClient.ServiceRefusedException] (its 400).
     */
    fun picture(
        south: Double, west: Double, north: Double, east: Double, now: Long,
        pause: (Long) -> Unit = { Thread.sleep(it) }, fetch: (String) -> ByteArray
    ): SatelliteGrid {
        val s = (south - STEP_DEG).coerceAtLeast(-85.0)
        val n = (north + STEP_DEG).coerceAtMost(85.0)
        val w = (west - STEP_DEG).coerceAtLeast(-180.0)
        val e = (east + STEP_DEG).coerceAtMost(180.0)
        val span = CopernicusTiles.Span.over(s, w, n, e, MAX_ZOOM, MAX_TILES)

        // The newest day there is: a day not out yet is refused. Each picture is a whole day's
        // mean, so today's (UTC) is never out yet and isn't asked for. Only a refusal means the
        // day isn't out: anything else (a server down or busy, no connection, a broken answer)
        // would be the same for every day, or would pass over a day that is out. A server busy
        // for a moment is asked again after a pause, so a passing error doesn't lose the day to NASA's.
        val today = now / DAY_MS * DAY_MS
        var day = -1L
        var first: CopernicusTiles.Png? = null
        var refusal: IOException? = null
        for (back in 1..DAYS_BACK) {
            val d = today - back * DAY_MS
            val url = CopernicusTiles.tileUrl(LAYER, STYLE, span.z, span.x0, span.y0, d)
            try {
                first = CopernicusTiles.Png.decode(CopernicusTiles.fetchPatiently(url, fetch, pause))
                day = d
                break
            } catch (e: ConditionsClient.ServiceRefusedException) {
                refusal = e
            }
        }
        if (first == null) throw refusal ?: IOException("Copernicus has no water clarity for the last $DAYS_BACK days")

        val tiles = CopernicusTiles.fetchTiles(LAYER, STYLE, span, day, fetch, pause, mapOf(CopernicusTiles.key(span.x0, span.y0) to first))
        val grid = CopernicusTiles.gridOver(s, w, n, e, STEP_DEG, SIDE)
        val values = FloatArray(grid.size) { Float.NaN }
        val any = CopernicusTiles.sample(tiles, span.z, grid, { argb ->
            val m = metres(argb)
            if (m > 0f) (WaterClarity.SECCHI_FACTOR / m).toFloat() else Float.NaN
        }, values)
        if (!any) throw ConditionsClient.NoDataException("Copernicus has no water clarity here (land)")
        // Each day's picture is the mean of that day.
        return SatelliteGrid(SatelliteKind.WATER_CLARITY, grid, day + DAY_MS / 2, values, SatelliteGrid.COPERNICUS)
    }
}
