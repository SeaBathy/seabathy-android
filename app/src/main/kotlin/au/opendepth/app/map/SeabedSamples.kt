package au.opendepth.app.map

import android.graphics.Color
import au.opendepth.app.ui.InfoCard
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

/**
 * Seabed samples from Geoscience Australia's Marine Sediments (MARS) database (© Commonwealth of
 * Australia, CC BY 4.0): grab and core samples with their mud, sand and gravel shares, Folk class,
 * carbonate and depth, about 100,000 of them round Australia. Fetched from the AusSeabed data
 * warehouse's WFS one map tile ([ZOOM]) at a time, only for the chart on screen, and each tile is
 * kept on the phone so an area looked at once works offline after. A request carries only a
 * tile's box.
 *
 * The service gives one record per analysis (sieve, pipette, ...) and per slice of a core, so the
 * records at one spot are merged into one sample, the top of a core first. Only samples with a
 * Folk class or grain-size shares are kept: most records carry neither.
 */
object SeabedSampleTiles {

    const val ZOOM = 8

    const val WFS = "https://warehouse.ausseabed.gov.au/geoserver/ows"

    /** Where the samples are (Australian waters with a margin): nothing is asked for outside it. */
    const val WEST = 92.0
    const val SOUTH = -60.0
    const val EAST = 172.0
    const val NORTH = -8.0

    /** Records in one answer at most (a busy tile has a few hundred). */
    const val MAX_FEATURES = 5000

    /** Main part of a sample, by its largest share. */
    enum class Kind(val word: String, val colour: String) {
        MUD("mud", "#8B5E3C"),
        SAND("sand", "#FACC15"),
        GRAVEL("gravel", "#9CA3AF");

        companion object {
            fun of(word: String?): Kind? = entries.firstOrNull { it.word == word }
        }
    }

    /** Colour of a sample whose main part can't be told (an unknown class with no shares). */
    const val OTHER_COLOUR = "#E5E7EB"

    private const val N = 1 shl ZOOM

    data class Tile(val x: Int, val y: Int) {
        val name: String get() = "${ZOOM}_${x}_$y"
        val west: Double get() = x.toDouble() / N * 360 - 180
        val east: Double get() = (x + 1).toDouble() / N * 360 - 180
        val north: Double get() = latitudeOf(y)
        val south: Double get() = latitudeOf(y + 1)
    }

    /** One sample: shares in percent (0..100), depth in metres (positive down). */
    data class Sample(
        val id: String,
        val lat: Double,
        val lng: Double,
        val folk: String? = null,
        val mud: Double? = null,
        val sand: Double? = null,
        val gravel: Double? = null,
        val carbonate: Double? = null,
        val depthM: Double? = null,
        val date: String? = null,
        val survey: String? = null
    ) {
        val hasShares: Boolean get() = mud != null || sand != null || gravel != null
        /** Worth drawing: it says what the seabed is. */
        val useful: Boolean get() = folk != null || hasShares
        val kind: Kind? get() = kindOf(this)
    }

    private fun latitudeOf(y: Int): Double = Math.toDegrees(atan(sinh(PI * (1 - 2.0 * y / N))))

    private fun tileX(lng: Double): Int = floor((lng + 180) / 360 * N).toInt().coerceIn(0, N - 1)

    private fun tileY(lat: Double): Int {
        val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        return floor((1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * N).toInt().coerceIn(0, N - 1)
    }

    /** True when ([lat], [lng]) is where the samples are. */
    fun covers(lat: Double, lng: Double): Boolean = lat in SOUTH..NORTH && lng in WEST..EAST

    /** The tiles over an area, only where the samples are, nearest the middle of the area first. */
    fun tilesFor(south: Double, west: Double, north: Double, east: Double): List<Tile> {
        val s = maxOf(south, SOUTH)
        val n = minOf(north, NORTH)
        val w = maxOf(west, WEST)
        val e = minOf(east, EAST)
        if (s >= n || w >= e) return emptyList()
        val x0 = tileX(w)
        val x1 = tileX(e)
        val y0 = tileY(n)
        val y1 = tileY(s)
        val cx = (x0 + x1) / 2.0
        val cy = (y0 + y1) / 2.0
        return buildList { for (x in x0..x1) for (y in y0..y1) add(Tile(x, y)) }
            .sortedBy { (it.x - cx) * (it.x - cx) + (it.y - cy) * (it.y - cy) }
    }

    /** The WFS request for [tile]'s samples: only its box, longitude first (WFS 1.0.0). */
    fun queryUrl(tile: Tile): String {
        fun f(v: Double) = String.format(Locale.US, "%.6f", v)
        return WFS + "?service=WFS&version=1.0.0&request=GetFeature&typeName=ausseabed:Seabed_Sediments_Collection" +
            "&outputFormat=application/json" +
            "&propertyName=SAMPLE_ID,FOLK_CLASS,MUD_PERCENT,SAND_PERCENT,GRAVEL_PERCENT,CARBONATE_PERCENT," +
            "WATER_DEPTH_M,ACQUIRE_DATE,SURVEY_NAME,SAMPLE_LOCATION" +
            "&bbox=${f(tile.west)},${f(tile.south)},${f(tile.east)},${f(tile.north)}&maxFeatures=$MAX_FEATURES"
    }

    private fun JsonObject.text(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", true) }

    private fun JsonObject.number(key: String): Double? {
        val e = get(key)?.takeIf { it.isJsonPrimitive } ?: return null
        return (if (e.asJsonPrimitive.isNumber) e.asDouble else e.asString.trim().toDoubleOrNull())?.takeIf { it.isFinite() }
    }

    private fun JsonObject.percent(key: String): Double? = number(key)?.takeIf { it in 0.0..100.0 }

    /** The point's longitude and latitude, from a 2D or 3D Point (the service's third number is the depth). */
    private fun point(geometry: JsonElement?): Pair<Double, Double>? {
        val g = geometry?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        if (g.text("type") != "Point") return null
        val c = g.getAsJsonArray("coordinates")?.takeIf { it.size() >= 2 } ?: return null
        val lng = c[0].takeIf { it.isJsonPrimitive }?.asDouble ?: return null
        val lat = c[1].takeIf { it.isJsonPrimitive }?.asDouble ?: return null
        if (!lng.isFinite() || !lat.isFinite() || abs(lat) > 90 || abs(lng) > 180) return null
        return lng to lat
    }

    private val CORE_SLICE = Regex("""(\d+(?:\.\d+)?)\s*-\s*\d+(?:\.\d+)?\s*cm""", RegexOption.IGNORE_CASE)

    /** How far down a core a record's slice starts, in cm, from its id ("SS102006/16GC15 59-60cm"); 0 when not a slice. */
    fun sliceDepth(id: String): Double = CORE_SLICE.find(id)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0

    /**
     * Reads the service's answer: one [Sample] for each spot, its records merged (the top slice of
     * a core first), and only the samples that say what the seabed is. Throws on an answer that
     * isn't a feature collection (the service's error page, say).
     */
    fun parse(text: String): List<Sample> {
        val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
            ?: throw IOException("the seabed samples service's answer isn't JSON")
        val features = root.getAsJsonArray("features") ?: throw IOException("the seabed samples service's answer has no samples list")
        val records = features.mapNotNull { element ->
            val f = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val (lng, lat) = point(f.get("geometry")) ?: return@mapNotNull null
            val p = f.get("properties")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
            Sample(
                id = p.text("SAMPLE_ID") ?: f.text("id") ?: "",
                lat = lat, lng = lng,
                folk = p.text("FOLK_CLASS"),
                mud = p.percent("MUD_PERCENT"),
                sand = p.percent("SAND_PERCENT"),
                gravel = p.percent("GRAVEL_PERCENT"),
                carbonate = p.percent("CARBONATE_PERCENT"),
                depthM = p.number("WATER_DEPTH_M")?.let { abs(it) },
                date = p.text("ACQUIRE_DATE"),
                survey = p.text("SURVEY_NAME")
            )
        }
        return merge(records).filter { it.useful }
    }

    private fun spot(lat: Double, lng: Double): String = String.format(Locale.US, "%.6f,%.6f", lat, lng)

    /** The records at each spot as one sample: each value from the first record (top of a core first) that has it, the shares together. */
    fun merge(records: List<Sample>): List<Sample> =
        records.groupBy { spot(it.lat, it.lng) }.values.map { group ->
            val ordered = group.sortedBy { sliceDepth(it.id) }
            val shares = ordered.firstOrNull { it.hasShares }
            ordered.first().copy(
                folk = ordered.firstNotNullOfOrNull { it.folk },
                mud = shares?.mud, sand = shares?.sand, gravel = shares?.gravel,
                carbonate = ordered.firstNotNullOfOrNull { it.carbonate },
                depthM = ordered.firstNotNullOfOrNull { it.depthM },
                date = ordered.firstNotNullOfOrNull { it.date },
                survey = ordered.firstNotNullOfOrNull { it.survey }
            )
        }

    /** The main part: the largest share, else the Folk class's last word (sand in "gravelly sand"). */
    fun kindOf(s: Sample): Kind? {
        if (s.hasShares) {
            return listOf(Kind.SAND to s.sand, Kind.MUD to s.mud, Kind.GRAVEL to s.gravel)
                .maxByOrNull { it.second ?: -1.0 }?.first
        }
        val folk = s.folk?.trim() ?: return null
        // A code ("(g)mS"): its last capital names the main part. A word ("Silt", "SAND") is read as a word.
        if (FOLK_CODE.matches(folk)) {
            return when (folk.lastOrNull { it.isUpperCase() }) {
                'G' -> Kind.GRAVEL
                'S' -> Kind.SAND
                'M', 'Z', 'C' -> Kind.MUD
                else -> null
            }
        }
        return when (folk.lowercase(Locale.US).split(' ', '-').lastOrNull { it.isNotBlank() }) {
            "gravel" -> Kind.GRAVEL
            "sand" -> Kind.SAND
            "mud", "silt", "clay" -> Kind.MUD
            else -> null
        }
    }

    fun colourOf(s: Sample): String = s.kind?.colour ?: OTHER_COLOUR

    /** Folk (1954) classes, as written in the database. */
    private val FOLK = mapOf(
        "G" to "Gravel",
        "mG" to "Muddy gravel",
        "msG" to "Muddy sandy gravel",
        "sG" to "Sandy gravel",
        "gM" to "Gravelly mud",
        "gmS" to "Gravelly muddy sand",
        "gS" to "Gravelly sand",
        "(g)M" to "Slightly gravelly mud",
        "(g)sM" to "Slightly gravelly sandy mud",
        "(g)mS" to "Slightly gravelly muddy sand",
        "(g)S" to "Slightly gravelly sand",
        "M" to "Mud",
        "sM" to "Sandy mud",
        "mS" to "Muddy sand",
        "S" to "Sand",
        "Z" to "Silt",
        "C" to "Clay",
        "sZ" to "Sandy silt",
        "sC" to "Sandy clay",
        "zS" to "Silty sand",
        "cS" to "Clayey sand"
    )

    /** A Folk code: an optional "(g)", up to two small letters, then the main part's capital. */
    private val FOLK_CODE = Regex("""^(\(g\))?[gmszc]{0,2}[GSMZC]$""")

    /** A Folk class in words: "gS" is "Gravelly sand"; words ("SAND", "sandy mud") are given one capital; anything else as written. */
    fun folkWords(code: String?): String? {
        val c = code?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        FOLK[c]?.let { return it }
        val words = !FOLK_CODE.matches(c) && c.length > 3 && c.all { it.isLetter() || it == ' ' || it == '-' }
        return if (words) c.lowercase(Locale.US).replaceFirstChar { it.uppercase(Locale.US) } else c
    }

    /** A title for a sample with shares and no class: "Mostly sand". */
    fun title(s: Sample): String = folkWords(s.folk) ?: s.kind?.let { "Mostly ${it.word}" } ?: "Seabed sample"

    private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /** "1970-11-06Z" as "6 Nov 1970"; a year alone as it is; anything else without its Z. */
    fun dateText(raw: String?): String? {
        val d = raw?.trim()?.removeSuffix("Z")?.takeIf { it.isNotEmpty() } ?: return null
        Regex("""^(\d{4})-(\d{2})-(\d{2})""").find(d)?.let { m ->
            val (y, mo, day) = m.destructured
            val month = MONTHS.getOrNull(mo.toInt() - 1) ?: return d
            return "${day.toInt()} $month $y"
        }
        return d
    }

    private fun pct(v: Double): String = if (v == floor(v)) "${v.toLong()}%" else String.format(Locale.US, "%.1f%%", v)

    private fun metres(v: Double): String = if (v >= 10 || v == floor(v)) "${Math.round(v)} m" else String.format(Locale.US, "%.1f m", v)

    const val CARD_NOTE = "One sample at one spot: the seabed can change within metres. Not for navigation."

    /** A sample's card. */
    fun card(s: Sample): MapInfo = MapInfo(
        badge = "Seabed sample", badgeColour = runCatching { Color.parseColor(colourOf(s)) }.getOrNull(),
        title = title(s),
        subtitle = s.survey,
        rows = listOfNotNull(
            s.gravel?.let { InfoCard.Row("Gravel", pct(it)) },
            s.sand?.let { InfoCard.Row("Sand", pct(it)) },
            s.mud?.let { InfoCard.Row("Mud", pct(it)) },
            s.carbonate?.let { InfoCard.Row("Carbonate", pct(it)) },
            s.depthM?.let { InfoCard.Row("Depth", metres(it)) },
            dateText(s.date)?.let { InfoCard.Row("Sampled", it) },
            s.id.takeIf { it.isNotEmpty() }?.let { InfoCard.Row("Sample", it) }
        ),
        paragraphs = listOf(CARD_NOTE),
        fine = FishingInfo.SEABED_SAMPLES_CREDIT
    )

    // GeoJSON for the map and the kept tiles ----------------------------------------------------------

    private fun JsonObject.put(key: String, v: String?) { if (v != null) addProperty(key, v) }
    private fun JsonObject.put(key: String, v: Double?) { if (v != null) addProperty(key, v) }

    /** One feature, with short property names; "col" is its colour for the map. */
    private fun feature(s: Sample): JsonObject = JsonObject().apply {
        addProperty("type", "Feature")
        add("geometry", JsonObject().apply {
            addProperty("type", "Point")
            add("coordinates", com.google.gson.JsonArray().apply { add(s.lng); add(s.lat) })
        })
        add("properties", JsonObject().apply {
            put("id", s.id)
            put("f", s.folk)
            put("m", s.mud)
            put("s", s.sand)
            put("g", s.gravel)
            put("c", s.carbonate)
            put("d", s.depthM)
            put("t", s.date)
            put("v", s.survey)
            put("col", colourOf(s))
        })
    }

    /** A sample back from a feature's short properties (a kept tile, or the map's tapped feature). */
    fun fromProperties(lat: Double, lng: Double, p: JsonObject): Sample = Sample(
        id = p.text("id") ?: "",
        lat = lat, lng = lng,
        folk = p.text("f"),
        mud = p.percent("m"), sand = p.percent("s"), gravel = p.percent("g"), carbonate = p.percent("c"),
        depthM = p.number("d"),
        date = p.text("t"),
        survey = p.text("v")
    )

    /** One collection of the tiles' samples, each spot once (a sample on a tile edge comes with both tiles). */
    fun featureCollection(tiles: Collection<List<Sample>>): String {
        val seen = HashSet<String>()
        val out = StringBuilder("""{"type":"FeatureCollection","features":[""")
        var first = true
        for (tile in tiles) for (s in tile) {
            if (!seen.add(s.id + "@" + spot(s.lat, s.lng))) continue
            if (!first) out.append(',')
            out.append(feature(s).toString())
            first = false
        }
        return out.append("]}").toString()
    }

    /** Reads a kept tile (as [featureCollection] writes it). */
    fun parseKept(text: String): List<Sample> {
        val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: throw IOException("a kept seabed samples tile isn't JSON")
        val features = root.getAsJsonArray("features") ?: throw IOException("a kept seabed samples tile has no samples list")
        return features.mapNotNull { element ->
            val f = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val (lng, lat) = point(f.get("geometry")) ?: return@mapNotNull null
            fromProperties(lat, lng, f.get("properties")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject())
        }
    }
}

/**
 * The seabed sample tiles kept on the phone ([dir], one small gzip file a tile; a tile with no
 * samples is kept too, so it isn't asked for again) and the last few read, in memory. Held under
 * [maxBytes] by deleting the tiles looked at longest ago; cleared from Settings → Storage.
 * [fetch] gets a URL's text or throws; tests pass a fake one.
 */
class SeabedSampleStore(
    private val dir: File,
    private val maxBytes: Long = MAX_BYTES,
    private val fetch: (String) -> String
) {

    private val memory = object : LinkedHashMap<String, List<SeabedSampleTiles.Sample>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<SeabedSampleTiles.Sample>>?) = size > MEMORY_TILES
    }

    private fun file(tile: SeabedSampleTiles.Tile) = File(dir, tile.name + SUFFIX)

    /** The tile's samples if they are kept (in memory or on the phone), or null. */
    fun cached(tile: SeabedSampleTiles.Tile): List<SeabedSampleTiles.Sample>? {
        synchronized(memory) { memory[tile.name] }?.let { return it }
        val f = file(tile)
        if (!f.exists()) return null
        val samples = runCatching { SeabedSampleTiles.parseKept(f.inputStream().use { raw -> GZIPInputStream(raw).use { it.readBytes().decodeToString() } }) }
            .getOrElse {
                f.delete() // unreadable (cut short, say): fetched again next time
                return null
            }
        synchronized(memory) { memory[tile.name] = samples }
        f.setLastModified(System.currentTimeMillis())
        return samples
    }

    /** The tile's samples from the service, kept on the phone. Throws if they can't be got. */
    fun download(tile: SeabedSampleTiles.Tile): List<SeabedSampleTiles.Sample> {
        val samples = SeabedSampleTiles.parse(fetch(SeabedSampleTiles.queryUrl(tile)))
        save(tile, samples)
        synchronized(memory) { memory[tile.name] = samples }
        prune()
        return samples
    }

    fun keptBytes(): Long = tileFiles().sumOf { it.length() }

    /** Deletes the tiles looked at longest ago until what is kept is under [maxBytes]. */
    fun prune() {
        var total = 0L
        for (f in tileFiles().sortedByDescending { it.lastModified() }) {
            total += f.length()
            if (total > maxBytes) {
                synchronized(memory) { memory.remove(f.name.removeSuffix(SUFFIX)) }
                f.delete()
            }
        }
    }

    /** Deletes every kept tile, on the phone and in memory, and returns the bytes freed. */
    fun clear(): Long {
        synchronized(memory) { memory.clear() }
        var freed = 0L
        dir.listFiles()?.forEach { f ->
            val size = f.length()
            if (f.isFile && f.delete()) freed += size
        }
        return freed
    }

    private fun tileFiles(): List<File> = dir.listFiles { f -> f.isFile && f.name.endsWith(SUFFIX) }?.toList().orEmpty()

    private fun save(tile: SeabedSampleTiles.Tile, samples: List<SeabedSampleTiles.Sample>) {
        dir.mkdirs()
        val part = File(dir, tile.name + ".part")
        GZIPOutputStream(part.outputStream()).use { it.write(SeabedSampleTiles.featureCollection(listOf(samples)).encodeToByteArray()) }
        val target = file(tile)
        if (!part.renameTo(target)) {
            target.delete()
            if (!part.renameTo(target)) {
                part.delete()
                throw IOException("couldn't keep the seabed samples tile ${tile.name}")
            }
        }
    }

    companion object {
        /** The folder in the app's files that holds the tiles. */
        const val DIR = "seabed-samples"
        const val MAX_BYTES = 30L * 1024 * 1024
        private const val SUFFIX = ".json.gz"
        private const val MEMORY_TILES = 32
    }
}

/**
 * One look at the chart's seabed samples, as [NswReefLoader] does for the NSW reefs: the kept
 * tiles at once, then the rest fetched, the map given the whole set each time it changes. Runs on
 * a worker thread; [shown] is set on the main thread.
 */
class SeabedSampleLoader(private val store: SeabedSampleStore, private val now: () -> Long = System::currentTimeMillis) {

    @Volatile var shown: Set<String> = emptySet()

    private val failedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    @Volatile private var offlineUntil = 0L

    fun load(
        tiles: List<SeabedSampleTiles.Tile>,
        current: () -> Boolean,
        show: (Map<String, List<SeabedSampleTiles.Sample>>) -> Unit,
        onError: (SeabedSampleTiles.Tile, Exception) -> Unit = { _, _ -> }
    ) {
        if (!current()) return
        val have = LinkedHashMap<String, List<SeabedSampleTiles.Sample>>()
        val missing = mutableListOf<SeabedSampleTiles.Tile>()
        tiles.forEach { t -> store.cached(t)?.let { have[t.name] = it } ?: missing.add(t) }
        if (have.isNotEmpty() && have.keys != shown) show(LinkedHashMap(have))
        var fresh = 0
        for (t in missing) {
            if (!current() || now() < offlineUntil) break
            val failed = failedAt[t.name]
            if (failed != null && now() - failed < NswReefLoader.RETRY_MS) continue
            try {
                have[t.name] = store.download(t)
                failedAt.remove(t.name)
                if (++fresh == NswReefLoader.SHOW_EVERY) {
                    show(LinkedHashMap(have))
                    fresh = 0
                }
            } catch (e: Exception) {
                onError(t, e)
                if (NswReefLoader.isOffline(e)) {
                    offlineUntil = now() + NswReefLoader.OFFLINE_PAUSE_MS
                    break
                }
                failedAt[t.name] = now()
            }
        }
        if (fresh > 0 && current()) show(LinkedHashMap(have))
    }

    fun online() {
        offlineUntil = 0L
    }

    fun forget() {
        shown = emptySet()
        failedAt.clear()
    }
}
