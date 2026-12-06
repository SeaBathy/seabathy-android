package au.opendepth.app.map

import android.graphics.RectF
import au.opendepth.app.diagnostics.DiagnosticLog
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.android.geometry.LatLng
import java.util.Locale
import kotlin.math.abs

/**
 * Produces the depth readout under the crosshair.
 *
 * An imported GeoTIFF gives an exact sounding, so it is preferred. Otherwise
 * the nearest rendered contour features from a vector MBTiles layer are used.
 * Being near a contour does not say which side of it the crosshair is on, so
 * that readout only names the shallowest contour close by ("near 5.0 m
 * contour") and never claims the water is deeper than it.
 */
class DepthQueryController(
    private val mapHolder: MapHolder,
    private val overlays: OverlayLayerController
) {
    /**
     * Formatted readout, or an empty string when nothing is known. Call on
     * the main thread: the raster samples run on [Dispatchers.IO] (a GDAL
     * read can wait seconds behind a tile render holding its dataset lock),
     * the rendered-contour fallback back on the main thread.
     */
    suspend fun query(
        latitude: Double,
        longitude: Double,
        format: (metres: Double) -> String = { String.format(Locale.US, if (it > 0) "+%.1f m" else "%.1f m", abs(it)) }
    ): String {
        depthMetres(latitude, longitude)?.let { return format(it) }
        val contourMetres = nearestContourMetres(latitude, longitude)
        return ContourReadout.label(contourMetres, format)
    }

    /** Survey depth at a point from the visible depth layers, metres (negative down), or null. */
    suspend fun depthMetres(latitude: Double, longitude: Double): Double? {
        val sources = overlays.visibleDepthSourcesTopFirst()
        val metres = if (sources.isEmpty()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                // A source closed by a layer removal mid-query just has no answer;
                // a real read error is logged (first one only: it recurs on every camera move).
                sources.firstNotNullOfOrNull { source ->
                    runCatching { source.sampleMetres(latitude, longitude) }
                        .onFailure { error ->
                            if (sampleFailureLogged.compareAndSet(false, true)) {
                                DiagnosticLog.logError(TAG, "depth sample FAILED (later failures not logged)", error)
                            }
                        }
                        .getOrNull()
                }
            }
        }
        return metres
    }

    /** Shallowest contour (metres, negative down) in the smallest search box that finds one, or null. */
    private fun nearestContourMetres(latitude: Double, longitude: Double): Double? {
        val map = mapHolder.map ?: return null
        val layerIds = overlays.contourLayerIds()
        if (layerIds.isEmpty()) return null

        val point = map.projection.toScreenLocation(LatLng(latitude, longitude))
        for (radius in SEARCH_RADII) {
            val bounds = RectF(
                point.x - radius,
                point.y - radius,
                point.x + radius,
                point.y + radius
            )

            val found = ArrayList<Double>()
            for (feature in map.queryRenderedFeatures(bounds, *layerIds)) {
                val metres = ContourReadout.CONTOUR_PROPERTIES.firstNotNullOfOrNull { name ->
                    feature.getNumberProperty(name)?.let { ContourReadout.metresOf(name, it.toDouble()) }
                } ?: continue
                found += metres
            }

            ContourReadout.shallowest(found)?.let { return it }
        }

        return null
    }

    private val sampleFailureLogged = AtomicBoolean(false)

    private companion object {
        const val TAG = "DepthQuery"
        val SEARCH_RADII = floatArrayOf(40f, 80f, 150f, 300f)
    }
}

/**
 * The contour fallback of the crosshair readout, kept free of map types so it
 * can be tested. Contour values are metres, negative down.
 */
internal object ContourReadout {
    /** Feature properties read, in order. */
    val CONTOUR_PROPERTIES = listOf("Contour", "contour", "depth", "DEPTH")

    /**
     * A property value as metres (negative down), or null for land. "depth"
     * and "DEPTH" are positive down; "Contour" and "contour" are heights
     * (gdal_contour style), negative down, so their positive values are land.
     */
    fun metresOf(property: String, raw: Double): Double? {
        if (!raw.isFinite()) return null
        return when (property) {
            "depth", "DEPTH" -> if (raw < 0) null else 0.0 - raw
            else -> if (raw > 0) null else raw
        }
    }

    /** The shallowest of the contours found (the coastline, 0 m, counts), or null. */
    fun shallowest(found: List<Double>): Double? = found.maxOrNull()

    /** "near 5.0 m contour", or "" when no contour is close. */
    fun label(contourMetres: Double?, format: (metres: Double) -> String): String =
        if (contourMetres == null) "" else "near ${format(contourMetres)} contour"
}
