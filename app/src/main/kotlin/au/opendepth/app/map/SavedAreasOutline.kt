package au.opendepth.app.map

import au.opendepth.app.model.LayerKind
import au.opendepth.app.nav.NavGeo
import au.opendepth.app.tides.TIDE_REACH_M
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * What is saved on the phone for use with no signal, as the offline test outlines it on the
 * chart: map packs, depth layers and charts (white), sea conditions areas (cyan) and saved tide
 * places with the distance their tides are used over (amber). Pure: the GeoJSON, the labels and
 * what is missing at a place are worked out here, from lists the caller reads.
 */
object SavedAreasOutline {

    enum class Kind(val code: String) {
        /** An offline map pack (MBTiles). */
        PACK("m"),
        /** A depth layer (GeoTIFF or high-detail download). */
        DEPTH("m"),
        /** A chart made on the phone. */
        CHART("m"),
        /** Saved sea conditions. */
        SEA("s")
    }

    /** A saved area: [label] is drawn along its outline, [detail] goes in the list. */
    data class Area(
        val kind: Kind,
        val name: String,
        val detail: String,
        val west: Double,
        val south: Double,
        val east: Double,
        val north: Double,
        /** The deepest zoom a map pack holds; null for anything else. */
        val maxZoom: Int? = null,
        /** When saved sea conditions run out (millis); null for anything else, or satellite only. */
        val untilMillis: Long? = null
    ) {
        val label: String get() = "$name: $detail"

        fun contains(lat: Double, lng: Double): Boolean =
            lat in south..north && (if (west <= east) lng in west..east else lng >= west || lng <= east)
    }

    /** A place with saved tides, used within [reachM] of it until [untilMillis]. */
    data class TideSpot(val name: String, val lat: Double, val lng: Double, val untilMillis: Long, val reachM: Double = TIDE_REACH_M)

    data class Saved(val areas: List<Area>, val tides: List<TideSpot>) {
        val isEmpty: Boolean get() = areas.isEmpty() && tides.isEmpty()
    }

    /** Below this a map pack is a gap when zoomed in: offline downloads go to 14 for detail. */
    const val DETAIL_ZOOM = 14

    /** Points on a tide place's circle. */
    private const val CIRCLE_POINTS = 64

    /** What kind of saved area a layer is; null for an online one (an XYZ link), which isn't saved. */
    fun kindOf(kind: LayerKind): Kind? = when (kind) {
        LayerKind.MBTILES -> Kind.PACK
        LayerKind.GEOTIFF -> Kind.DEPTH
        LayerKind.CHART -> Kind.CHART
        LayerKind.XYZ -> null
    }

    /** "Map pack, zoom 8-14", "Depths", "Chart", with "(hidden)" for a layer switched off. */
    fun layerDetail(kind: Kind, minZoom: Int?, maxZoom: Int?, visible: Boolean): String {
        val what = when (kind) {
            Kind.PACK -> when {
                minZoom != null && maxZoom != null -> "map pack, zoom $minZoom-$maxZoom"
                maxZoom != null -> "map pack, to zoom $maxZoom"
                else -> "map pack"
            }
            Kind.DEPTH -> "depths"
            Kind.CHART -> "chart"
            Kind.SEA -> "sea conditions"
        }
        return what + if (visible) "" else " (hidden)"
    }

    /** "Sea conditions to Sat 20 Dec", or what's saved when the forecast has run out or there is none. */
    fun seaDetail(untilMillis: Long?, now: Long, day: (Long) -> String): String = when {
        untilMillis == null -> "sea conditions, satellite only"
        untilMillis <= now -> "sea conditions, forecast ran out ${day(untilMillis)}"
        else -> "sea conditions to ${day(untilMillis)}"
    }

    /** "Tides to 3 Mar 2027". */
    fun tideLabel(spot: TideSpot, date: (Long) -> String): String = "${spot.name}: tides to ${date(spot.untilMillis)}"

    /**
     * One FeatureCollection: each area's outline as a closed line (k = "m" maps and depths, "s"
     * sea), each tide place's circle (k = "t") and its centre point (k = "tp"); t is the label.
     */
    fun geoJson(saved: Saved, tideDate: (Long) -> String): String {
        val features = mutableListOf<String>()
        for (a in saved.areas) {
            // Across the date line the east edge goes on past 180, so the box isn't drawn round the world.
            val east = if (a.west > a.east) a.east + 360 else a.east
            val ring = listOf(a.west to a.south, east to a.south, east to a.north, a.west to a.north, a.west to a.south)
            features += line(ring, a.kind.code, a.label)
        }
        for (t in saved.tides) {
            features += line(circle(t.lat, t.lng, t.reachM), "t", tideLabel(t, tideDate))
            features += GeoJson.point(t.lat, t.lng, props("tp", t.name))
        }
        return GeoJson.featureCollection(features)
    }

    /** What a place has saved, for the readiness list: null in a field means nothing saved there. */
    data class Here(
        /** The deepest zoom of the map packs over the place; null when none covers it. */
        val mapMaxZoom: Int?,
        val depthNames: List<String>,
        /** The latest end of the sea conditions saved over the place (still running); null when none. */
        val seaUntil: Long?,
        /** The latest end of saved tides used at the place; null when none. */
        val tideUntil: Long?
    )

    fun here(lat: Double, lng: Double, saved: Saved, now: Long): Here {
        val over = saved.areas.filter { it.contains(lat, lng) }
        return Here(
            // A pack whose deepest zoom isn't known yet counts as detailed, not as missing.
            mapMaxZoom = over.filter { it.kind == Kind.PACK }.maxOfOrNull { it.maxZoom ?: DETAIL_ZOOM },
            depthNames = over.filter { it.kind == Kind.DEPTH || it.kind == Kind.CHART }.map { it.name },
            seaUntil = over.filter { it.kind == Kind.SEA }.mapNotNull { it.untilMillis }.filter { it > now }.maxOrNull(),
            tideUntil = saved.tides.filter { it.untilMillis > now && NavGeo.distanceM(lat, lng, it.lat, it.lng) <= it.reachM }
                .maxOfOrNull { it.untilMillis }
        )
    }

    /** What's missing at a place, in a few words each: empty when everything is saved there. */
    fun gaps(here: Here): List<String> = buildList {
        when {
            here.mapMaxZoom == null -> add("no saved map tiles")
            here.mapMaxZoom < DETAIL_ZOOM -> add("no saved map tiles above zoom ${here.mapMaxZoom}")
        }
        if (here.depthNames.isEmpty()) add("no depth layer")
        if (here.seaUntil == null) add("no sea conditions")
        if (here.tideUntil == null) add("no saved tides")
    }

    /** "At the crosshair: no depth layer, no saved tides." or that nothing is missing. */
    fun gapSentence(where: String, gaps: List<String>): String =
        if (gaps.isEmpty()) "$where: map tiles, depths, sea conditions and tides are all saved."
        else "$where: ${gaps.joinToString(", ")}."

    private fun line(points: List<Pair<Double, Double>>, kind: String, label: String): String {
        val coordinates = points.joinToString(",") { (lng, lat) -> "[$lng,$lat]" }
        return """{"type":"Feature","geometry":{"type":"LineString","coordinates":[$coordinates]},"properties":${props(kind, label)}}"""
    }

    private fun props(kind: String, label: String) = """{"k":"$kind","t":"${GeoJson.jsonEscape(label)}"}"""

    /** A circle of [radiusM] round a place, as lng/lat pairs, closed. */
    internal fun circle(lat: Double, lng: Double, radiusM: Double): List<Pair<Double, Double>> {
        val d = radiusM / EARTH_RADIUS_M
        val lat1 = lat * PI / 180
        val lng1 = lng * PI / 180
        val points = (0 until CIRCLE_POINTS).map { i ->
            val bearing = 2 * PI * i / CIRCLE_POINTS
            val lat2 = asin(sin(lat1) * cos(d) + cos(lat1) * sin(d) * cos(bearing))
            val lng2 = lng1 + atan2(sin(bearing) * sin(d) * cos(lat1), cos(d) - sin(lat1) * sin(lat2))
            val lngDeg = ((lng2 * 180 / PI + 540) % 360) - 180
            lngDeg to lat2 * 180 / PI
        }
        return points + points.first()
    }

    private const val EARTH_RADIUS_M = 6_371_008.8
}
