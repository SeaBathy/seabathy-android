package au.opendepth.app.storage

import android.content.Context
import au.opendepth.app.BuildConfig
import com.seabathy.bathypicker.core.AusSeabed
import com.seabathy.bathypicker.core.Builder
import com.seabathy.bathypicker.core.Catalog
import com.seabathy.bathypicker.core.Credits
import com.seabathy.bathypicker.core.Http
import com.seabathy.bathypicker.core.Job
import com.seabathy.bathypicker.core.Planner
import com.seabathy.bathypicker.core.Surveys
import com.seabathy.bathypicker.core.TileSource
import com.seabathy.bathypicker.core.Warehouse
import com.seabathy.bathypicker.core.World
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * High-detail depths, built on the phone by the BathyPicker engine (com.seabathy.bathypicker.core).
 * In Australian waters: the IMAS multi-resolution composite for the whole EEZ, with AusSeabed and
 * state multibeam surveys laid on top where they exist, down to a metre or two. Overseas
 * ([World]): NOAA's coastal DEMs, CHS NONNA, EMODnet, LINZ coastal lidar or Digital Earth
 * Pacific's satellite depths, with GMRT under them. The engine reads only the parts of the source
 * files inside the area and writes one tiled GeoTIFF, which the app then opens like any survey.
 */
object HighDetailDepths {

    init {
        // Every request the engine sends names the app: the box picker's header reads and
        // lookups come before any build, so this is set on first use, not in build().
        Http.userAgent = "SeaBathy-Android/${BuildConfig.VERSION_NAME} (+https://github.com/SeaBathy/seabathy-android)"
    }

    /** The size choices in Settings, in MB; 0 is Auto (from this phone's memory). */
    val LIMIT_CHOICES = listOf(0, 100, 250, 500, 1000)
    private const val KEY_LIMIT = "high_detail_limit_mb"

    fun limitChoice(context: Context): Int =
        context.getSharedPreferences("od", Context.MODE_PRIVATE).getInt(KEY_LIMIT, 0)

    fun setLimitChoice(context: Context, mb: Int) =
        context.getSharedPreferences("od", Context.MODE_PRIVATE).edit().putInt(KEY_LIMIT, mb).apply()

    /**
     * Auto: what this phone can build safely right now. The engine keeps a tile cache and a few
     * rows of the grid in memory, which grows with the file, so the limit follows the memory
     * Android gives the app, less what the app is already using (open layers, the map).
     */
    fun autoLimitMb(): Int {
        val rt = Runtime.getRuntime()
        val freeMb = (rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())) / (1024 * 1024)
        return ((freeMb - AUTO_RESERVE_MB) * AUTO_MB_PER_FREE_MB).toInt().coerceIn(50, 1000) / 10 * 10
    }

    /** The limit in force: the Settings choice, or Auto. */
    fun limitMb(context: Context): Int = limitChoice(context).takeIf { it > 0 } ?: autoLimitMb()

    private const val AUTO_RESERVE_MB = 80
    // Measured: a build estimated at 360 MB peaked at about 375 MB of heap (emulator, 576 MB limit).
    private const val AUTO_MB_PER_FREE_MB = 0.8

    /** The credit of an Australian build. */
    const val CREDIT = "Depths: IMAS composite (Flukes 2026), AusSeabed and state surveys (CC BY 4.0)"

    /** [CREDIT], naming IMAS's marine park mosaics and WA's Department of Transport too when the build used them. */
    fun credit(plan: Planner.Plan): String =
        (if (Credits.usesParks(plan)) CREDIT.replace("IMAS composite (Flukes 2026)", "IMAS composite (Flukes 2026) and ${Credits.PARKS}") else CREDIT) +
            if (Credits.usesWa(plan)) " • ${Credits.WA}" else ""

    /** Where High detail works, for the "Which depths?" card. */
    const val WHERE = "Australia: all waters (IMAS, with marine park mosaics and multibeam surveys on top), down to a metre or two where surveyed. " +
        "USA: all coasts, Hawaii and the US islands at about 3 m; Alaska in parts; the Great Lakes coarser. " +
        "Canada: surveyed coasts and harbours. " +
        "New Zealand: coasts surveyed by lidar since 2024, to about 25 m deep. " +
        "Pacific islands: reef shallows to about 10 m, a satellite estimate. " +
        "Europe: all seas, about 115 m. Elsewhere use Standard."

    private val net: ExecutorService by lazy { Executors.newFixedThreadPool(8, named("depth-net")) }
    private val workers: ExecutorService by lazy {
        Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors().coerceIn(2, 4), named("depth-work"))
    }
    private val catalog by lazy { Catalog(net) }
    @Volatile private var surveys: Surveys? = null

    /** The most one high-detail build covers, in degrees (about 110 km): more runs a phone out of memory. */
    const val MAX_SPAN_KM = 110

    private fun bbox(area: SeabedDownload.Area) = doubleArrayOf(area.west, area.south, area.east, area.north)

    /**
     * Some of [area] is where High detail works: Australian waters or an overseas source's. Never
     * where the depths built couldn't be opened ([GeoTiffImporter.canUseGdal]): the app running
     * as 32-bit goes straight to Standard.
     */
    fun covers(area: SeabedDownload.Area): Boolean = GeoTiffImporter.canUseGdal && World.touches(bbox(area))

    /** [area]'s middle is in Australian waters: the IMAS composite with surveys on top. */
    fun australian(area: SeabedDownload.Area): Boolean = World.inAustralia(bbox(area))

    /** [area], or its middle [MAX_SPAN_KM] each way when it's bigger. */
    fun fit(area: SeabedDownload.Area): SeabedDownload.Area {
        val kmPerDegLng = 111.32 * kotlin.math.cos(Math.toRadians((area.south + area.north) / 2)).coerceAtLeast(0.05)
        val maxLat = MAX_SPAN_KM / 110.57 * 0.98
        val maxLng = MAX_SPAN_KM / kmPerDegLng * 0.98
        if (area.north - area.south <= maxLat && area.east - area.west <= maxLng) return area
        fun mid(lo: Double, hi: Double, cap: Double): Pair<Double, Double> {
            val h = minOf(hi - lo, cap) / 2
            val c = (lo + hi) / 2
            return c - h to c + h
        }
        val (s, n) = mid(area.south, area.north, maxLat)
        val (w, e) = mid(area.west, area.east, maxLng)
        return SeabedDownload.Area(s, w, n, e, trimmed = true)
    }

    /** The line under the box, and whether the box can be built. */
    data class Estimate(val text: String, val ok: Boolean)

    /**
     * A line for the box picker: about how big the file will be and how fine, or why it can't be
     * built. Reads only the source headers and lists (a second or two online), never the depths.
     */
    fun estimate(context: Context, area: SeabedDownload.Area): Estimate {
        if (!GeoTiffImporter.canUseGdal) return Estimate("High detail can't be shown on this phone: it runs SeaBathy as a 32-bit app", false)
        if (!australian(area)) {
            val a = World.assess(bbox(area), limitMb(context) * 1048576.0, context.filesDir.usableSpace, context.cacheDir, World.HTTP, null)
            return Estimate(a.line, a.ok)
        }
        val params = Planner.parse(doubleArrayOf(area.west, area.south, area.east, area.north), null, "wgs84", "auto", "auto")
        val plan = try {
            Planner.assess(params, catalog, surveys(context), limitMb(context) / 1024.0, context.filesDir.usableSpace, "SeaBathy", null)
        } catch (e: IOException) {
            if (!serverDown(e)) throw e
            // When IMAS's server fails or refuses, the box is built from AusSeabed instead (see buildAusSeabed).
            val b = bbox(area)
            val res = AusSeabed.resolution(b, limitMb(context) * 1048576.0)
            val sources = ausSources(context)
            val free = context.filesDir.usableSpace
            val need = AusSeabed.needBytes(b, res)
            if (free < need) return Estimate(noSpace(free, need), false)
            val mb = AusSeabed.estBytes(b, res) / 1e6
            // The file is what the size limit counts; say so when reading the surveys means downloading more than that.
            val downloadMb = AusSeabed.downloadBytes(sources, b, res) / 1e6
            val download = if (downloadMb > mb * 1.2) String.format(java.util.Locale.US, " (about %.0f MB to download)", downloadMb) else ""
            val n = AusSeabed.choose(sources, b).count { it.g == "surveys" }
            return Estimate(String.format(java.util.Locale.US, "Up to about %.0f MB at %.0f m detail%s · from AusSeabed (IMAS's server isn't working): GA's depth models%s",
                mb.coerceAtLeast(1.0), res, download, if (n > 0) " and $n survey${if (n > 1) "s" else ""}" else ""), true)
        }
        if (plan.json["ok"] != true) {
            return Estimate((plan.json["errors"] as? List<*>).orEmpty().joinToString(" ").ifBlank { "No high-detail depths here." }, true)
        }
        val mb = ((plan.json["est_bytes"] as? Number)?.toDouble() ?: 0.0) / 1e6
        val downloadMb = ((plan.json["download_bytes"] as? Number)?.toDouble() ?: 0.0) / 1e6
        val res = (plan.json["res_m"] as? Number)?.toDouble() ?: plan.resM
        val onTop = Surveys.onTop(plan.chosen)
        // The file is what the size limit counts; say so when reading the sources means downloading more than that.
        val download = if (downloadMb > mb * 1.2) String.format(java.util.Locale.US, " (about %.0f MB to download)", downloadMb) else ""
        return Estimate(String.format(java.util.Locale.US, "Up to about %.0f MB at %s m detail%s · %s", mb.coerceAtLeast(1.0),
            if (res < 10) String.format(java.util.Locale.US, "%.1f", res).removeSuffix(".0") else String.format(java.util.Locale.US, "%.0f", res),
            download, onTop.ifEmpty { "the IMAS composite (no multibeam surveys in this box)" }), true)
    }

    /** A finished build: the GeoTIFF, its sources file's text, and the credit shown under the chart. */
    /** [note]: what changed from the plan, to tell the user (a survey left out, a coarser detail), or "". */
    data class Built(val file: File, val sources: String, val credit: String, val note: String = "")

    /**
     * Builds the depths for [area] into [dir] and returns the file and its credits. Reuses a
     * file already built for the same area. [onProgress] gets a percentage and a stage line.
     * Cancelling the coroutine stops the build and deletes the part-written file.
     *
     * With [replacing] (a file built before for the area, now out of date) it is always built
     * again, to a name of its own beside the old one, which the caller removes. That needs IMAS:
     * the depths put together without it are no update.
     */
    suspend fun build(
        context: Context, wanted: SeabedDownload.Area, dir: File, replacing: File? = null, onProgress: (Int, String) -> Unit
    ): Built {
        val area = fit(wanted)
        dir.mkdirs()
        val target = if (replacing != null) updatedName(replacing) else newest(File(dir, fileName(area)))
        // Named as the depth file's sidecar, so it stays and goes with that layer.
        val credits = File(dir, target.name + AppOwnedArtifacts.SOURCES_SUFFIX)
        if (target.length() > 0) {
            val text = credits.takeIf { it.exists() }?.readText()
            val shown = text?.lineSequence()?.firstOrNull { it.startsWith(ON_THE_CHART) }?.removePrefix(ON_THE_CHART)?.trim()
            // Without its sources file the providers aren't known (the file may be from overseas or
            // from AusSeabed), so none are guessed.
            return Built(target, text ?: MISSING_SOURCES, shown ?: MISSING_SOURCES)
        }

        onProgress(0, "Finding the depth data for this area…")
        if (!australian(area)) return buildOverseas(context, area, dir, target, credits, onProgress)
        return try {
            buildAustralia(context, area, dir, target, credits, onProgress)
        } catch (e: Throwable) {
            // When IMAS's server fails or refuses (it closed on 25 November 2026 and was serving
            // again by 6 December 2026): the same sources its composite was made from, put together
            // here from AusSeabed. Anything else (Cancel, no internet) as it is.
            if (e is InterruptedIOException || e is kotlinx.coroutines.CancellationException || !serverDown(e) || replacing != null) throw e
            onProgress(0, "IMAS's server isn't sending depths, so they're being put together from AusSeabed…")
            buildAusSeabed(context, area, dir, target, credits, onProgress)
        }
    }

    @Volatile private var ausSources: AusSeabed.Sources? = null

    /**
     * AusSeabed's sources (the list shared with the web app), read once from the app's assets, with
     * the survey catalogue's sea-level shifts, sizes and overviews for the same files.
     */
    private fun ausSources(context: Context): AusSeabed.Sources =
        ausSources ?: AusSeabed.parse(context.assets.open(AUS_LIST).bufferedReader().use { it.readText() }).also { src ->
            runCatching {
                val list = surveys(context)
                AusSeabed.matchCatalogue(src, list)
                AusSeabed.addNewer(src, list)
            }
            ausSources = src
        }

    /** The name of [area]'s file: its middle to 0.001° and both spans, so a taller, wider or shifted box gets a file of its own. */
    internal fun fileName(area: SeabedDownload.Area): String {
        val lat = (area.south + area.north) / 2
        val lng = (area.west + area.east) / 2
        return String.format(
            java.util.Locale.US, "High detail %.3f%s %.3f%s (%.3f° x %.3f°).tif",
            kotlin.math.abs(lat), if (lat < 0) "S" else "N", kotlin.math.abs(lng), if (lng < 0) "W" else "E",
            area.north - area.south, area.east - area.west
        )
    }

    private val UPDATED = Regex(""" \d{4}-\d\d-\d\d(?: \d+)?$""")

    /** The name for depths built again: the file's own with today's date, and a number if that is taken. */
    internal fun updatedName(old: File, today: String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date())): File {
        val stem = old.name.removeSuffix(".tif").replace(UPDATED, "")
        return generateSequence(1) { it + 1 }
            .map { File(old.parentFile, "$stem $today${if (it > 1) " $it" else ""}.tif") }
            .first { !it.exists() }
    }

    /** [file], or the newest of the files built again for the same area. */
    internal fun newest(file: File): File {
        val stem = file.name.removeSuffix(".tif")
        return file.parentFile?.listFiles().orEmpty()
            .filter { it.length() > 0 && it.name.endsWith(".tif") && it.name.removeSuffix(".tif").replace(UPDATED, "") == stem }
            .maxByOrNull { it.lastModified() } ?: file
    }

    /** The credit for a reused file whose sources file is missing. */
    const val MISSING_SOURCES = "Depths: high-detail sources (their list is missing: remove this layer and build it again)"

    private fun noSpace(free: Long, need: Double) =
        "Not enough free space on this phone (${Planner.fmtBytes(free.toDouble())} free, roughly ${Planner.fmtBytes(need)} needed)."

    private const val AUS_LIST = "bathypicker/ausseabed.json"
    const val AUS_NOTE = "IMAS's server isn't sending depths, so these were put together from AusSeabed: Geoscience Australia's models with the AusSeabed surveys on top."

    /** Australia from AusSeabed: GA's national model underneath, its regional models, compilations and the surveys on top. */
    private suspend fun buildAusSeabed(
        context: Context, area: SeabedDownload.Area, dir: File, target: File, credits: File, onProgress: (Int, String) -> Unit
    ): Built {
        val job = Job()
        val work = File(context.cacheDir, "ausseabed-depths").apply { mkdirs() }
        val sources = ausSources(context)
        val listDay = listDay
        val b = bbox(area)
        val res = AusSeabed.resolution(b, limitMb(context) * 1048576.0)
        // Before anything is downloaded: the file, blending's working copies and the server's cuts must fit.
        val free = minOf(dir.usableSpace, context.cacheDir.usableSpace)
        val need = AusSeabed.needBytes(b, res)
        if (free < need) throw IOException(noSpace(free, need))
        currentCoroutineContext().ensureActive()
        var prepared: AusSeabed.Prepared? = null
        try {
            return buildInto(job, target, onProgress) { raf, src ->
                val prep = AusSeabed.prepare(sources, b, res, work, World.HTTP, net, job, src.bytesDownloaded)
                prepared = prep
                val builder = Builder(prep.plan, job, src, workers)
                builder.workDir = context.cacheDir
                builder.run(raf.channel, raf.channel)
                val line = AusSeabed.creditLine(prep, builder.layerPixels)
                val text = AusSeabed.creditsText(prep, builder.layerPixels, target.name, "SeaBathy ${BuildConfig.VERSION_NAME}")
                    .replaceFirst("\n\n", "\n$ON_THE_CHART$line\n\n") + listLine(listDay)
                // A file is never left without its credits: a failed write fails the build.
                credits.writeText(text)
                Built(target, text, line, AUS_NOTE)
            }
        } finally {
            prepared?.cleanup()
        }
    }

    private const val ON_THE_CHART = "On the chart: "
    /** The sources file's line with the day of the survey list the depths were made from ([DepthUpdates]). */
    internal const val LIST_LINE = "Survey list of "

    private fun listLine(day: String) = if (day.isEmpty()) "" else "$LIST_LINE$day\n"

    private val SERVER_FAILED = Regex("""HTTP (40[1349]|410|5\d\d) from |Can't reach |No answer from |timed out|Connection reset""", RegexOption.IGNORE_CASE)

    /**
     * True when [error] is IMAS's servers refusing, failing or no longer holding the files (a
     * 401/403/404/409/410, a 5xx, no answer: a timeout, reset or refused connection, which
     * Http names "No answer from <host>"), not this phone, the area or the plan. Then the box is
     * built from AusSeabed instead, or failing that the worldwide depths are fetched.
     */
    fun serverDown(error: Throwable): Boolean = generateSequence(error) { it.cause }.take(8).any { e ->
        val m = e.message.orEmpty()
        m.contains("imas.utas.edu.au", ignoreCase = true) && SERVER_FAILED.containsMatchIn(m)
    }

    private suspend fun buildAustralia(
        context: Context, area: SeabedDownload.Area, dir: File, target: File, credits: File, onProgress: (Int, String) -> Unit
    ): Built {
        val params = Planner.parse(doubleArrayOf(area.west, area.south, area.east, area.north), null, "wgs84", "auto", "auto")
        val job = Job()
        val list = surveys(context)
        val listDay = listDay
        val plan = Planner.assess(params, catalog, list, limitMb(context) / 1024.0, dir.usableSpace, "SeaBathy", job)
        if (plan.json["ok"] != true) {
            val errors = (plan.json["errors"] as? List<*>).orEmpty().joinToString(" ")
            throw IOException(errors.ifBlank { "No high-detail depths for this area." })
        }
        currentCoroutineContext().ensureActive()
        // The warehouse's surveys are cut into a folder of this build's own, which goes when the build
        // ends however it ends; folders left by a build that never ended (the app was closed) go now.
        val root = File(context.cacheDir, WAREHOUSE_DIR)
        val work = File(root, java.lang.Long.toHexString(System.nanoTime()))
        synchronized(warehouseDirs) {
            root.listFiles()?.filter { it !in warehouseDirs }?.forEach { it.deleteRecursively() }
            work.mkdirs()
            warehouseDirs += work
        }
        val fetched = java.util.Collections.synchronizedList(mutableListOf<File>())
        try {
            return buildInto(job, target, onProgress) { raf, src ->
                // The warehouse's surveys are cut for this box first, then read like any other survey.
                Warehouse.fetch(plan, work, World.HTTP, job, src.bytesDownloaded, fetched)
                val builder = Builder(plan, job, src, workers)
                builder.workDir = context.cacheDir
                builder.run(raf.channel, raf.channel)
                val credit = credit(plan)
                val text = Credits.text(plan, target.name, "SeaBathy ${BuildConfig.VERSION_NAME}")
                    .replace("Made with BathyPicker for Android SeaBathy", "Made with SeaBathy")
                    .replaceFirst("\n\n", "\n$ON_THE_CHART$credit\n\n") + listLine(listDay)
                credits.writeText(text)
                Built(target, text, credit, plan.notes.joinToString(" "))
            }
        } finally {
            synchronized(fetched) { fetched.forEach { it.delete() } }
            work.deleteRecursively()
            synchronized(warehouseDirs) { warehouseDirs -= work }
        }
    }

    private const val WAREHOUSE_DIR = "warehouse-depths"
    /** The warehouse folders of the builds running now. */
    private val warehouseDirs = mutableSetOf<File>()

    /** Outside Australia: the sources [World] finds for the box, with GMRT under them. */
    private suspend fun buildOverseas(
        context: Context, area: SeabedDownload.Area, dir: File, target: File, credits: File, onProgress: (Int, String) -> Unit
    ): Built {
        val job = Job()
        val work = File(context.cacheDir, "world-depths").apply { mkdirs() }
        val a = World.assess(bbox(area), limitMb(context) * 1048576.0, dir.usableSpace, work, World.HTTP, job)
        if (!a.ok) throw IOException(a.line)
        currentCoroutineContext().ensureActive()
        var prepared: World.Prepared? = null
        try {
            return buildInto(job, target, onProgress) { raf, src ->
                val prep = World.prepare(a, work, World.HTTP, net, job, src.bytesDownloaded)
                prepared = prep
                val builder = Builder(prep.plan, job, src, workers)
                builder.workDir = context.cacheDir
                builder.run(raf.channel, raf.channel)
                val used = World.used(prep, builder.layerPixels, builder.basePixels)
                val text = World.creditsText(prep, used, target.name, "SeaBathy ${BuildConfig.VERSION_NAME}")
                credits.writeText(text)
                Built(target, text, World.creditLine(used),
                    if (prep.fillerMissing) "GMRT (the worldwide depths) didn't answer, so there are gaps where the detailed surveys stop" else "")
            }
        } finally {
            prepared?.cleanup()
        }
    }

    /**
     * Runs [body] with progress shown and the coroutine's cancel passed to the [job], writing to
     * a part file that becomes [target] when it's done (and is deleted if it isn't).
     */
    private suspend fun buildInto(job: Job, target: File, onProgress: (Int, String) -> Unit, body: (RandomAccessFile, TileSource) -> Built): Built {
        val partial = File(target.parentFile, "${target.name}.part")
        if (!job.start()) throw IOException("A depth build is already running.")
        val ctx = currentCoroutineContext()
        val watcher = Thread({
            while (job.running()) {
                if (!ctx.isActive) job.requestCancel()
                onProgress(job.percent().toInt().coerceIn(0, 99), job.stage())
                try { Thread.sleep(700) } catch (_: InterruptedException) { return@Thread }
            }
        }, "depth-progress").apply { isDaemon = true; start() }
        try {
            val built = RandomAccessFile(partial, "rw").use { raf ->
                raf.setLength(0)
                val rt = Runtime.getRuntime()
                val free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())
                val budget = maxOf(32L shl 20, minOf(rt.maxMemory() / 3, free / 3))
                body(raf, TileSource(net, budget))
            }
            if (job.cancelled() || !ctx.isActive) throw InterruptedIOException("Cancelled")
            // Whose depths these are, inside the file too: it stays with a copy that is shared.
            runCatching { com.seabathy.bathypicker.core.TiffCredit.write(partial, built.credit) }
            job.done(HashMap())
            if (!partial.renameTo(target)) throw IOException("Couldn't save the depths file.")
            return built
        } catch (e: Throwable) {
            if (job.running()) job.fail(e.message ?: e.toString())
            partial.delete()
            val oom = e is OutOfMemoryError || (e.message ?: "").contains("out of memory", ignoreCase = true)
            throw if (oom) IOException("The phone ran out of memory. Zoom in to a smaller area and try again.") else e
        } finally {
            watcher.interrupt()
        }
    }

    /**
     * The survey list: the copy fetched last time, else the one in the app; refreshed online once
     * per run. The app's own extra layers ([extras]: IMAS marine park mosaics, AusSeabed warehouse
     * surveys, WA's Department of Transport's) are added to whichever copy that is.
     */
    private fun surveys(context: Context): Surveys? {
        surveys?.let { return it }
        val extra = extras(context)
        val merged = Surveys.merge(catalogue(context), extra)
        listDay = extra?.built.orEmpty()
        surveys = merged
        return merged
    }

    /** The day of the app's extra list in [surveys], or "". */
    @Volatile private var listDay = ""

    /** The extra list was fetched again: the lists are read afresh for the next box or build. */
    internal fun listsChanged() {
        surveys = null
        ausSources = null
    }

    private const val EXTRA_SURVEYS = "bathypicker/extra_surveys.json"

    /** The app's extra list as [DepthUpdates] fetched it last. */
    internal fun savedExtras(context: Context) = File(context.filesDir, "extra_surveys.json")

    /** The app's own extra layers: the copy fetched last, or the one built in when that is as new. */
    internal fun extras(context: Context): Surveys? {
        val bundled = runCatching {
            context.assets.open(EXTRA_SURVEYS).use { Surveys.parse(it.readBytes().decodeToString(), "bundled extras") }
        }.getOrNull()
        val fetched = savedExtras(context).takeIf { it.exists() }
            ?.let { runCatching { Surveys.parse(it.readText(), "online extras") }.getOrNull() }
        return listOfNotNull(bundled, fetched).maxByOrNull { it.built }
    }

    /** What the detail map draws: the survey list the planner uses, with the app's extras, and AusSeabed's list (as text). */
    class DetailSources(val surveys: Surveys?, val ausseabedJson: String?)

    /**
     * The lists the detail map is drawn from: the same merged survey list the planner uses (the
     * one refreshed online this run, else the copy fetched last time or the app's own) and
     * AusSeabed's list. Reads only the phone's files, never the internet. Off the main thread.
     */
    fun detailSources(context: Context): DetailSources {
        val list = surveys ?: Surveys.merge(localCatalogue(context), extras(context))
        val aus = runCatching { context.assets.open(AUS_LIST).bufferedReader().use { it.readText() } }.getOrNull()
        return DetailSources(list, aus)
    }

    /** The BathyPicker catalogue on the phone: the copy fetched last time, else the one in the app. */
    private fun localCatalogue(context: Context): Surveys? {
        val cached = runCatching { Surveys.parse(savedCatalogue(context).readText(), "cached") }.getOrNull()
        val bundled = runCatching {
            context.assets.open("bathypicker/surveys.json").use { Surveys.parse(it.readBytes().decodeToString(), "bundled") }
        }.getOrNull()
        return listOfNotNull(cached, bundled).maxByOrNull { it.built }
    }

    private fun savedCatalogue(context: Context) = File(context.filesDir, "bathypicker_surveys.json")

    /** The BathyPicker catalogue: the copy fetched last time, else the one in the app; refreshed online once per run. */
    private fun catalogue(context: Context): Surveys? {
        val saved = savedCatalogue(context)
        var best = localCatalogue(context)
        runCatching {
            au.opendepth.app.util.NetworkGate.check(Surveys.URL)
            val con = URL(Surveys.URL).openConnection() as HttpURLConnection
            con.connectTimeout = 15_000
            con.readTimeout = 30_000
            con.setRequestProperty("User-Agent", Http.userAgent)
            try {
                if (con.responseCode == 200) {
                    val bytes = con.inputStream.use { it.readBytes() }
                    if (bytes.size < 8_000_000) {
                        val text = bytes.decodeToString()
                        val fresh = Surveys.parse(text, "online")
                        if (fresh != null && (best == null || fresh.built >= best!!.built)) {
                            best = fresh
                            saved.writeText(text)
                        }
                    }
                }
            } finally {
                con.disconnect()
            }
        }
        return best
    }

    private fun named(prefix: String) = object : java.util.concurrent.ThreadFactory {
        private val n = AtomicInteger()
        override fun newThread(r: Runnable) = Thread(r, "$prefix-${n.incrementAndGet()}").apply { isDaemon = true }
    }
}
