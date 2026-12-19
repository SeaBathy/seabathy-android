package au.opendepth.app.conditions

import java.io.IOException

/**
 * Sea level from the E.U. Copernicus Marine Service's global ocean model
 * (GLOBAL_ANALYSISFORECAST_PHY_001_024, 1/12°): its daily mean height of the sea surface (zos),
 * from a couple of days back to a week ahead, for the eddy forecast ([EddyForecast]). One
 * forecast comes out a day.
 *
 * Read from the service's open map tiles ([CopernicusTiles]) in a plain grey scale. The grey
 * levels were fitted to the service's own point values (GetFeatureInfo) in December 2026: 30
 * points over five tiles round south-east Australia and the Tasman Sea, from -0.07 to +0.90 m,
 * the worst 3 cm out. The colour range asked for is -1.5 to +1.5 m, but the shades don't follow
 * it exactly, hence the fit. Land comes back clear.
 *
 * Also the model's daily mean surface current (uo east, vo north, the top layer about half a
 * metre down), for where the currents meet ([Convergence]): from three days back, so the water's
 * last three days can be followed, to a week ahead. Asked for from -2 to +2 m/s in grey, whose
 * shades bend a little: fitted the same way in December 2026 to 48 points of the service's own
 * values at the model's cell middles in the Tasman Sea, from -1.70 to +1.57 m/s, the worst 4 cm/s out.
 */
object CopernicusModel {
    const val HOST = CopernicusTiles.HOST
    private const val LAYER = "GLOBAL_ANALYSISFORECAST_PHY_001_024/cmems_mod_glo_phy_anfc_0.083deg_P1D-m_202406/zos"
    private const val STYLE = "cmap:gray,range:-1.5/1.5"

    /** Sea surface height in metres for a grey level (see above). */
    const val METRES_PER_LEVEL = 0.011401
    const val METRES_AT_ZERO = -1.26505

    /** Zoom 5 tiles are about 4 km a pixel: finer than the sea level satellites' 25 km. */
    private const val MAX_ZOOM = 5
    /** Tiles a day at most: ten days of an area are then at most 40 tiles. */
    const val MAX_TILES_PER_DAY = 4

    /** Days asked for before today (UTC): the satellite sea level the forecast starts from is a day or two old. */
    const val DAYS_BEFORE = 2
    /** And after: the forecast shown runs a week ahead. */
    const val DAYS_AHEAD = 7

    /** The model's own spacing, and points a side at most. */
    private const val STEP_DEG = 1.0 / 12
    private const val SIDE = 120
    private const val DAY_MS = 86_400_000L

    /** The daily surface current's east and north parts. */
    private const val CURRENT_LAYER = "GLOBAL_ANALYSISFORECAST_PHY_001_024/cmems_mod_glo_phy-cur_anfc_0.083deg_P1D-m_202406/"
    private const val CURRENT_STYLE = "cmap:gray,range:-2/2"
    /** Current in m/s for a grey level g: [CURRENT_A] + [CURRENT_B] g + [CURRENT_C] g² (see above). */
    const val CURRENT_A = -1.96733
    const val CURRENT_B = 0.0186541
    const val CURRENT_C = -1.06828e-5
    /** The currents' days before today (UTC): the water is followed back three days from today's noon. */
    const val CURRENT_DAYS_BEFORE = 3
    const val CURRENT_DAYS_AHEAD = 7
    /**
     * Degrees past the area each side, so water followed back three days from near its edge mostly
     * stays on the grid: 2 degrees (about 220 km) is three days at 0.85 m/s. Faster water (a boundary
     * current at 1 to 2 m/s) can still leave it; [Convergence.ftle] then carries it on at its last
     * speed and gives its neighbours the time it was followed for. More would cost detail: an area's
     * tiles a day are at most [MAX_TILES_PER_DAY], so a wider grid is read from coarser ones.
     */
    const val CURRENT_PAD = 2.0

    /** Sea surface height in cm for a pixel; NaN for land and no data (clear). */
    fun centimetres(argb: Int): Float {
        val grey = CopernicusTiles.grey(argb) ?: return Float.NaN
        return ((grey * METRES_PER_LEVEL + METRES_AT_ZERO) * 100).toFloat()
    }

    /** Current in m/s (east or north part) for a pixel, within -2..+2; NaN for land and no data (clear). */
    fun metresPerSecond(argb: Int): Float {
        val g = CopernicusTiles.grey(argb) ?: return Float.NaN
        return (CURRENT_A + CURRENT_B * g + CURRENT_C * g * g).coerceIn(-2.0, 2.0).toFloat()
    }

    /**
     * The model's daily surface current over the area ([pad] degrees wider), [kind]'s part
     * ([SatelliteKind.MODEL_CURRENT_U] east or [SatelliteKind.MODEL_CURRENT_V] north), from
     * [CURRENT_DAYS_BEFORE] days before [now] to [CURRENT_DAYS_AHEAD] after: one grid a day.
     */
    fun currents(
        kind: SatelliteKind, south: Double, west: Double, north: Double, east: Double, now: Long, pad: Double,
        pause: (Long) -> Unit = { Thread.sleep(it) }, fetch: (String) -> ByteArray
    ): SatelliteGrid {
        val part = when (kind) {
            SatelliteKind.MODEL_CURRENT_U -> "uo"
            SatelliteKind.MODEL_CURRENT_V -> "vo"
            else -> throw IllegalArgumentException("not a model current: $kind")
        }
        val today = CopernicusTiles.dayOf(now)
        return days(
            kind, CURRENT_LAYER + part, CURRENT_STYLE, ::metresPerSecond, "currents",
            (south - pad).coerceAtLeast(-85.0), (west - pad).coerceAtLeast(-180.0),
            (north + pad).coerceAtMost(85.0), (east + pad).coerceAtMost(180.0),
            today - CURRENT_DAYS_BEFORE * DAY_MS, today + CURRENT_DAYS_AHEAD * DAY_MS, pause, fetch
        )
    }

    /**
     * The model's sea level over the area ([pad] degrees wider, as the satellite sea level is
     * fetched) from [DAYS_BEFORE] days before [now] to [DAYS_AHEAD] after: one grid a day.
     */
    fun forecast(
        south: Double, west: Double, north: Double, east: Double, now: Long, pad: Double,
        pause: (Long) -> Unit = { Thread.sleep(it) }, fetch: (String) -> ByteArray
    ): SatelliteGrid {
        val today = CopernicusTiles.dayOf(now)
        return seaLevelDays(
            (south - pad).coerceAtLeast(-85.0), (west - pad).coerceAtLeast(-180.0),
            (north + pad).coerceAtMost(85.0), (east + pad).coerceAtMost(180.0),
            today - DAYS_BEFORE * DAY_MS, today + DAYS_AHEAD * DAY_MS, pause, fetch
        )
    }

    /**
     * The model's sea level over the area, in cm, for each UTC day from [firstDay] to [lastDay]
     * that it has: days the service refuses at the start (not kept) are passed over, and the
     * first refused after that ends the run (the forecast goes no further). [fetch] gets a tile's
     * bytes, failing for a day the service doesn't have with [ConditionsClient.ServiceRefusedException].
     */
    fun seaLevelDays(
        south: Double, west: Double, north: Double, east: Double, firstDay: Long, lastDay: Long,
        pause: (Long) -> Unit = { Thread.sleep(it) }, fetch: (String) -> ByteArray
    ): SatelliteGrid = days(SatelliteKind.MODEL_SEA_LEVEL, LAYER, STYLE, ::centimetres, "sea level", south, west, north, east, firstDay, lastDay, pause, fetch)

    /**
     * [kind]'s daily [layer] (in [style], each pixel read through [decode]) over the area for each
     * UTC day from [firstDay] to [lastDay] that the model has, as [seaLevelDays] says; [what] names
     * it in the errors.
     */
    private fun days(
        kind: SatelliteKind, layer: String, style: String, decode: (Int) -> Float, what: String,
        south: Double, west: Double, north: Double, east: Double, firstDay: Long, lastDay: Long,
        pause: (Long) -> Unit, fetch: (String) -> ByteArray
    ): SatelliteGrid {
        val grid = CopernicusTiles.gridOver(south, west, north, east, STEP_DEG, SIDE)
        val span = CopernicusTiles.Span.over(grid.south, grid.west, grid.north, grid.east, MAX_ZOOM, MAX_TILES_PER_DAY)
        val days = ArrayList<FloatArray>()
        var start = -1L
        var refusal: IOException? = null
        var day = CopernicusTiles.dayOf(firstDay)
        while (day <= lastDay) {
            val tiles = try {
                CopernicusTiles.fetchTiles(layer, style, span, day, fetch, pause)
            } catch (e: ConditionsClient.ServiceRefusedException) {
                refusal = e
                if (days.isNotEmpty()) break
                day += DAY_MS
                continue
            }
            val values = FloatArray(grid.size) { Float.NaN }
            val any = CopernicusTiles.sample(tiles, span.z, grid, decode, values)
            if (!any && days.isEmpty()) throw ConditionsClient.NoDataException("The ocean model has no $what here (land)")
            if (days.isEmpty()) start = day
            days += values
            day += DAY_MS
        }
        if (days.size < 2) throw refusal ?: ConditionsClient.NoDataException("The ocean model has no forecast for these days")
        val all = FloatArray(grid.size * days.size)
        days.forEachIndexed { k, v -> System.arraycopy(v, 0, all, k * grid.size, grid.size) }
        // Each day's grid is the mean of that day.
        return SatelliteGrid(kind, grid, start + DAY_MS / 2, all, SatelliteGrid.COPERNICUS, days = days.size)
    }
}
