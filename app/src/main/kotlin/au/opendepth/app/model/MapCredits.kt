package au.opendepth.app.model

/**
 * One credit for something on the chart: what it is the credit of ([name]:
 * a layer's own name, or what a built-in set of data is), and the wording
 * its owner asks for ([text]). [depths]: it is the credit of a depth file on the chart.
 * [inView]: what it credits is on the part of the chart on screen (true when that isn't known).
 */
data class MapCredit(val group: Group, val name: String, val text: String, val depths: Boolean = false, val inView: Boolean = true) {
    enum class Group { BASEMAP, LAYER, BUILT_IN }
}

/**
 * The credits for what is on the chart: the one line under it, and the full
 * list shown when that line is tapped. Both are made from the same
 * [MapCredit]s, so neither can name something the other leaves out.
 */
object MapCredits {

    /** Always first in the credit line on the chart: the agreement's short form, never out of sight. */
    const val NOT_FOR_NAVIGATION = "Not for navigation"

    const val SEPARATOR = " • "

    /** The built-in satellite map's credit, as its owner words it. */
    const val EOX_CLOUDLESS = "EOxCloudless https://cloudless.eox.at by EOX IT Services GmbH " +
        "(Contains modified Copernicus Sentinel data 2024)"

    /** The same map's credit as older versions saved it with layers and offline packs. */
    const val EOX_CLOUDLESS_BEFORE = "Sentinel-2 cloudless - https://s2maps.eu by EOX IT Services GmbH " +
        "(Contains modified Copernicus Sentinel data 2024)"

    /**
     * A saved credit as it is shown now: the built-in satellite map's old
     * wording becomes its new one. Anything else, such as a credit somebody
     * typed themselves, is shown exactly as saved.
     */
    fun current(saved: String): String = if (saved.trim() == EOX_CLOUDLESS_BEFORE) EOX_CLOUDLESS else saved

    /**
     * The credit line on the chart: "Not for navigation", then each different credit once. A
     * layer built from several sources keeps them as one text joined by "; ", so the parts are
     * compared one by one: two such layers both filled from GMRT name it only once.
     */
    fun line(credits: List<MapCredit>): String =
        (listOf(NOT_FOR_NAVIGATION) + credits.flatMap { it.text.split("; ") }.map { it.trim() }.filter { it.isNotEmpty() })
            .distinct()
            .joinToString(SEPARATOR)

    /**
     * The line on the chart: "Not for navigation", then the short names of whose data is on screen
     * and "ⓘ": one line on most phones. Tapping it shows every credit in full with links.
     *
     * What each owner asks for decides what is in it (terms read 2026-12-22):
     * - OpenStreetMap: "© OpenStreetMap" in sight without a tap, the licence one tap away.
     * - OpenMapTiles: "© OpenMapTiles" in the corner of the map. OpenFreeMap's own name is optional.
     * - EOX and the "contains modified Copernicus Sentinel data" notice of other satellite pictures:
     *   the whole sentence, wherever the picture is shown; so only while it is on screen.
     * - Open-Meteo: named by its data (the sea card also carries its credit), and Copernicus Marine.
     * - CC BY and the rest: "in any reasonable manner", which may be a link to the full credit.
     * - A basemap somebody added themselves: the credit they typed, as it is.
     */
    fun compactLine(credits: List<MapCredit>): String {
        val sentences = linkedSetOf<String>()
        val depths = linkedSetOf<String>()
        val names = linkedSetOf<String>()
        val base = linkedSetOf<String>()
        fun parts(c: MapCredit) = c.text.split("; ").map { it.trim() }.filter { it.isNotEmpty() }
        // The layers come bottom first; the depths on top are the ones being looked at.
        credits.asReversed().filter { it.depths && it.inView }.forEach { c -> parts(c).filter { !isSentence(it) }.forEach { depths += shortDepths(it) } }
        for (c in credits) for (part in parts(c)) when {
            c.group == MapCredit.Group.BASEMAP -> base += if ("OpenMapTiles" in part) "© OpenMapTiles © OpenStreetMap" else part
            !c.inView -> Unit
            c.group == MapCredit.Group.LAYER && isSentence(part) -> sentences += part
            c.depths -> Unit
            else -> names += NAMED.filter { (word, _) -> word in part }.map { it.second }
        }
        if (base.any { "OpenStreetMap" in it }) names -= OSM
        return buildList {
            add(NOT_FOR_NAVIGATION)
            addAll(base)
            addAll(sentences)
            (depths.take(DEPTHS_SHOWN) + names).takeIf { it.isNotEmpty() }?.let { add(it.joinToString(", ")) }
        }.joinToString(SEPARATOR) + " ⓘ"
    }

    private const val OSM = "© OpenStreetMap"

    /** Owners named on the chart whenever their data is on it. */
    private val NAMED = listOf("OpenStreetMap" to OSM, "Open-Meteo" to "Open-Meteo", "Copernicus" to "Copernicus")

    /** A satellite picture's credit that its owner wants whole on the map. */
    private fun isSentence(text: String) = "EOX" in text || "opernicus Sentinel" in text

    /** Whose depths these are, in a word or two; a file's own unknown credit is kept, cut if it is long. */
    private fun shortDepths(text: String): String {
        DEPTH_NAMES.firstOrNull { (word, _) -> word in text }?.let { (_, name) ->
            return if (WA in text) "$name, WA Transport" else name
        }
        val own = text.removePrefix("Depths:").removePrefix("Depths (estimate):").trim()
        return if (own.length <= OWN_CREDIT_CHARS) own else own.take(OWN_CREDIT_CHARS).trimEnd() + "…"
    }

    /** WA's Department of Transport, whose surveys lie on IMAS's or AusSeabed's depths. */
    private const val WA = "State of Western Australia (Department of Transport)"

    /** In this order: IMAS's credit names AusSeabed too. */
    private val DEPTH_NAMES = listOf(
        "GMRT" to "GMRT", "IMAS" to "IMAS", "NOAA" to "NOAA", "EMODnet" to "EMODnet", "Land Information New Zealand" to "LINZ",
        "Digital Earth Pacific" to "Digital Earth Pacific", "Canadian Hydrographic" to "CHS", "NONNA" to "CHS",
        "AusSeabed" to "AusSeabed", "Geoscience Australia" to "Geoscience Australia"
    )
    private const val OWN_CREDIT_CHARS = 40

    /** Depth sources named in the line; more than this are one tap away with the rest. */
    private const val DEPTHS_SHOWN = 3

    /** Where the licences and owners are, under the full list: the links OpenStreetMap, OpenMapTiles, Open-Meteo and CC BY ask for. */
    const val LINKS_NOTE = "Licences: https://www.openstreetmap.org/copyright (map data, ODbL) • https://openmaptiles.org • " +
        "https://open-meteo.com • https://cloudless.eox.at • https://creativecommons.org/licenses/by/4.0/"

    /** One heading of the full list, with the credits under it, each on its own line. */
    data class Section(val title: String, val lines: List<String>)

    /**
     * The full list, in the order of the credit line: the basemap, each layer
     * on the chart by its name, then the built-in data that is switched on.
     * A heading with nothing under it is left out.
     */
    fun sections(credits: List<MapCredit>): List<Section> {
        val shown = credits.filter { it.text.isNotBlank() }
        fun of(group: MapCredit.Group) = shown.filter { it.group == group }
        return listOf(
            // One basemap at a time: its credit needs no name in front.
            Section(BASEMAP_TITLE, of(MapCredit.Group.BASEMAP).map { it.text.trim() }.distinct()),
            Section(LAYERS_TITLE, of(MapCredit.Group.LAYER).map(::named)),
            Section(BUILT_IN_TITLE, of(MapCredit.Group.BUILT_IN).map(::named).distinct())
        ).filter { it.lines.isNotEmpty() }
    }

    private fun named(credit: MapCredit): String =
        if (credit.name.isBlank()) credit.text.trim() else "${credit.name.trim()}: ${credit.text.trim()}"

    const val PANEL_TITLE = "Map and depth credits"
    const val BASEMAP_TITLE = "BASEMAP"
    const val LAYERS_TITLE = "LAYERS ON THE CHART"
    const val BUILT_IN_TITLE = "BUILT-IN DATA"

    /** Closes the full list. */
    const val NOT_FOR_NAVIGATION_NOTE = "Not for navigation."
    const val ALL_SOURCES_NOTE = "Every source is listed under Settings → About → Licences and credits."

    /** Said once on each form where somebody adds a map or link of their own. */
    const val OWN_MAP_NOTE = "Only add a map whose terms allow it, and type the credit its owner asks for."
}
