package au.opendepth.app.storage

import au.opendepth.app.model.RoutePoint
import au.opendepth.app.track.TrackPoint
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.IOException
import java.io.InputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Reads waypoints, routes and tracks from a GPX 1.0/1.1 file (from a
 * chartplotter, OpenCPN, Navionics…). Pure JVM XML, unit-tested.
 */
object GpxImporter {

    /** [group] is a GPX `<type>` (or a KML folder's name), null when it has none or only a generic one. */
    data class ImportedWaypoint(
        val name: String?,
        val description: String?,
        val lat: Double,
        val lng: Double,
        val group: String? = null
    )
    data class ImportedRoute(val name: String?, val points: List<RoutePoint>)
    data class ImportedTrack(val name: String?, val points: List<TrackPoint>)
    /** [skipped] counts the points left out because their position is missing or impossible. */
    data class Result(
        val waypoints: List<ImportedWaypoint>,
        val routes: List<ImportedRoute>,
        val tracks: List<ImportedTrack>,
        val skipped: Int = 0
    )

    fun parse(input: InputStream): Result {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            // No DTDs or external entities: a GPX file comes from anywhere.
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            isExpandEntityReferences = false
        }
        val document = runCatching { factory.newDocumentBuilder().parse(input) }
            .getOrElse { throw IOException("This GPX file is damaged or incomplete. Export it again and retry.", it) }
        val root = document.documentElement
        if (root == null || root.localNameOrTag() != "gpx") throw IOException("This file isn't GPX")

        var skipped = 0
        fun Element.place(): Pair<Double, Double>? = latLng().also { if (it == null) skipped++ }

        val waypoints = root.childElements("wpt").mapNotNull { wpt ->
            val (lat, lng) = wpt.place() ?: return@mapNotNull null
            ImportedWaypoint(wpt.childText("name"), wpt.childText("desc") ?: wpt.childText("cmt"), lat, lng, groupFromType(wpt.childText("type")))
        }
        val routes = root.childElements("rte").mapNotNull { rte ->
            val points = rte.childElements("rtept").mapNotNull { pt ->
                val (lat, lng) = pt.place() ?: return@mapNotNull null
                RoutePoint(lat, lng, pt.childText("name"))
            }
            if (points.size < 2) null else ImportedRoute(rte.childText("name"), points)
        }
        val tracks = root.childElements("trk").mapNotNull { trk ->
            val points = mutableListOf<TrackPoint>()
            trk.childElements("trkseg").forEach { seg ->
                val segment = seg.childElements("trkpt").mapNotNull { pt ->
                    val (lat, lng) = pt.place() ?: return@mapNotNull null
                    TrackPoint(pt.childText("time")?.let(::parseTime) ?: 0L, lat, lng)
                }
                // A later <trkseg> (a pause, or lost GPS) starts a new line, not a jump across.
                segment.forEachIndexed { i, p -> points += if (i == 0 && points.isNotEmpty()) p.copy(breakBefore = true) else p }
            }
            if (points.size < 2) null else ImportedTrack(trk.childText("name"), points)
        }
        return Result(waypoints, routes, tracks, skipped)
    }

    /**
     * A waypoint's `<type>` as its group. Some apps write the same word on every waypoint
     * ("WPT", "user"): that is no group.
     */
    internal fun groupFromType(type: String?): String? {
        val group = au.opendepth.app.data.WaypointGroups.clean(type) ?: return null
        return group.takeUnless { it.lowercase(java.util.Locale.ROOT) in GENERIC_TYPES }
    }

    private val GENERIC_TYPES = setOf("wpt", "waypoint", "waypoints", "user")

    /** GPX times are ISO 8601 UTC ("2024-06-21T03:15:00Z", sometimes with an offset or fractions). */
    private fun parseTime(text: String): Long? =
        runCatching { java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { java.time.Instant.parse(text).toEpochMilli() }.getOrNull()

    private fun Element.latLng(): Pair<Double, Double>? {
        val lat = getAttribute("lat").toDoubleOrNull() ?: return null
        val lng = getAttribute("lon").toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
        return lat to lng
    }

    private fun Node.localNameOrTag(): String = (localName ?: nodeName).substringAfter(':')

    private fun Element.childElements(name: String): List<Element> {
        val out = mutableListOf<Element>()
        val nodes = childNodes
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            if (node is Element && node.localNameOrTag() == name) out += node
        }
        return out
    }

    private fun Element.childText(name: String): String? =
        childElements(name).firstOrNull()?.textContent?.trim()?.takeIf { it.isNotEmpty() }
}
