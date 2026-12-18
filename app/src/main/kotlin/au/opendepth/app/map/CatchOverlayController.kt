package au.opendepth.app.map

import android.content.Context
import android.graphics.RectF
import android.util.Log
import androidx.core.content.ContextCompat
import au.opendepth.app.R
import au.opendepth.app.model.Catch
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * The catch log on the chart: a fish on a rounded square for each catch (an outline for one
 * released), with its species from zoom 12. Just under the waypoints, which stay on top and win
 * a shared tap. The images go on every new style (MapLibre drops them with the old one). Style
 * errors are caught here so they can't break the rest of the map.
 */
class CatchOverlayController(
    private val context: Context,
    private val mapHolder: MapHolder,
    private val catches: List<Catch>
) {
    /** Whether catches are drawn ("Show catches on the chart"). */
    var visible: Boolean = true
        private set

    fun install() {
        val style = mapHolder.style ?: return
        runCatching {
            addImage(style, CatchGeoJson.ICON_KEPT, R.drawable.ic_catch_badge)
            addImage(style, CatchGeoJson.ICON_RELEASED, R.drawable.ic_catch_badge_outline)
            val source = style.getSourceAs<GeoJsonSource>(SOURCE)
            if (source == null) style.addSource(GeoJsonSource(SOURCE, geoJson())) else source.setGeoJson(geoJson())
            add(style, SymbolLayer(ICONS, SOURCE).withProperties(
                PropertyFactory.iconImage(Expression.get(CatchGeoJson.ICON)),
                PropertyFactory.iconSize(ICON_SIZE),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            ))
            add(style, SymbolLayer(LABELS, SOURCE).withProperties(
                PropertyFactory.textField(Expression.get(CatchGeoJson.LABEL)),
                PropertyFactory.textFont(arrayOf(MapStyleFactory.labelFont(style))),
                PropertyFactory.textSize(LABEL_SP),
                PropertyFactory.textColor(WHITE),
                PropertyFactory.textHaloColor(BLACK),
                PropertyFactory.textHaloWidth(1.2f),
                PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
                PropertyFactory.textOffset(arrayOf(0f, LABEL_OFFSET_EM)),
                PropertyFactory.textAllowOverlap(false)
            ).apply { minZoom = LABEL_MIN_ZOOM })
        }.onFailure { Log.e(TAG, "catch layer install FAILED", it) }
    }

    /** Draws the catches again (one added, moved, renamed or removed). */
    fun render() {
        runCatching { mapHolder.style?.getSourceAs<GeoJsonSource>(SOURCE)?.setGeoJson(geoJson()) }
            .onFailure { Log.e(TAG, "catch render FAILED", it) }
    }

    fun setVisible(shown: Boolean) {
        if (shown == visible) return
        visible = shown
        render()
    }

    /** The catch drawn under a tapped point, if any. */
    fun catchIdAt(latLng: LatLng): String? {
        if (!visible || catches.isEmpty()) return null
        val map = mapHolder.map ?: return null
        return runCatching {
            val p = map.projection.toScreenLocation(latLng)
            val box = RectF(p.x - HIT_RADIUS_PX, p.y - HIT_RADIUS_PX, p.x + HIT_RADIUS_PX, p.y + HIT_RADIUS_PX)
            map.queryRenderedFeatures(box, ICONS).firstOrNull()?.getStringProperty(CatchGeoJson.ID)
        }.onFailure { Log.w(TAG, "catch hit test FAILED", it) }.getOrNull()
    }

    private fun geoJson(): String = if (visible) CatchGeoJson.build(catches) else MapLayerIds.EMPTY_GEOJSON

    private fun addImage(style: Style, id: String, drawable: Int) {
        ContextCompat.getDrawable(context, drawable)?.let { style.addImage(id, it) }
    }

    /** Under the waypoints, which stay on top; above every overlay. */
    private fun add(style: Style, layer: Layer) {
        if (style.getLayer(layer.id) != null) return
        if (style.getLayer(MapLayerIds.WAYPOINT_LAYER) != null) style.addLayerBelow(layer, MapLayerIds.WAYPOINT_LAYER) else style.addLayer(layer)
    }

    companion object {
        private const val TAG = "SeaBathyCatches"
        const val SOURCE = "catch-src"
        const val ICONS = "catch-icons"
        const val LABELS = "catch-labels"
        private const val WHITE = "#FFFFFF"
        private const val BLACK = "#000000"
        private const val ICON_SIZE = 0.9f
        private const val LABEL_SP = 11f
        private const val LABEL_OFFSET_EM = 1.1f
        private const val LABEL_MIN_ZOOM = 12f
        private const val HIT_RADIUS_PX = 24f
    }
}

/** The catches as GeoJSON for the chart: a point each with its id, symbol and species. Pure, unit-tested. */
object CatchGeoJson {
    const val ID = "id"
    const val ICON = "icon"
    const val LABEL = "label"
    const val ICON_KEPT = "catch-badge"
    const val ICON_RELEASED = "catch-badge-outline"

    fun build(catches: List<Catch>): String = GeoJson.featureCollection(
        catches.filter { it.lat.isFinite() && it.lng.isFinite() }.map { c ->
            GeoJson.point(
                lat = c.lat,
                lng = c.lng,
                properties = """{"$ID":"${GeoJson.jsonEscape(c.id)}",""" +
                    """"$ICON":"${if (c.kept == false) ICON_RELEASED else ICON_KEPT}",""" +
                    """"$LABEL":"${GeoJson.jsonEscape(c.species.trim())}"}"""
            )
        }
    )
}
