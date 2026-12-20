package au.opendepth.app.map

import android.graphics.Color
import au.opendepth.app.ui.InfoCard
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.util.Locale
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan

/**
 * Mapped seagrass beds from Seamap Australia's National Benthic Habitat Layer (IMAS, CC BY 4.0),
 * drawn from the IMAS map service's pictures (online only; the chart keeps recent ones in its
 * cache). The outlines as data are far too big to fetch (a test of 200 was 39 MB), so a tap asks
 * the service what is under that one point. IMAS's geoserver is the layer's only live service (its
 * other copy is the whole layer as a 900 MB download), checked 2026-12-20: when it is down the
 * layer draws nothing and a tap gets [notAnsweringCard].
 */
object Seagrass {

    const val LAYER = "seamap:SeamapAus_NBHL_seagrass"
    const val WMS = "https://geoserver.imas.utas.edu.au/geoserver/seamap/wms"

    /** The map's tiles: MapLibre fills in each tile's box. */
    const val TILES = "$WMS?service=WMS&version=1.1.1&request=GetMap&layers=$LAYER&styles=&srs=EPSG:3857" +
        "&bbox={bbox-epsg-3857}&width=256&height=256&format=image/png&transparent=true"

    const val MIN_ZOOM = 8f
    const val MAX_ZOOM = 14f
    const val OPACITY = 0.55f
    const val COLOUR = "#22C55E"

    /** Where the layer has data: Australian waters (as the seabed samples). */
    fun covers(lat: Double, lng: Double): Boolean = SeabedSampleTiles.covers(lat, lng)

    /** The query picture's side in pixels; the tap is its middle pixel. */
    private const val SIDE = 101

    /** Web Mercator's half width in metres. */
    private const val HALF_WORLD = 20037508.342789244

    /**
     * The service's answer for what is under ([lat], [lng]) on the chart at [zoom]: a small
     * picture round the point, one chart pixel to each of its pixels, asked for its middle pixel.
     */
    fun featureInfoUrl(lat: Double, lng: Double, zoom: Double): String {
        val x = lng / 180.0 * HALF_WORLD
        val y = ln(tan(PI / 4 + Math.toRadians(lat.coerceIn(-85.0, 85.0)) / 2)) / PI * HALF_WORLD
        // MapLibre's world is 512 pixels wide at zoom 0.
        val pixel = 2 * HALF_WORLD / (512.0 * 2.0.pow(zoom))
        val half = pixel * SIDE / 2
        fun f(v: Double) = String.format(Locale.US, "%.2f", v)
        return "$WMS?service=WMS&version=1.1.1&request=GetFeatureInfo&layers=$LAYER&query_layers=$LAYER&styles=" +
            "&srs=EPSG:3857&bbox=${f(x - half)},${f(y - half)},${f(x + half)},${f(y + half)}" +
            "&width=$SIDE&height=$SIDE&x=${SIDE / 2}&y=${SIDE / 2}&info_format=application/json&feature_count=5"
    }

    /** One mapped bed: where, which seagrass, and the survey it is from. */
    data class Patch(
        val location: String? = null,
        val species: String? = null,
        val survey: String? = null,
        val year: String? = null,
        val source: String? = null,
        val zone: String? = null,
        val link: String? = null
    )

    private fun JsonObject.text(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", true) }

    /** Reads the service's answer: the beds under the point (none is an empty list). Throws when it isn't an answer. */
    fun parseFeatureInfo(text: String): List<Patch> {
        val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
            ?: throw IOException("the seagrass service's answer isn't JSON")
        val features = root.getAsJsonArray("features") ?: throw IOException("the seagrass service's answer has no list")
        return features.mapNotNull { element ->
            val p = element.takeIf { it.isJsonObject }?.asJsonObject?.get("properties")?.takeIf { it.isJsonObject }?.asJsonObject
                ?: return@mapNotNull null
            Patch(
                location = p.text("Location"),
                species = p.text("BC_Species"),
                survey = p.text("Data_BC"),
                year = p.text("Date_BC"),
                source = p.text("Source_BC"),
                zone = p.text("AS_BDepth"),
                link = p.text("Info_BC")?.takeIf { it.startsWith("https://") }
            )
        }
    }

    /** The depth zone in plain words: the shore between the tides, or always under water. */
    fun zoneWords(zone: String?): String? = when (zone?.lowercase(Locale.US)) {
        "littoral" -> "Between the tides"
        "infralittoral", "sublittoral" -> "Below low tide"
        "circalittoral" -> "Deeper water"
        null, "" -> null
        else -> zone
    }

    private fun badge() = runCatching { Color.parseColor(COLOUR) }.getOrNull()

    /** The card for the beds under a tap (the first one's survey, every species named). */
    fun card(patches: List<Patch>): MapInfo {
        val first = patches.first()
        val species = patches.flatMap { p -> p.species?.split(',')?.map { it.trim() }.orEmpty() }.filter { it.isNotEmpty() }.distinct()
        return MapInfo(
            badge = "Seagrass", badgeColour = badge(),
            title = "Seagrass bed",
            subtitle = first.location,
            rows = listOfNotNull(
                species.takeIf { it.isNotEmpty() }?.let { InfoCard.Row("Species", it.joinToString(", ")) },
                zoneWords(first.zone)?.let { InfoCard.Row("Where", it) },
                first.survey?.let { InfoCard.Row("Mapped by", it) },
                first.year?.let { InfoCard.Row("Year", it) },
                first.source?.let { InfoCard.Row("Source", it) }
            ),
            paragraphs = listOf("Where a survey mapped seagrass. Beds grow and shrink from year to year, so it may be different now."),
            fine = FishingInfo.SEAGRASS_CREDIT,
            link = first.link?.let { MapInfo.Link("Survey", it) }
        )
    }

    /** Offline: what is under a tap is only online. */
    fun offlineCard(): MapInfo = MapInfo(
        badge = "Seagrass", badgeColour = badge(),
        title = "Seagrass: online only",
        paragraphs = listOf("What the seagrass layer has here comes from the IMAS map service. Tap again when the phone is online."),
        fine = FishingInfo.SEAGRASS_CREDIT
    )

    /** The service answered with an error, or not at all. */
    fun notAnsweringCard(): MapInfo = MapInfo(
        badge = "Seagrass", badgeColour = badge(),
        title = "Seagrass service not answering",
        paragraphs = listOf("The IMAS map service, the only one with this layer, didn't answer: it is sometimes down. Try again later."),
        fine = FishingInfo.SEAGRASS_CREDIT
    )
}
