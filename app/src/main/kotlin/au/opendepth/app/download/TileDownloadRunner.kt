package au.opendepth.app.download

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteFullException
import android.os.Build
import android.os.Environment
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.model.DataSource
import au.opendepth.app.model.GeoBounds
import au.opendepth.app.storage.MbtilesWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One offline map download: lists the tiles, fetches them a few at a time
 * with retries and writes a new MBTiles file. Run by
 * [OfflineTileDownloadService]; no UI of its own.
 */
class TileDownloadRunner(
    /** The folder the map is written to: [offlineDownloadsDir]. */
    private val downloadsDir: File,
    /** Whether the device has an internet connection right now (always true in tests). */
    private val isOnline: () -> Boolean = { true }
) {

    private val fetchClient = TileFetchClient()

    /** Aborts in-flight fetches so a cancelled [download] finishes promptly; see [TileFetchClient.cancelInFlight]. */
    fun cancelInFlight() = fetchClient.cancelInFlight()

    /** Set by [finishEarly]; cleared when a download starts. */
    @Volatile
    private var finishEarlyRequested = false

    /**
     * Asks a running [download] to stop at its next batch and keep the tiles saved so far as an
     * incomplete map, rather than cancelling it (which deletes them). For Android's time limit on
     * background downloads, which leaves only a few seconds to stop.
     */
    fun finishEarly() {
        finishEarlyRequested = true
        fetchClient.cancelInFlight()
    }

    /** Why a download stopped before the end but kept what it had saved. */
    enum class EarlyStop {
        /** [finishEarly] was called. */
        REQUESTED,
        /** The phone was down to its last [DOWNLOAD_MIN_FREE_BYTES]. */
        LOW_STORAGE
    }

    /**
     * [failedTiles] > 0 means the archive has holes: those tiles will be blank offline. [stoppedEarly]
     * says why, when the download stopped before the end (its remaining tiles count as failed).
     */
    class Result(
        val file: File,
        val totalBytes: Long,
        val totalTiles: Long,
        val failedTiles: Long,
        val stoppedEarly: EarlyStop? = null
    )

    /** What [downloadTiles] got done. */
    private class TilesOutcome(val failedTiles: Long, val stoppedEarly: EarlyStop?)

    suspend fun download(
        source: DataSource,
        bounds: GeoBounds,
        zoomRange: IntRange,
        onWaitingForNetwork: () -> Unit = {},
        onProgress: (done: Long, total: Long, bytesDone: Long) -> Unit
    ): Result {
        finishEarlyRequested = false
        fetchClient.resetLogBudget()
        fetchClient.resetCancellation()
        fetchClient.resetPoliteness()
        deleteStaleDownloadParts(downloadsDir).takeIf { it.isNotEmpty() }?.let { removed ->
            DiagnosticLog.log(TAG, "removed partial files left by an interrupted download: ${removed.joinToString { it.name }}")
        }
        val destination = destinationFile(source, bounds)
        val tiles = OfflineDownloadEstimator.tilesToFetch(bounds, zoomRange)
        // The picker already keeps to this; checked again here so no path saves more.
        val most = OfflineDetail.maxTiles(source.urlTemplate)
        if (tiles.size > most) {
            throw IOException("That area needs ${tiles.size} tiles; the most for this map is $most. Choose a smaller area.")
        }
        // Not even started on a nearly full phone: the size was checked when assessed, but space can go since.
        if (isLowOnStorage(usableSpaceFor(downloadsDir))) throw IOException(NOT_ENOUGH_STORAGE_FOR_DOWNLOAD)
        // Written under a .part name and renamed only once complete, so a
        // download cut short by process death never leaves a file that
        // looks like a finished, importable .mbtiles.
        val partial = partFileFor(destination)
        val outcome = try {
            downloadTiles(source, bounds, zoomRange, tiles, partial, onWaitingForNetwork, onProgress)
        } catch (error: SQLiteFullException) {
            // Storage ran out between the batch checks: say so, not just "could not be downloaded".
            deletePart(partial)
            throw IOException(NOT_ENOUGH_STORAGE_FOR_DOWNLOAD, error)
        } catch (error: Throwable) {
            deletePart(partial)
            throw error
        }
        if (!partial.renameTo(destination)) {
            deletePart(partial)
            throw IOException("Download finished but couldn't be saved as ${destination.absolutePath}")
        }
        // SQLite's journal (TRUNCATE mode can leave an empty one) keeps the .part name.
        File(partial.path + "-journal").delete()

        // The write calls not throwing is not, by itself, proof the file is
        // really at the path about to be reported as "done" — a fresh
        // exists()/length() check catches a write that silently landed
        // nowhere, not just a write-call exception.
        if (!destination.exists() || destination.length() <= 0L) {
            throw IOException(
                "Download finished but the file is missing at ${destination.absolutePath}: nothing was saved"
            )
        }
        DiagnosticLog.log(
            TAG,
            "verified on disk: path=${destination.absolutePath} bytes=${destination.length()}"
        )

        return Result(destination, destination.length(), tiles.size.toLong(), outcome.failedTiles, outcome.stoppedEarly)
    }

    /** Whether to stop now and keep what is saved: asked to ([finishEarly]), or the phone is nearly full. */
    private fun earlyStopReason(): EarlyStop? = when {
        finishEarlyRequested -> EarlyStop.REQUESTED
        isLowOnStorage(usableSpaceFor(downloadsDir)) -> EarlyStop.LOW_STORAGE
        else -> null
    }

    private suspend fun downloadTiles(
        source: DataSource,
        bounds: GeoBounds,
        zoomRange: IntRange,
        tiles: List<Triple<Int, Int, Int>>,
        destination: File,
        onWaitingForNetwork: () -> Unit,
        onTileProgress: (done: Long, total: Long, bytesDone: Long) -> Unit
    ): TilesOutcome {
        val total = tiles.size.toLong()

        DiagnosticLog.log(
            TAG,
            "downloadTiles start: source=${source.name} zoomRange=$zoomRange totalTiles=$total " +
                "concurrency=$CONCURRENT_FETCH_LIMIT"
        )
        val start = System.currentTimeMillis()
        var done = 0L
        var bytesDone = 0L
        var succeeded = 0L
        var failed = 0L
        // Tiles the server has none of (404 and the like): blank offline, but not failures.
        var empty = 0L
        val succeededByZoom = mutableMapOf<Int, Long>()
        val failedByZoom = mutableMapOf<Int, Long>()
        val jobContext = currentCoroutineContext()
        // Tiles that could not be fetched, retried once at the end; and
        // whether the connection stayed down so long that the rest was skipped.
        val failedCoords = mutableListOf<Triple<Int, Int, Int>>()
        var gaveUpWaiting = false
        // Set when the download stops before the end but keeps what it has.
        var stoppedEarly: EarlyStop? = null

        // By time only, at most once a second: per batch, not per tile, so the
        // notification is never updated in bursts that Android drops.
        val progressGate = ProgressThrottle(PROGRESS_INTERVAL_MS)
        fun reportProgress() {
            if (!progressGate.tryPass()) return
            onTileProgress(done, total, bytesDone)
            DiagnosticLog.log(
                TAG,
                "progress: done=$done/$total succeeded=$succeeded failed=$failed empty=$empty bytes=$bytesDone"
            )
        }

        destination.parentFile?.mkdirs()
        try {
            MbtilesWriter(destination).use { writer ->
                writer.writeMetadata(
                    name = source.name,
                    format = TILE_FORMAT,
                    bounds = bounds,
                    minZoom = zoomRange.first,
                    maxZoom = zoomRange.last,
                    attribution = source.attribution
                )

                // Committed in batches, so an interrupted download keeps what it has and the
                // progress counts only saved tiles.
                for (chunk in tiles.chunked(WRITE_BATCH_SIZE)) {
                    jobContext.ensureActive()
                    // The server refused (blocked, or kept saying slow down): stop, don't keep knocking.
                    fetchClient.refusal?.let { throw IOException("$it ${TileFetchClient.TRY_A_KEY}") }
                    // Android's time limit, or a nearly full phone: stop here and keep what is saved.
                    if (stoppedEarly == null) stoppedEarly = earlyStopReason()
                    // Signal drops at sea: wait for it to come back rather
                    // than burning every remaining tile as a failure.
                    if (stoppedEarly == null && !gaveUpWaiting && !waitForNetwork(onWaitingForNetwork)) gaveUpWaiting = true
                    if (gaveUpWaiting || stoppedEarly != null) {
                        failed += chunk.size
                        failedCoords += chunk
                        chunk.forEach { failedByZoom.merge(it.first, 1L, Long::plus) }
                        done += chunk.size
                        reportProgress()
                        continue
                    }

                    // Fetched a few at a time, but written only from this coroutine, so the
                    // SQLite writer is never used from two threads.
                    val fetched = boundedConcurrentMap(chunk, Dispatchers.IO, CONCURRENT_FETCH_LIMIT) { (z, x, y) ->
                        Triple(z, x, y) to fetchClient.fetchForDownload(source.urlTemplate, z, x, y)
                    }

                    writer.inTransaction {
                        for ((coord, outcome) in fetched) {
                            val (z, x, y) = coord
                            when (outcome) {
                                is FetchOutcome.Success -> {
                                    writer.writeTile(z, x, y, outcome.bytes)
                                    succeeded++
                                    bytesDone += outcome.bytes.size
                                    succeededByZoom.merge(z, 1L, Long::plus)
                                }
                                // Open sea or outside the server's coverage: blank offline as online, nothing to retry.
                                is FetchOutcome.NoTile -> empty++
                                else -> {
                                    failed++
                                    failedByZoom.merge(z, 1L, Long::plus)
                                    failedCoords += coord
                                }
                            }
                            done++
                        }
                    }
                    reportProgress()
                }
                // Asked to stop while waiting for signal: that is a stop, not just a lost connection.
                if (stoppedEarly == null && finishEarlyRequested) stoppedEarly = EarlyStop.REQUESTED

                // One more go at whatever failed (a dropped connection
                // mid-batch, a busy server), once the connection is back.
                if (failedCoords.isNotEmpty() && !gaveUpWaiting && stoppedEarly == null && waitForNetwork(onWaitingForNetwork)) {
                    DiagnosticLog.log(TAG, "retrying ${failedCoords.size} failed tiles")
                    for (chunk in failedCoords.toList().chunked(WRITE_BATCH_SIZE)) {
                        jobContext.ensureActive()
                        stoppedEarly = earlyStopReason()
                        if (stoppedEarly != null) break
                        if (!waitForNetwork(onWaitingForNetwork)) break
                        val fetched = boundedConcurrentMap(chunk, Dispatchers.IO, CONCURRENT_FETCH_LIMIT) { (z, x, y) ->
                            Triple(z, x, y) to fetchClient.fetchForDownload(source.urlTemplate, z, x, y)
                        }
                        writer.inTransaction {
                            for ((coord, outcome) in fetched) {
                                when (outcome) {
                                    is FetchOutcome.Success -> {
                                        writer.writeTile(coord.first, coord.second, coord.third, outcome.bytes)
                                        succeeded++
                                        bytesDone += outcome.bytes.size
                                        succeededByZoom.merge(coord.first, 1L, Long::plus)
                                    }
                                    is FetchOutcome.NoTile -> empty++
                                    else -> continue
                                }
                                failed--
                                failedByZoom.merge(coord.first, -1L, Long::plus)
                            }
                        }
                        reportProgress()
                    }
                }
                // Asked to stop during the retry pass (its fetches cut off, or its wait for signal
                // ended): the tiles still missing are down to that, so say it stopped.
                if (stoppedEarly == null && finishEarlyRequested) stoppedEarly = EarlyStop.REQUESTED
            }
        } catch (error: Throwable) {
            destination.delete()
            throw error
        }

        val byZoomSummary = zoomRange.joinToString(", ") { z ->
            val ok = succeededByZoom[z] ?: 0L
            val bad = failedByZoom[z] ?: 0L
            "z$z:$ok/${ok + bad}"
        }
        DiagnosticLog.log(
            TAG,
            "downloadTiles finished: source=${source.name} elapsedMs=${System.currentTimeMillis() - start} " +
                "succeeded=$succeeded failed=$failed empty=$empty bytes=$bytesDone byZoom=[$byZoomSummary]" +
                (stoppedEarly?.let { " stoppedEarly=$it" } ?: "")
        )

        fetchClient.refusal?.let {
            destination.delete()
            throw IOException("$it ${TileFetchClient.TRY_A_KEY}")
        }
        if (succeeded == 0L) {
            destination.delete()
            throw IOException(
                if (stoppedEarly == EarlyStop.LOW_STORAGE) {
                    // Space ran out before the first batch was saved.
                    NOT_ENOUGH_STORAGE_FOR_DOWNLOAD
                } else if (failed == 0L) {
                    "This map's server has none of the $total tiles in this area at these zooms, so nothing was " +
                        "saved. Check the area, the zooms and the tile link."
                } else {
                    "None of the $total tiles in this area could be downloaded"
                }
            )
        }
        return TilesOutcome(failed, stoppedEarly)
    }

    /**
     * Returns at once when online; otherwise reports waiting and polls until
     * the connection is back (true) or [NETWORK_WAIT_MS] passes (false).
     * Cancelling the download interrupts the wait.
     */
    private suspend fun waitForNetwork(onWaiting: () -> Unit): Boolean {
        if (isOnline()) return true
        onWaiting()
        DiagnosticLog.log(TAG, "no internet: waiting for the connection to come back")
        val deadline = System.currentTimeMillis() + NETWORK_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            // Asked to stop: finish with what is saved instead of waiting on.
            if (finishEarlyRequested) return false
            delay(NETWORK_POLL_MS)
            if (isOnline()) {
                DiagnosticLog.log(TAG, "internet back: resuming download")
                return true
            }
        }
        DiagnosticLog.log(TAG, "still no internet after ${NETWORK_WAIT_MS / 60_000} min: finishing with what was downloaded")
        return false
    }

    /**
     * `<source>_<lat>_<lng>_<yyyyMMdd>.mbtiles` in [downloadsDir]. A `_2`, `_3` and so on is added
     * when the name is taken, so a download only ever writes or deletes its own file.
     */
    private fun destinationFile(source: DataSource, bounds: GeoBounds): File {
        val dir = downloadsDir
        if (!dir.mkdirs() && !dir.isDirectory) {
            throw IOException(
                if (dir == sharedDownloadsDir() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    "Couldn't create the SeaBathy/OfflineDownloads folder. Allow SeaBathy \"All files access\" " +
                        "in Android Settings, then try again."
                } else if (dir == sharedDownloadsDir()) {
                    "Couldn't create the SeaBathy/OfflineDownloads folder. Allow SeaBathy the Storage permission " +
                        "in Android Settings, then try again."
                } else {
                    "Couldn't create the folder for offline maps (${dir.path}). Check the phone's free space, then try again."
                }
            )
        }

        val centreLat = (bounds.north + bounds.south) / 2.0
        val centreLng = (bounds.west + bounds.east) / 2.0
        val slug = source.name
            .replace(Regex("[^A-Za-z0-9]+"), "-")
            .trim('-')
            .ifBlank { "source" }
        val date = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val baseName = String.format(Locale.US, "%s_%.1f_%.1f_%s", slug, centreLat, centreLng, date)
        return freeMbtilesFile(dir, baseName)
    }

    private companion object {
        const val TAG = "OfflineTileDownload"
        /** At most one progress update a second: Android drops notification updates that come faster than about 5 a second. */
        const val PROGRESS_INTERVAL_MS = 1000L
        /** Tiles per SQLite transaction — batched rather than one transaction for the whole download. */
        const val WRITE_BATCH_SIZE = 200
        /** Never more than this many tile fetches in flight at once. */
        const val CONCURRENT_FETCH_LIMIT = 6
        /**
         * Written as the MBTiles metadata "format". This app's own reader only tells "pbf"/"mvt"
         * (vector) from anything else (raster), so the exact raster format matters to other apps
         * reading the file, not to this one.
         */
        const val TILE_FORMAT = "jpg"
        /** How long a download waits for a lost connection before finishing with what it has. */
        const val NETWORK_WAIT_MS = 15 * 60_000L
        const val NETWORK_POLL_MS = 2_000L
    }
}

/** `<baseName>.mbtiles` in [dir], or the first free `<baseName>_2.mbtiles`, `_3`... if taken. */
internal fun freeMbtilesFile(dir: File, baseName: String): File =
    generateSequence(1) { it + 1 }
        .map { n -> File(dir, if (n == 1) "$baseName.mbtiles" else "${baseName}_$n.mbtiles") }
        .first { !it.exists() && !File(it.path + "-journal").exists() && !partFileFor(it).exists() }

/** Where a download into [destination] is written until it completes. */
internal fun partFileFor(destination: File): File = File(destination.path + PART_SUFFIX)

/**
 * Deletes `.mbtiles.part` files (and their SQLite journals) in [dir] —
 * what a download killed mid-way (process death, reboot) leaves behind.
 * Only called when starting a download, and the service runs one at a
 * time, so none of these can belong to a download still in progress.
 */
internal fun deleteStaleDownloadParts(dir: File): List<File> =
    (dir.listFiles() ?: emptyArray())
        .filter { it.isFile && (it.name.endsWith(".mbtiles$PART_SUFFIX") || it.name.endsWith(".mbtiles$PART_SUFFIX-journal")) }
        .filter { it.delete() }

private fun deletePart(partial: File) {
    partial.delete()
    File(partial.path + "-journal").delete()
}

private const val PART_SUFFIX = ".part"

/** Where a build saves its offline maps: see [offlineFolderFor]. */
enum class OfflineFolder { SHARED, DOWNLOADS, APP }

/**
 * With "All files access" switched on (only the GitHub build can ask for it) offline maps go to
 * `SeaBathy/OfflineDownloads` in shared storage. Without it (Google Play doesn't allow that
 * permission for this, and on the GitHub build it may be off) they go to `Download/SeaBathy`, which
 * Android 11 and later let any app write its own files to, and before Android 11 to the app's own
 * folder under `Android/data`. A file manager can open all three.
 */
fun offlineFolderFor(hasAllFilesAccess: Boolean, sdk: Int): OfflineFolder = when {
    hasAllFilesAccess -> OfflineFolder.SHARED
    sdk >= Build.VERSION_CODES.R -> OfflineFolder.DOWNLOADS
    else -> OfflineFolder.APP
}

/** The folder offline maps are written to and offered for loading from. */
fun offlineDownloadsDir(context: Context): File = when (offlineFolder(context)) {
    OfflineFolder.SHARED -> sharedDownloadsDir()
    OfflineFolder.DOWNLOADS -> File(Environment.getExternalStorageDirectory(), Environment.DIRECTORY_DOWNLOADS + "/SeaBathy")
    OfflineFolder.APP -> File(context.getExternalFilesDir(null) ?: context.filesDir, "OfflineDownloads")
}

/** [offlineDownloadsDir] as the user would look for it in a file manager. */
fun offlineDownloadsLabel(context: Context): String = when (offlineFolder(context)) {
    OfflineFolder.SHARED -> "SeaBathy/OfflineDownloads"
    OfflineFolder.DOWNLOADS -> "Download/SeaBathy"
    OfflineFolder.APP -> "Android/data/${context.packageName}/files/OfflineDownloads"
}

private fun sharedDownloadsDir(): File = File(Environment.getExternalStorageDirectory(), "SeaBathy/OfflineDownloads")

private fun offlineFolder(context: Context): OfflineFolder =
    offlineFolderFor(asksForSharedStorage(context) && hasSharedStorageAccess(context), Build.VERSION.SDK_INT)

/**
 * Whether shared storage can be written now. The `SeaBathy/OfflineDownloads` folder can be left
 * over from an earlier install while the access is off, and then creating a file in it fails.
 */
private fun hasSharedStorageAccess(context: Context): Boolean = runCatching {
    sharedAccessFor(
        sdk = Build.VERSION.SDK_INT,
        isManager = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager(),
        isLegacy = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && Environment.isExternalStorageLegacy(),
        writeGranted = context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    )
}.getOrDefault(false)

/**
 * Whether shared storage outside the app's own folders can be written. From Android 11 that
 * takes "All files access". On Android 10 the storage permission only counts in legacy storage
 * mode, which this app (targeting a newer Android, without requestLegacyExternalStorage) never
 * gets: a grant left from an older version still can't create the shared folder. Before that,
 * the storage permission is enough.
 */
fun sharedAccessFor(sdk: Int, isManager: Boolean, isLegacy: Boolean, writeGranted: Boolean): Boolean = when {
    sdk >= Build.VERSION_CODES.R -> isManager
    sdk == Build.VERSION_CODES.Q -> isLegacy && writeGranted
    else -> writeGranted
}

/** Whether this build's manifest asks for shared storage at all (only then can the user allow it). */
@Suppress("DEPRECATION")
private fun asksForSharedStorage(context: Context): Boolean = runCatching {
    val asked = context.packageManager
        .getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
    Manifest.permission.MANAGE_EXTERNAL_STORAGE in asked || Manifest.permission.WRITE_EXTERNAL_STORAGE in asked
}.getOrDefault(false)

/**
 * True only for an `.mbtiles` file directly inside [offlineDownloadsDir].
 * MainActivity is exported, so the path in an "import this download" intent
 * may come from another app, not from this app's own notification.
 */
fun isOfflineDownload(path: String, downloadsDir: File): Boolean = runCatching {
    val file = File(path).canonicalFile
    file.extension.equals("mbtiles", ignoreCase = true) &&
        file.parentFile == downloadsDir.canonicalFile
}.getOrDefault(false)
