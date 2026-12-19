package au.opendepth.app.conditions

import au.opendepth.app.util.DisplayTime
import java.io.IOException
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/**
 * Sea temperature from the geostationary satellites' hourly passes: for each cell, the newest clear
 * value of the last [HOURS] hours ([composite]). Only where GOES-West or GOES-East sees, that is the
 * Americas and the eastern Pacific: no open hourly source covers Australia or Asia (Himawari's
 * come as whole-disc files of tens of megabytes, or months late), so the map is offered only for an
 * area whose middle one of them sees ([mapChoices]). Fetched every hour while its map shows
 * ([due]), never in the daily round. Cloud leaves gaps, so it never feeds the temperature breaks,
 * fronts or temperature lines. Pure Kotlin, unit-tested.
 */
object HourlySeaTemp {

    /** Hours of passes asked for: a cell clouded over in the newest takes an earlier one's value. */
    const val HOURS = 6
    /** A pass older than this is left out, whatever the server still has. */
    const val MAX_AGE_MS = 12 * 3_600_000L
    /** ACSPO's quality levels run 0 to 5: 4 and 5 are the clear, trusted values. */
    const val MIN_QUALITY = 4
    /** Cells a side at most: the 2 km grid is thinned to fit. */
    const val MAX_SIDE = 120
    /** While the map shows, a fresh look at most this often (the passes come hourly). */
    const val EVERY_MS = 3_600_000L
    /** The satellites' grid, in degrees. */
    private const val RESOLUTION = 0.02

    /**
     * Where each satellite's hourly sea temperature comes from. [subLng]: where it sits over the
     * equator, for picking the one that sees an area best. [northFirst]: the server's latitudes run
     * north to south. [quality]: the quality variable fetched with the temperature, if any.
     */
    enum class Source(
        val id: String, val base: String, val dataset: String, val variable: String, val quality: String?,
        val northFirst: Boolean, val subLng: Double,
        /** The server's own extent (south, west, north, east): a request past it is refused. */
        val extent: DoubleArray,
        /** The credit its terms ask for. */
        val credit: String
    ) {
        GOES_WEST(
            "goes18", "https://coastwatch.pfeg.noaa.gov/erddap", "goes_west", "sea_surface_temperature", "quality_level",
            northFirst = true, subLng = -137.2, extent = doubleArrayOf(-89.99, -179.99, 89.99, 179.99),
            credit = "These data were provided by Group for High Resolution Sea Surface Temperature (GHRSST) and the National Oceanic and Atmospheric Administration (NOAA)."
        ),
        GOES_EAST(
            "goes19", "https://cwcgom.aoml.noaa.gov/erddap", "goes19SSThourly", "sst", null,
            northFirst = false, subLng = -75.2, extent = doubleArrayOf(-59.99, -133.99, 59.99, -16.01),
            credit = "Sea temperature (hourly): NOAA GOES-19, via NOAA CoastWatch Caribbean and Gulf of America Regional Node / Atlantic OceanWatch (NOAA AOML)"
        );

        companion object {
            fun of(id: String?): Source? = entries.firstOrNull { it.id == id }
        }
    }

    /** What the app says about where hourly values reach. */
    const val WHERE = "Hourly satellite sea temperature reaches only the Americas and the eastern Pacific (the GOES satellites); " +
        "no open hourly source covers Australia or Asia."

    /** [lng] brought into -180..180. */
    fun normalLng(lng: Double): Double {
        var x = lng
        while (x > 180) x -= 360
        while (x < -180) x += 360
        return x
    }

    /**
     * The satellites that see [lat]/[lng], the one overhead nearer first: GOES-West from 165°E across
     * the date line to 100°W, GOES-East from 134°W to 16°W, each to 60° north and south.
     */
    fun goesCoverage(lat: Double, lng: Double): List<Source> {
        if (abs(lat) > MAX_LAT) return emptyList()
        val x = normalLng(lng)
        val out = mutableListOf<Source>()
        if (x >= 165.0 || x <= -100.0) out += Source.GOES_WEST
        if (x >= -134.0 && x <= -16.0) out += Source.GOES_EAST
        return out.sortedBy { abs(normalLng(x - it.subLng)) }
    }

    fun covers(lat: Double, lng: Double): Boolean = goesCoverage(lat, lng).isNotEmpty()

    /** Whether the hourly passes see [a]'s middle. */
    fun covers(a: ConditionsArea): Boolean = covers((a.south + a.north) / 2, (a.west + a.east) / 2)

    /**
     * "Show on the map"'s choices for an area whose middle is [centre]: [base], with the hourly map
     * after the satellite's daily ones only where the hourly passes see. So it never shows as an
     * empty choice in Australia.
     */
    fun mapChoices(base: List<ColourChoice>, centre: Pair<Double, Double>?): List<ColourChoice> {
        val plain = base.filter { it != ColourChoice.SEA_TEMP_HOURLY }
        if (centre == null || !covers(centre.first, centre.second)) return plain
        val after = plain.indexOfLast { it == ColourChoice.SEA_TEMP_BLEND || it == ColourChoice.SEA_TEMP_BREAKS || it == ColourChoice.SEA_TEMP_SATELLITE }
        return plain.toMutableList().apply { add(if (after < 0) size else after + 1, ColourChoice.SEA_TEMP_HOURLY) }
    }

    /** A fresh look is due: never tried, an hour since the last try, or the clock went back. */
    fun due(lastTry: Long?, now: Long): Boolean = lastTry == null || now - lastTry >= EVERY_MS || lastTry > now + EVERY_MS

    /** The requests for the area, best first: one per satellite that sees its middle. */
    fun urls(south: Double, west: Double, north: Double, east: Double): List<Pair<Source, String>> =
        goesCoverage((south + north) / 2, (west + east) / 2).mapNotNull { source -> url(source, south, west, north, east)?.let { source to it } }

    /**
     * One griddap request for [source]'s last [HOURS] hours over the area (with its quality, where it
     * has one), cut to what the server covers and thinned to at most [MAX_SIDE] cells a side. Null
     * when none of the area is the server's.
     */
    fun url(source: Source, south: Double, west: Double, north: Double, east: Double): String? {
        val e0 = source.extent
        val s = south.coerceIn(e0[0], e0[2])
        val n = north.coerceIn(e0[0], e0[2])
        val w = normalLng(west).coerceIn(e0[1], e0[3])
        val e = normalLng(east).coerceIn(e0[1], e0[3])
        if (n - s < RESOLUTION / 2 || e - w < RESOLUTION / 2) return null
        val stride = max(1, ceil(max(n - s, e - w) / RESOLUTION / MAX_SIDE - 1e-9).toInt())
        fun f(v: Double) = String.format(Locale.US, "%.3f", v)
        val lat = if (source.northFirst) "(${f(n)}):$stride:(${f(s)})" else "(${f(s)}):$stride:(${f(n)})"
        val box = "%5Blast-${HOURS - 1}:1:last%5D%5B$lat%5D%5B(${f(w)}):$stride:(${f(e)})%5D"
        val variables = listOfNotNull(source.variable, source.quality).joinToString(",") { it + box }
        return "${source.base}/griddap/${source.dataset}.nc?$variables"
    }

    /**
     * [source]'s answer (a NetCDF-3 file of [HOURS] hourly grids) as one picture: each cell the
     * newest value of quality [MIN_QUALITY] or better (where the source gives one) no older than
     * [MAX_AGE_MS]; dated by the newest hour that gave a value. Throws
     * [ConditionsClient.NoDataException] when cloud (or an old feed) leaves nothing.
     */
    fun composite(bytes: ByteArray, source: Source, nowMillis: Long): SatelliteGrid {
        val file = NetCdf3.read(bytes)
        val sst = file[source.variable] ?: throw IOException("NOAA sent no hourly sea temperature")
        val quality = source.quality?.let { file[it] }
        val times = file["time"]?.values ?: throw IOException("NOAA sent no times")
        val latAxis = file["latitude"]?.values ?: throw IOException("NOAA sent no latitudes")
        val lngAxis = (file["longitude"]?.values ?: throw IOException("NOAA sent no longitudes")).map(::normalLng)
        val rows = latAxis.size
        val cols = lngAxis.size
        val cells = rows * cols
        if (sst.values.size != times.size * cells || (quality != null && quality.values.size != sst.values.size)) {
            throw IOException("NOAA sent an unexpected table")
        }
        val fill = sst.number("_FillValue")
        val qualityFill = quality?.number("_FillValue")
        val rowOrder = latAxis.indices.sortedBy { latAxis[it] }
        val colOrder = lngAxis.indices.sortedBy { lngAxis[it] }
        val grid = GeoGrid(DoubleArray(rows) { latAxis[rowOrder[it]] }, DoubleArray(cols) { lngAxis[colOrder[it]] })
        val values = FloatArray(grid.size) { Float.NaN }
        // Newest first: a cell takes the first clear value it meets.
        val hours = times.indices.sortedByDescending { times[it] }
        var newest = Long.MIN_VALUE
        for (t in hours) {
            val millis = (times[t] * 1000).toLong()
            if (nowMillis - millis > MAX_AGE_MS) continue
            var used = false
            for (r in 0 until rows) for (c in 0 until cols) {
                val at = grid.index(r, c)
                if (!values[at].isNaN()) continue
                val k = t * cells + rowOrder[r] * cols + colOrder[c]
                val v = sst.values[k]
                if (!valid(v, fill)) continue
                if (quality != null) {
                    val q = quality.values[k]
                    if (q.isNaN() || q == qualityFill || q < MIN_QUALITY) continue
                }
                values[at] = v.toFloat()
                used = true
            }
            if (used) newest = max(newest, millis)
        }
        if (newest == Long.MIN_VALUE) throw ConditionsClient.NoDataException("No clear hourly satellite passes here in the last $HOURS hours (cloud, or land)")
        return SatelliteGrid(SatelliteKind.SEA_TEMP_HOURLY, grid, newest, values, source.id)
    }

    /** A real sea temperature: not the fill value, not NaN, and within what the sea can be. */
    private fun valid(v: Double, fill: Double?): Boolean =
        !v.isNaN() && (fill == null || v != fill) && v > MIN_C && v < MAX_C

    /**
     * When the passes run to, in the zone times are shown in: "14:00" on [nowMillis]'s day, else
     * "Tue 14:00" within the week, else "9 Dec 14:00" (a saved picture can be weeks old offline);
     * with the zone's tag when it isn't the phone's.
     */
    fun passTime(
        millis: Long, nowMillis: Long, zone: java.time.ZoneId = DisplayTime.zoneId, locale: Locale = Locale.getDefault()
    ): String {
        val today = DisplayTime.startOfDay(nowMillis, 0, zone)
        val sameDay = DisplayTime.startOfDay(millis, 0, zone) == today
        val thisWeek = millis >= DisplayTime.startOfDay(nowMillis, -6, zone)
        val pattern = if (sameDay) "HH:mm" else if (thisWeek) "EEE HH:mm" else "d MMM HH:mm"
        return DisplayTime.format(pattern, millis, zone, locale) + DisplayTime.tag(millis)?.let { " $it" }.orEmpty()
    }

    /** The credits for a saved hourly picture: its satellite's, or both when it wasn't noted. */
    fun credits(picture: SatelliteGrid): List<String> =
        Source.of(picture.source)?.let { listOf(it.credit) } ?: Source.entries.map { it.credit }

    private const val MAX_LAT = 60.0
    private const val MIN_C = -3.0
    private const val MAX_C = 40.0
}
