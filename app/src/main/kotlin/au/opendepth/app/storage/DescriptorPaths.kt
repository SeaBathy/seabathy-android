package au.opendepth.app.storage

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.gdal.FdFileSystem

/**
 * Keeps picked documents open so GDAL can read them in place through
 * [FdFileSystem] (`/vsiseabathyfd/<fd>/survey.tif`), with no storage
 * permission and no copy. Each document stays open while its layer is there,
 * since the layer reads tiles from it on demand; the same URI always gets the
 * same descriptor. [release] closes it once nothing reads it any more. After a
 * restart the document is opened again from the persisted URI grant.
 */
object DescriptorPaths {
    private const val TAG = "DescriptorPaths"
    private val open = HashMap<String, ParcelFileDescriptor>()

    /** A document opened for GDAL: its [path], and whether this call opened it ([fresh]) rather than finding it open. */
    class Opened(val path: String, val fresh: Boolean)

    /** A GDAL path to [uri]'s open document, or null when it can't be opened or the reader isn't available. */
    @Synchronized
    fun gdalPathFor(context: Context, uri: Uri): String? = openFor(context, uri)?.path

    /** As [gdalPathFor], also saying whether the document was opened just now. */
    @Synchronized
    fun openFor(context: Context, uri: Uri): Opened? {
        if (!FdFileSystem.available) return null
        val key = uri.toString()
        synchronized(open) { open[key] }?.let { return Opened(FdFileSystem.pathFor(it.fd), fresh = false) }
        val descriptor = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }
            .onFailure { DiagnosticLog.logError(TAG, "open failed for $uri", it) }
            .getOrNull() ?: return null
        synchronized(open) { open[key] = descriptor }
        DiagnosticLog.log(TAG, "reading $uri in place via ${FdFileSystem.pathFor(descriptor.fd)}")
        return Opened(FdFileSystem.pathFor(descriptor.fd), fresh = true)
    }

    /**
     * Closes the document picked as [source] (its `content://` URI as text). Only once nothing
     * reads it: every layer on it (a chart made from it too) removed and its GDAL source closed,
     * or an import of it that failed. Picked again later, it is opened afresh, so a document
     * replaced since is read as it is now, and a deleted one frees its space.
     */
    fun release(source: String) {
        close(source, detach(source) ?: return)
    }

    /**
     * Takes [source]'s document out of the open ones without closing it, so the same document
     * picked again from now on is opened afresh; the caller closes the one returned once what
     * reads it has closed ([close]). Never waits behind a document being opened.
     */
    fun detach(source: String): ParcelFileDescriptor? = synchronized(open) { open.remove(source) }

    /** Closes a document taken out by [detach]. */
    fun close(source: String, descriptor: ParcelFileDescriptor) {
        runCatching { descriptor.close() }
            .onFailure { DiagnosticLog.logError(TAG, "close failed for $source", it) }
        DiagnosticLog.log(TAG, "closed $source")
    }
}
