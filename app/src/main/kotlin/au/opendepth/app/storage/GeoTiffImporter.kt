package au.opendepth.app.storage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.gdal.GdalSupport
import au.opendepth.app.gdal.GdalTileCache
import au.opendepth.app.gdal.GdalTileSource
import au.opendepth.app.geotiff.GeoTiffImportRouter
import au.opendepth.app.geotiff.GeoTiffReader
import au.opendepth.app.geotiff.TiffIfdReader
import au.opendepth.app.geotiff.readFullyAt
import mil.nga.tiff.FieldTagType
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.util.UUID

/**
 * Opens a picked GeoTIFF from its real file path ([RealPathResolver]; the
 * app asks for all-files access for this, since GDAL can't open a
 * `content://` document).
 *
 * [GeoTiffImportRouter] decides: big files and BigTIFF open as a
 * [GdalTileSource] ([ImportedGeoTiff.OnDemand], quick, as only the size,
 * position and depth range are read); the rest are decoded by
 * [GeoTiffReader] ([ImportedGeoTiff.InMemory]), falling back to GDAL if that
 * fails. When Android gives no readable path for the picked file (the app
 * has no storage permission, as Google Play requires): a BigTIFF or a file
 * over the GDAL threshold is read in place by GDAL through [DescriptorPaths],
 * never copied; a smaller one is copied once into the app's own
 * [SURVEY_COPY_DIR] and opened from there, like a downloaded seabed file.
 *
 * [uri] must come from `ACTION_OPEN_DOCUMENT` with a persisted permission,
 * so the layer can be reopened after a restart.
 */
class GeoTiffImporter(private val context: Context, private val tileCacheDir: File) {

    private val contentResolver get() = context.contentResolver

    /** What one import produced — either fits in memory, or is served on demand from GDAL. */
    sealed class ImportedGeoTiff {
        abstract val displayName: String
        /** What the layer records as its source: the picked `content://` URI, or the path of the app's own copy. */
        abstract val sourceUri: String

        data class InMemory(
            override val displayName: String,
            override val sourceUri: String,
            val result: GeoTiffReader.Result
        ) : ImportedGeoTiff()

        /** GDAL-routed: [tileSource] serves tiles live as the map requests them, not a precomputed file. */
        class OnDemand(
            override val displayName: String,
            override val sourceUri: String,
            val tileSource: GdalTileSource,
            val cacheFile: File
        ) : ImportedGeoTiff()
    }

    /** The credit written in the opened file (TIFF's Copyright field), or "". Reads the file: off the main thread. */
    fun creditIn(imported: ImportedGeoTiff): String = runCatching {
        val source = imported.sourceUri
        if (source.startsWith("content:")) {
            contentResolver.openFileDescriptor(Uri.parse(source), "r")?.use { pfd ->
                java.io.FileInputStream(pfd.fileDescriptor).use { com.seabathy.bathypicker.core.TiffCredit.read(it.channel) }
            }.orEmpty()
        } else {
            com.seabathy.bathypicker.core.TiffCredit.read(File(source.removePrefix("file://")))
        }
    }.getOrDefault("")

    fun import(uri: Uri): ImportedGeoTiff {
        val displayName = displayNameFor(contentResolver, uri)
        if (RealPathResolver.readablePath(context, uri) == null) {
            // Big surveys and BigTIFFs: GDAL reads the picked document in place
            // (see DescriptorPaths). Smaller ones are quick to copy into the app,
            // which also lets the in-memory Kotlin reader decode them.
            inPlaceGdalPath(uri)?.let { opened ->
                DiagnosticLog.log(TAG, "reading $displayName in place through GDAL, no copy")
                return try {
                    importViaGdal(opened.path, sourceLabel = uri.toString(), displayName = displayName)
                } catch (error: Throwable) {
                    // Opened just for this import, which failed: closed again rather than held open for good.
                    if (opened.fresh) DescriptorPaths.release(uri.toString())
                    throw error
                }
            }
            return importFile(copyIntoApp(uri, displayName))
        }
        val (path, tempFile) = resolvePath(context, uri, displayName)

        try {
            // A temp copy works for this session only: GDAL reopens its layer by
            // real path on restore, and this file has none. Only the in-memory
            // Kotlin path (which re-copies on restore) is allowed for it.
            return importFromLocalFile(path, displayName, sourceLabel = uri.toString(), gdalAllowed = tempFile == null)
        } finally {
            tempFile?.delete()
        }
    }

    /**
     * A GDAL path that reads [uri] in place, for a BigTIFF or a file over
     * [GeoTiffImportRouter.GDAL_SIZE_THRESHOLD_BYTES] (both go to GDAL anyway);
     * null for smaller classic TIFFs, or when GDAL's in-place reader isn't
     * available. Throws straight away when GDAL can't run on this phone at all
     * ([canUseGdal]), rather than copying a big file that could never open.
     */
    private fun inPlaceGdalPath(uri: Uri): DescriptorPaths.Opened? {
        val size = querySize(context, uri) ?: return null
        val bigTiff = runCatching {
            contentResolver.openInputStream(uri)?.use { input ->
                val header = ByteArray(GeoTiffImportRouter.HEADER_BYTES_NEEDED)
                input.read(header) == header.size &&
                    GeoTiffImportRouter.detectFormat(header) == GeoTiffImportRouter.TiffFormat.BIG_TIFF
            } ?: false
        }.getOrDefault(false)
        if (!bigTiff && size <= GeoTiffImportRouter.GDAL_SIZE_THRESHOLD_BYTES) return null
        if (!canUseGdal) throw IOException(NO_GDAL_MESSAGE)
        return runCatching {
            GdalSupport.ensureInitialized(context)
            DescriptorPaths.openFor(context, uri)
        }.getOrNull()
    }

    /**
     * Copies a picked survey into [SURVEY_COPY_DIR], always afresh: an earlier
     * copy with the same name and size may hold different depths (a survey
     * exported again after a correction), so it is never reused. Refuses up
     * front when the phone hasn't the room, rather than filling it. A note
     * beside the copy names the document and how it was when copied, so the
     * same document picked again unchanged is found ([earlierCopiesOf]).
     */
    private fun copyIntoApp(uri: Uri, displayName: String): File {
        val dir = File(context.filesDir, SURVEY_COPY_DIR).apply { mkdirs() }
        val size = querySize(context, uri)
        if (size != null && dir.usableSpace < size + FREE_SPACE_MARGIN_BYTES) {
            val needGb = String.format(java.util.Locale.US, "%.1f", (size + FREE_SPACE_MARGIN_BYTES) / 1e9)
            throw IOException("Not enough free space on the phone to open this file: it needs about $needGb GB.")
        }
        DiagnosticLog.log(TAG, "no readable path: copying $displayName into the app (sizeBytes=$size)")
        // Read before the copy: a document changed while it was being copied looks changed next time.
        val (pickedSize, pickedModified) = documentStamp(uri)
        val copy = PrivateFileImporter(contentResolver, dir, EXTENSION, "survey", context).import(uri).file
        runCatching {
            File(dir, copy.name + AppOwnedArtifacts.PICKED_SUFFIX)
                .writeText(PickedCopy.note(uri.toString(), pickedSize, pickedModified))
        }.onFailure { DiagnosticLog.logError(TAG, "couldn't note where ${copy.name} came from", it) }
        return copy
    }

    /** A survey copied into the app earlier from a picked document, and whether the document is the same now. */
    class EarlierCopy(val file: File, val unchanged: Boolean)

    /**
     * The copies made earlier ([copyIntoApp]) of the document [uri], found by the note beside
     * each. One is [EarlierCopy.unchanged] when the document's size and time are as they were
     * when it was copied; a document whose provider gives no time counts as changed, so a survey
     * exported again is never missed. Reads files and asks the provider: off the main thread.
     */
    fun earlierCopiesOf(uri: Uri): List<EarlierCopy> = runCatching {
        val dir = File(context.filesDir, SURVEY_COPY_DIR)
        val key = uri.toString()
        val copies = dir.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(AppOwnedArtifacts.PICKED_SUFFIX) }
            .mapNotNull { note ->
                val picked = PickedCopy.parse(note.readText())
                val copy = File(dir, note.name.removeSuffix(AppOwnedArtifacts.PICKED_SUFFIX))
                if (picked != null && picked.uri == key && copy.isFile) copy to picked else null
            }
        if (copies.isEmpty()) {
            emptyList<EarlierCopy>()
        } else {
            val (size, modified) = documentStamp(uri)
            copies.map { (copy, picked) -> EarlierCopy(copy, picked.sameAs(size, modified)) }
        }
    }.getOrDefault(emptyList())

    /** The picked document's size and last-modified time as its provider gives them; either is null when unknown. */
    private fun documentStamp(uri: Uri): Pair<Long?, Long?> = runCatching {
        contentResolver.query(
            uri,
            arrayOf(OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED),
            null,
            null,
            null
        )?.use { cursor ->
            if (!cursor.moveToFirst()) {
                null
            } else {
                fun valueOf(column: String): Long? =
                    cursor.getColumnIndex(column).takeIf { it >= 0 && !cursor.isNull(it) }?.let { cursor.getLong(it) }
                valueOf(OpenableColumns.SIZE) to valueOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            }
        }
    }.getOrNull() ?: (null to null)

    /**
     * Opens [file] through GDAL whatever its size: for files built tiled with overviews (the
     * high-detail depths), so only the part on screen is ever read into memory.
     */
    fun importFileOnDemand(file: File): ImportedGeoTiff =
        importViaGdal(file.absolutePath, file.absolutePath, file.nameWithoutExtension)

    /** Opens a file the app itself saved: the layer records its plain path. */
    fun importFile(file: File): ImportedGeoTiff =
        importFromLocalFile(file.absolutePath, file.nameWithoutExtension, sourceLabel = file.absolutePath, gdalAllowed = true)

    /**
     * Decodes the readable local file at [path], routing it to GDAL or the
     * Kotlin reader as described in the class doc. [sourceLabel] is what the
     * resulting layer records as its source — [import] passes the original
     * `content://` URI so the layer can be reopened on restore.
     */
    private fun importFromLocalFile(
        path: String,
        displayName: String,
        sourceLabel: String,
        gdalAllowed: Boolean
    ): ImportedGeoTiff {
        RandomAccessFile(path, "r").use { raf ->
            val channel = raf.channel
            val header = ByteArray(GeoTiffImportRouter.HEADER_BYTES_NEEDED)
            channel.readFullyAt(0, header)
            val format = GeoTiffImportRouter.detectFormat(header)

            val useGdal = when (format) {
                GeoTiffImportRouter.TiffFormat.BIG_TIFF -> true
                GeoTiffImportRouter.TiffFormat.CLASSIC -> {
                    val (imageBytes, blockBytes) = estimateClassicSizes(channel)
                    GeoTiffImportRouter.shouldUseGdal(format, imageBytes, blockBytes)
                }
                GeoTiffImportRouter.TiffFormat.UNKNOWN -> false
            }
            DiagnosticLog.log(TAG, "import routing: format=$format useGdal=$useGdal file=$displayName")

            if (useGdal) {
                if (!canUseGdal) throw IOException(NO_GDAL_MESSAGE)
                if (!gdalAllowed) throw IOException(NO_REAL_PATH_MESSAGE)
                return importViaGdal(path, sourceLabel, displayName)
            }

            val kotlinAttempt = runCatching {
                GeoTiffReader.read(channel, raf.length(), displayName = displayName)
            }
            kotlinAttempt.getOrNull()?.let { result ->
                return ImportedGeoTiff.InMemory(displayName, sourceLabel, result)
            }

            DiagnosticLog.log(
                TAG,
                "Kotlin decode failed, falling back to GDAL: " +
                    "${kotlinAttempt.exceptionOrNull()?.javaClass?.simpleName}: " +
                    "${kotlinAttempt.exceptionOrNull()?.message}"
            )
            if (!gdalAllowed || !canUseGdal) throw kotlinAttempt.exceptionOrNull() ?: IOException(NO_REAL_PATH_MESSAGE)
            return runCatching { importViaGdal(path, sourceLabel, displayName) }
                .getOrElse { gdalError ->
                    DiagnosticLog.logError(TAG, "GDAL fallback also failed", gdalError)
                    // The original Kotlin error is usually the more
                    // useful one to show for a file that is not a valid
                    // TIFF at all; GDAL's own error there tends to be
                    // more generic.
                    throw kotlinAttempt.exceptionOrNull() ?: gdalError
                }
        }
    }

    /** Whole-image and largest-block uncompressed bytes; either is null when the IFD cannot say. */
    private fun estimateClassicSizes(channel: FileChannel): Pair<Long?, Long?> = runCatching {
        val directory = TiffIfdReader.read(channel).directory
        val width = directory.imageWidth?.toLong() ?: return@runCatching null to null
        val height = directory.imageHeight?.toLong() ?: return@runCatching null to null
        val bits = directory.maxBitsPerSample ?: 8
        val imageBytes = GeoTiffImportRouter.estimateUncompressedBytes(width, height, directory.samplesPerPixel, bits)

        val tiled = directory.get(FieldTagType.TileWidth) != null
        val blockWidth = if (tiled) directory.tileWidth.toLong() else width
        val blockHeight = if (tiled) {
            directory.tileHeight.toLong()
        } else {
            // As TiffBlockReader reads it: 0 or anything past the height is one strip.
            (directory.rowsPerStrip?.toLong() ?: height).let { if (it <= 0L || it >= height) height else it }
        }
        val samplesPerBlockPixel = if (directory.planarConfiguration == PLANAR_SEPARATE) 1 else directory.samplesPerPixel
        val blockBytes = GeoTiffImportRouter.estimateBlockBytes(blockWidth, blockHeight, samplesPerBlockPixel, bits)
        DiagnosticLog.log(TAG, "size estimate: imageBytes=$imageBytes blockBytes=$blockBytes tiled=$tiled")
        imageBytes to blockBytes
    }.getOrDefault(null to null)

    private fun importViaGdal(path: String, sourceLabel: String, displayName: String): ImportedGeoTiff.OnDemand {
        // Said plainly here, not as GDAL's missing-library error.
        if (!canUseGdal) throw IOException(NO_GDAL_MESSAGE)
        tileCacheDir.mkdirs()
        val cacheFile = File(tileCacheDir, "${UUID.randomUUID()}.${GdalTileCache.EXTENSION}")
        val tileSource = GdalTileSource.open(context, path, cacheFile)
        return ImportedGeoTiff.OnDemand(
            displayName = displayName,
            sourceUri = sourceLabel,
            tileSource = tileSource,
            cacheFile = cacheFile
        )
    }

    /** The note kept beside a survey copied into the app: the document it came from, and how it was then. */
    internal object PickedCopy {
        class Note(val uri: String, val size: Long?, val modified: Long?) {
            /**
             * The document is as it was when copied: the same size and time. Without a time
             * it can't be told, and counts as changed.
             */
            fun sameAs(size: Long?, modified: Long?): Boolean =
                this.modified != null && modified == this.modified && size == this.size
        }

        fun note(uri: String, size: Long?, modified: Long?): String =
            "$uri\n${size ?: ""}\n${modified ?: ""}\n"

        /** The note in [text], or null when it isn't one. */
        fun parse(text: String): Note? {
            val lines = text.lines()
            val uri = lines.firstOrNull()?.trim().orEmpty()
            if (uri.isEmpty()) return null
            return Note(uri, lines.getOrNull(1)?.trim()?.toLongOrNull(), lines.getOrNull(2)?.trim()?.toLongOrNull())
        }
    }

    companion object {
        private const val TAG = "GeoTiffImporter"
        private const val PLANAR_SEPARATE = 2

        private const val NO_REAL_PATH_MESSAGE =
            "Couldn't access this file directly — try picking it from \"This device\" in " +
                "the file browser rather than Recent."
        private const val NO_GDAL_MESSAGE =
            "This phone runs SeaBathy as a 32-bit app, which can't open survey files this big. " +
                "Smaller GeoTIFFs still open."
        const val EXTENSION = "tif"

        /**
         * Whether GDAL can run here. Its native library ships for 64-bit ARM and x86 only (see the
         * GDAL dependency in build.gradle.kts), so with the app running as 32-bit, files that only
         * GDAL opens (big surveys, BigTIFFs, high-detail depths) can't be opened at all. The app's
         * process counts, not the phone: a 64-bit phone can still run the app as 32-bit.
         */
        val canUseGdal: Boolean
            get() = android.os.Process.is64Bit()

        /** With no real file path, files up to this size are opened from a private copy; bigger ones are refused. */
        private const val SMALL_FILE_FALLBACK_MAX_BYTES = 50L * 1024 * 1024

        /** App-owned copies of picked surveys (see the class doc); removed with their layer. */
        const val SURVEY_COPY_DIR = "surveys"

        /** Room left over after a copy, so the phone isn't filled to the brim. */
        private const val FREE_SPACE_MARGIN_BYTES = 300L * 1024 * 1024

        /** MIME types the system document picker should surface. */
        val ACCEPTED_MIME_TYPES = arrayOf(
            "image/tiff",
            "image/geotiff",
            "image/tiff-fx",
            "application/octet-stream"
        )

        /** Opens [uri] and decodes it via the Kotlin path only; used to restore an in-memory layer. */
        fun readFrom(context: Context, uri: Uri): GeoTiffReader.Result? {
            // A plain path: a file the app saved itself (seabed depths).
            if (uri.scheme == null) {
                val file = File(uri.toString())
                return RandomAccessFile(file, "r").use { raf ->
                    GeoTiffReader.read(raf.channel, raf.length(), displayName = file.nameWithoutExtension)
                }
            }
            val displayName = displayNameFor(context.contentResolver, uri)
            val (path, tempFile) = runCatching { resolvePath(context, uri, displayName) }.getOrNull() ?: return null
            return try {
                RandomAccessFile(path, "r").use { raf ->
                    GeoTiffReader.read(raf.channel, raf.length(), displayName = displayName)
                }
            } finally {
                tempFile?.delete()
            }
        }

        /**
         * The real path for [uri] ([RealPathResolver]), or a temporary private copy
         * of a small file. Returns the path, and the copy to delete afterwards when
         * one was made.
         */
        private fun resolvePath(context: Context, uri: Uri, displayName: String): Pair<String, File?> {
            val realPath = RealPathResolver.readablePath(context, uri)
            val realPathReadable = realPath?.let { RealPathResolver.canOpen(it) } == true
            DiagnosticLog.log(
                TAG,
                "real path resolution: uri=$uri resolvedPath=$realPath readable=$realPathReadable file=$displayName"
            )

            if (realPathReadable) return realPath!! to null

            val size = querySize(context, uri)
            if (size == null || size <= 0L || size > SMALL_FILE_FALLBACK_MAX_BYTES) {
                DiagnosticLog.log(
                    TAG,
                    "no direct access: resolvedPath=$realPath sizeBytes=$size cap=$SMALL_FILE_FALLBACK_MAX_BYTES"
                )
                throw IOException(NO_REAL_PATH_MESSAGE)
            }

            DiagnosticLog.log(TAG, "no real path resolved; copying into a bounded temp file: sizeBytes=$size")
            val tempFile = File.createTempFile("geotiff-import-", ".$EXTENSION", context.cacheDir)
            context.contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "Cannot read the selected file" }
                tempFile.outputStream().use { output -> input.copyTo(output) }
            }
            return tempFile.path to tempFile
        }

        private fun querySize(context: Context, uri: Uri): Long? = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst() && index >= 0) cursor.getLong(index) else null
            }
        }.getOrNull()

        private fun displayNameFor(contentResolver: android.content.ContentResolver, uri: Uri): String =
            runCatching {
                contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (cursor.moveToFirst() && index >= 0) cursor.getString(index) else null
                }
            }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.substringBeforeLast('.')
                ?: "GeoTIFF"
    }
}
