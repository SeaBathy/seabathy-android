package au.opendepth.app.track

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.io.FileWriter
import java.io.RandomAccessFile

/**
 * Saved tracks on disk: each track's points in "<id>.csv" (appended to while
 * recording) and a small index of names and totals in "index.json".
 *
 * For sync between devices, saving and renaming stamp [TrackSummary.updated] (and
 * [TrackSummary.renamed]), and [delete] tells [onDeleted]; the `*Synced` calls apply another
 * device's changes as they came, without new stamps.
 */
class TrackStore(
    private val dir: File,
    private val gson: Gson = Gson(),
    /** A saved track was deleted here (its id and when): noted for sync. */
    private val onDeleted: ((id: String, at: Long) -> Unit)? = null,
    private val clock: () -> Long = System::currentTimeMillis
) {

    private var index: MutableList<TrackSummary>? = null
    /** Tracks appended to since this store was made: their files end with a whole line. */
    private val checked = mutableSetOf<String>()

    @Synchronized
    fun summaries(): List<TrackSummary> = loadIndex().sortedByDescending { it.startMillis }

    @Synchronized
    fun summary(id: String): TrackSummary? = loadIndex().firstOrNull { it.id == id }

    @Synchronized
    fun points(id: String): List<TrackPoint> =
        pointsFile(id).takeIf { it.exists() }?.let { TrackCodec.parse(it.readText()) } ?: emptyList()

    @Synchronized
    fun append(id: String, point: TrackPoint) {
        dir.mkdirs()
        val file = pointsFile(id)
        // Recording carries on after a restart: a last line cut off part way (the phone died
        // mid-write) is dropped first, as TrackCodec.parse skips it, so this point isn't run
        // into it and read back wrong (a position off, or a pause's break lost).
        if (checked.add(id)) dropCutLine(file)
        FileWriter(file, true).use { it.write(TrackCodec.line(point)) }
    }

    private fun dropCutLine(file: File) {
        runCatching {
            RandomAccessFile(file, "rw").use { raf ->
                val length = raf.length()
                if (length == 0L) return@use
                raf.seek(length - 1)
                if (raf.read() == '\n'.code) return@use
                // A line is well under this; a longer cut end leaves the file as it is.
                val from = (length - CUT_SEARCH_BYTES).coerceAtLeast(0L)
                val end = ByteArray((length - from).toInt())
                raf.seek(from)
                raf.readFully(end)
                val newline = end.indexOfLast { it == '\n'.code.toByte() }
                if (newline >= 0) raf.setLength(from + newline + 1)
                else if (from == 0L) raf.setLength(0L)
            }
        }
    }

    /**
     * Files a finished recording under [name]. A track with fewer than two
     * points (the boat never moved) is thrown away and null returned.
     */
    @Synchronized
    fun finish(id: String, name: String): TrackSummary? {
        val points = points(id)
        if (points.size < 2) {
            pointsFile(id).delete()
            return null
        }
        return put(TrackMath.summarise(id, name, points).copy(updated = clock()))
    }

    /** Saves [points] as a new track (from a GPX file). */
    @Synchronized
    fun add(id: String, name: String, points: List<TrackPoint>): TrackSummary? {
        if (points.size < 2) return null
        dir.mkdirs()
        pointsFile(id).writeText(buildString { points.forEach { append(TrackCodec.line(it)) } })
        return put(TrackMath.summarise(id, name, points).copy(updated = clock()))
    }

    @Synchronized
    fun rename(id: String, name: String) {
        val list = loadIndex()
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) return
        val now = clock()
        list[i] = list[i].copy(name = name, renamed = now, updated = now)
        saveIndex()
    }

    @Synchronized
    fun delete(id: String) {
        pointsFile(id).delete()
        if (loadIndex().removeAll { it.id == id }) {
            saveIndex()
            onDeleted?.invoke(id, clock())
        }
    }

    /** A saved track's points file, to copy as it is (sync); it may not exist. */
    @Synchronized
    fun file(id: String): File = pointsFile(id)

    /**
     * Another device's track, saved here as it came ([summary] and its [points]); false when it
     * is here already or can't be saved.
     */
    @Synchronized
    fun addSynced(summary: TrackSummary, points: List<TrackPoint>): Boolean {
        if (points.size < 2 || loadIndex().any { it.id == summary.id }) return false
        dir.mkdirs()
        val file = pointsFile(summary.id)
        return runCatching {
            file.writeText(buildString { points.forEach { append(TrackCodec.line(it)) } })
            put(summary)
        }.onFailure { file.delete() }.isSuccess
    }

    /** Another device's rename: taken when it is newer than this track's own last change. */
    @Synchronized
    fun renameSynced(summary: TrackSummary): Boolean {
        val list = loadIndex()
        val i = list.indexOfFirst { it.id == summary.id }
        if (i < 0) return false
        val mine = list[i]
        // Equal times went to the other device in the merge (the higher device id), so it is taken here too.
        if (mine.changedMillis > summary.changedMillis) return false
        if (mine.name == summary.name && mine.renamed == summary.renamed && mine.updated == summary.updated) return false
        list[i] = mine.copy(name = summary.name, renamed = summary.renamed, updated = summary.updated)
        saveIndex()
        return true
    }

    /** Another device deleted track [id] at [at]: deleted here unless it changed here since. */
    @Synchronized
    fun deleteSynced(id: String, at: Long): Boolean {
        val list = loadIndex()
        val track = list.firstOrNull { it.id == id } ?: return false
        if (track.changedMillis > at) return false
        pointsFile(id).delete()
        list.remove(track)
        saveIndex()
        return true
    }

    @Synchronized
    fun isNameTaken(name: String, exceptId: String? = null): Boolean =
        loadIndex().any { it.id != exceptId && it.name.equals(name, ignoreCase = true) }

    private fun put(summary: TrackSummary): TrackSummary {
        val list = loadIndex()
        val before = list.toList()
        list.removeAll { it.id == summary.id }
        list += summary
        try {
            saveIndex()
        } catch (e: Exception) {
            // Not saved: the list in memory stays the same as the one on disk.
            list.clear()
            list.addAll(before)
            throw e
        }
        return summary
    }

    private fun pointsFile(id: String) = File(dir, "$id.csv")

    private fun loadIndex(): MutableList<TrackSummary> {
        index?.let { return it }
        val file = File(dir, INDEX)
        val loaded = runCatching {
            gson.fromJson<List<TrackSummary>>(file.readText(), object : TypeToken<List<TrackSummary>>() {}.type)
        }.getOrNull().orEmpty()
            // Gson can leave "non-null" fields null in a damaged file.
            .filter { runCatching { it.id.isNotBlank() && it.name.isNotEmpty() }.getOrDefault(false) }
            .toMutableList()
        index = loaded
        return loaded
    }

    private fun saveIndex() {
        dir.mkdirs()
        // Written beside and renamed over, so a crash mid-write can't lose every track's name.
        val temp = File(dir, "$INDEX.tmp")
        temp.writeText(gson.toJson(index.orEmpty()))
        val target = File(dir, INDEX)
        if (!temp.renameTo(target)) {
            target.delete()
            temp.renameTo(target)
        }
    }

    private companion object {
        const val INDEX = "index.json"
        const val CUT_SEARCH_BYTES = 4_096L
    }
}
