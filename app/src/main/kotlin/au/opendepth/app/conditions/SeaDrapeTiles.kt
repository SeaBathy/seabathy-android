package au.opendepth.app.conditions

import android.graphics.Bitmap
import au.opendepth.app.diagnostics.DiagnosticLog
import java.io.ByteArrayOutputStream
import java.util.concurrent.Semaphore

/**
 * Draws the sea conditions' tiles for the 3D view ([ConditionsTiles]) as PNGs, on the 3D
 * page's own request threads. The shore is cut by the coastline already on the phone (saved
 * OpenStreetMap tiles, the built-in outline elsewhere): the 3D view never fetches any.
 */
internal class SeaDrapeTiles(private val coastline: Coastline) {
    /** At most two tiles worked out at once: the rest wait, so the phone stays responsive. */
    private val gate = Semaphore(2)

    /**
     * A reader of [a]'s tiles: [scale] and the samplers are worked out on the first tile.
     * [clipped] reads right to the shore (cut there by the mask); [plain] is for where there's
     * no coastline to cut with.
     */
    fun reader(
        a: ConditionsArea,
        scale: Lazy<ColourScale>,
        clipped: Lazy<ConditionsPicture.Sampler?>,
        plain: Lazy<ConditionsPicture.Sampler?>,
        band: ClosedFloatingPointRange<Double>?
    ): (Int, Int, Int) -> ByteArray? = { z, x, y -> read(a, z, x, y, scale, clipped, plain, band) }

    private fun read(
        a: ConditionsArea, z: Int, x: Int, y: Int, scale: Lazy<ColourScale>,
        clipped: Lazy<ConditionsPicture.Sampler?>, plain: Lazy<ConditionsPicture.Sampler?>,
        band: ClosedFloatingPointRange<Double>?
    ): ByteArray? {
        if (z < ConditionsTiles.MIN_ZOOM || z > ConditionsTiles.MAX_ZOOM) return null
        val win = ConditionsTiles.window(a, z, x, y) ?: return null
        try {
            gate.acquire()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return null
        }
        return try {
            val mask = runCatching { coastline.mask(win.south, win.west, win.north, win.east, win.width, win.height) }
                .onFailure { DiagnosticLog.logError(TAG, "3D sea mask FAILED", it) }.getOrNull()
            val sampler = (if (mask != null) clipped.value else plain.value) ?: return null
            val pixels = ConditionsTiles.render(a, z, x, y, scale.value, sampler, band, mask) ?: return null
            encode(pixels)
        } catch (e: OutOfMemoryError) {
            DiagnosticLog.logError(TAG, "3D sea tile $z/$x/$y out of memory", e)
            null
        } catch (e: Exception) {
            DiagnosticLog.logError(TAG, "3D sea tile $z/$x/$y FAILED", e)
            null
        } finally {
            gate.release()
        }
    }

    private fun encode(pixels: ConditionsPicture.Pixels): ByteArray? {
        val bitmap = Bitmap.createBitmap(pixels.argb, pixels.width, pixels.height, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream(16 * 1024).use { out ->
                if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) out.toByteArray() else null
            }
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val TAG = "SeaDrapeTiles"
    }
}
