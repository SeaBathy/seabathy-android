package au.opendepth.app.conditions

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
        val picture = CopernicusTiles.newest(
            LAYER, STYLE, south, west, north, east, now, DAYS_BACK, STEP_DEG, SIDE, MAX_ZOOM, MAX_TILES, "water clarity",
            { argb ->
                val m = metres(argb)
                if (m > 0f) (WaterClarity.SECCHI_FACTOR / m).toFloat() else Float.NaN
            }, fetch, pause
        )
        // Each day's picture is the mean of that day.
        return SatelliteGrid(SatelliteKind.WATER_CLARITY, picture.grid, picture.day + DAY_MS / 2, picture.values, SatelliteGrid.COPERNICUS)
    }
}
