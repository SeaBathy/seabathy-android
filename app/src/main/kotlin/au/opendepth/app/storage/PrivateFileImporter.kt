package au.opendepth.app.storage

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import au.opendepth.app.diagnostics.DiagnosticLog
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Copies a picked file into private storage: to a temporary file first,
 * renamed only once the caller's check passes, so a failed import leaves
 * nothing behind and never overwrites a layer. Copies from the real path
 * when [RealPathResolver] finds one (faster), else from the `content://`
 * stream.
 */
class PrivateFileImporter(
    private val contentResolver: ContentResolver,
    private val destinationDir: File,
    private val extension: String,
    private val fallbackPrefix: String,
    private val context: Context? = null
) {
    data class ImportedFile(val displayName: String, val file: File)

    init {
        destinationDir.mkdirs()
    }

    /**
     * @param validate called with the fully copied temporary file. Throw from
     * here to reject the import; the temporary file is always cleaned up.
     */
    fun import(uri: Uri, validate: (File) -> Unit = {}): ImportedFile {
        val originalName = queryDisplayName(uri)
        val safeName = FilenamePolicy.safeBaseName(
            originalName.substringBeforeLast('.'),
            FilenamePolicy.timestampedFallback(fallbackPrefix)
        )

        val finalFile = uniqueDestination(safeName)
        val temporaryFile = File(destinationDir, ".import-${UUID.randomUUID()}.tmp")

        try {
            val realPath = context?.let { RealPathResolver.resolve(it, uri) }
                ?.takeIf { File(it).canRead() }
            DiagnosticLog.log(
                TAG,
                "copy start: uri=$uri extension=$extension " +
                    "via=${if (realPath != null) "realPath($realPath)" else "contentResolver stream"}"
            )
            // Refused up front when the phone hasn't the room, rather than filling it to the last byte.
            val size = if (realPath != null) File(realPath).length() else querySize(uri)
            if (size != null && size > 0 && destinationDir.usableSpace < size + FREE_SPACE_MARGIN_BYTES) {
                val need = size + FREE_SPACE_MARGIN_BYTES
                val needText = if (need >= 1_000_000_000L) String.format(java.util.Locale.US, "%.1f GB", need / 1e9)
                    else "${(need + 999_999) / 1_000_000} MB"
                throw IOException("Not enough free space on the phone to copy this file: it needs about $needText.")
            }
            val copyStart = System.currentTimeMillis()
            if (realPath != null) {
                File(realPath).copyTo(temporaryFile, overwrite = true)
            } else {
                contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "Cannot read the selected file" }
                    temporaryFile.outputStream().use { output -> input.copyTo(output) }
                }
            }
            val copyElapsedMs = System.currentTimeMillis() - copyStart
            DiagnosticLog.log(
                TAG,
                "copy finished: bytes=${temporaryFile.length()} elapsedMs=$copyElapsedMs"
            )

            if (!temporaryFile.exists() || temporaryFile.length() <= 0L) {
                throw IOException("The selected file is empty")
            }

            validate(temporaryFile)

            if (!temporaryFile.renameTo(finalFile)) {
                temporaryFile.copyTo(finalFile, overwrite = false)
                temporaryFile.delete()
            }

            return ImportedFile(finalFile.nameWithoutExtension, finalFile)
        } catch (error: Throwable) {
            DiagnosticLog.logError(TAG, "copy/validate failed", error)
            temporaryFile.delete()
            // Only the destination this import created is removed, because
            // uniqueDestination() never selects an existing file.
            finalFile.delete()
            throw error
        }
    }

    private companion object {
        const val TAG = "PrivateFileImporter"
        /** Room left over after a copy, so the phone isn't filled to the last byte. */
        const val FREE_SPACE_MARGIN_BYTES = 50L * 1024 * 1024
    }

    /** The picked file's size in bytes, when its provider says. */
    private fun querySize(uri: Uri): Long? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) cursor.getLong(index) else null
        }
    }.getOrNull()

    private fun queryDisplayName(uri: Uri): String = runCatching {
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
        ?: "${FilenamePolicy.timestampedFallback(fallbackPrefix)}.$extension"

    private fun uniqueDestination(baseName: String): File {
        var candidate = File(destinationDir, "$baseName.$extension")
        var suffix = 2
        while (candidate.exists()) {
            candidate = File(destinationDir, "$baseName-$suffix.$extension")
            suffix++
        }
        return candidate
    }
}
