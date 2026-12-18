package au.opendepth.app.conditions

import au.opendepth.app.model.Waypoint
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavGeo
import java.util.Locale

/**
 * Sea readings at the marks on screen: a short line over each waypoint, wreck and artificial
 * reef ("24.1 °C · 0.8 kn NE · wind 12 kn SE") for the time on the slider, read from the saved
 * area on show. Pure (no Android), unit-tested; the map layer is [ConditionsFeature]'s.
 */
object MarkReadings {

    enum class Kind { WAYPOINT, WRECK, REEF }

    /** A place on the chart that can carry a reading. */
    data class Mark(val id: String, val lat: Double, val lng: Double, val kind: Kind)

    /** A mark and its line. */
    data class Labelled(val mark: Mark, val label: String)

    /** At most this many marks carry a line: the ones nearest the middle of the screen. */
    const val MAX_MARKS = 30

    /** Marks closer than this share one line (a waypoint dropped on a wreck): the waypoint's. */
    const val MERGE_WITHIN_M = 40.0

    /** The lines show from this zoom in. */
    const val MIN_ZOOM = 9.0

    /**
     * The marks to label: nearest [centreLat]/[centreLng] first, at most [max]. Marks within
     * [mergeWithinM] of one another count once; a waypoint wins over a wreck or reef there.
     */
    fun pick(marks: List<Mark>, centreLat: Double, centreLng: Double, max: Int = MAX_MARKS, mergeWithinM: Double = MERGE_WITHIN_M): List<Mark> {
        if (max <= 0 || marks.isEmpty()) return emptyList()
        val byDistance = marks.map { it to NavGeo.distanceM(centreLat, centreLng, it.lat, it.lng) }.sortedBy { it.second }
        val kept = ArrayList<Pair<Mark, Double>>(max)
        for ((mark, distance) in byDistance) {
            // Once full, only a waypoint beside a kept mark can still change anything.
            if (kept.size >= max && distance > kept.maxOf { it.second } + mergeWithinM) break
            val near = kept.indexOfFirst { NavGeo.distanceM(it.first.lat, it.first.lng, mark.lat, mark.lng) < mergeWithinM }
            if (near >= 0) {
                if (mark.kind == Kind.WAYPOINT && kept[near].first.kind != Kind.WAYPOINT) kept[near] = mark to distance
                continue
            }
            if (kept.size < max) kept += mark to distance
        }
        return kept.sortedBy { it.second }.map { it.first }
    }

    /**
     * The line for a reading: sea temperature, then the current (where it runs to), then the wind
     * (where it comes from), in the user's units; parts not known are left out, and nothing at all
     * gives "". Compass letters, no arrows: the map's built-in letters have none.
     */
    fun label(reading: SeaReading, format: NavFormat): String {
        val parts = ArrayList<String>(3)
        reading.seaTempC?.let { parts += format.temperature(it) }
        val current = reading.currentKn
        val towards = reading.currentTowardsDeg
        if (current != null && towards != null) parts += "${format.current(current)} ${ConditionsFeature.compass(towards)}"
        val wind = reading.windKn
        val from = reading.windFromDeg
        if (wind != null && from != null) parts += "wind ${format.windWhole(wind)} ${ConditionsFeature.compass(from)}"
        return parts.joinToString(" · ")
    }

    /** The waypoints inside [south]..[north], [west]..[east] (the chart on screen) as marks. */
    fun waypointsIn(waypoints: List<Waypoint>, south: Double, west: Double, north: Double, east: Double): List<Mark> =
        waypoints.filter { it.lat in south..north && it.lng in west..east }.map { Mark(it.id, it.lat, it.lng, Kind.WAYPOINT) }

    /**
     * The lines for [marks] at [time], read from [area]: none for a mark outside it, on land
     * ([seaAt] false: the coastline the colours are cut at), or with nothing known there.
     * At most [max], nearest [centreLat]/[centreLng] first.
     */
    fun labels(
        marks: List<Mark>, area: ConditionsArea, time: Long, format: NavFormat,
        centreLat: Double, centreLng: Double, seaAt: (Double, Double) -> Boolean?, max: Int = MAX_MARKS
    ): List<Labelled> {
        val inside = marks.filter { area.contains(it.lat, it.lng) }
        val out = ArrayList<Labelled>(max.coerceAtLeast(0))
        // A few spare, for marks on land near the middle (a ramp, a waypoint ashore).
        for (mark in pick(inside, centreLat, centreLng, max * 3)) {
            if (out.size >= max) break
            val sea = seaAt(mark.lat, mark.lng)
            if (sea == false) continue
            val line = label(SeaReadings.at(area, mark.lat, mark.lng, time, sea), format)
            if (line.isNotEmpty()) out += Labelled(mark, line)
        }
        return out
    }

    /** The map's GeoJSON: a point at each mark with its "label". */
    fun geoJson(labelled: List<Labelled>): String {
        val sb = StringBuilder("""{"type":"FeatureCollection","features":[""")
        labelled.forEachIndexed { i, l ->
            if (i > 0) sb.append(',')
            sb.append(String.format(Locale.US, """{"type":"Feature","geometry":{"type":"Point","coordinates":[%.6f,%.6f]},"properties":{"label":""", l.mark.lng, l.mark.lat))
            sb.append(quote(l.label)).append("}}")
        }
        return sb.append("]}").toString()
    }

    /** Whether every letter of [text] is one the map's built-in font has (U+0000-01FF, U+2000-20FF). */
    fun drawable(text: String): Boolean = text.all { it.code in 0x0000..0x01FF || it.code in 0x2000..0x20FF }

    private fun quote(text: String): String {
        val sb = StringBuilder(text.length + 2).append('"')
        for (c in text) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c < ' ' -> sb.append(String.format(Locale.US, "\\u%04x", c.code))
                else -> sb.append(c)
            }
        }
        return sb.append('"').toString()
    }
}
