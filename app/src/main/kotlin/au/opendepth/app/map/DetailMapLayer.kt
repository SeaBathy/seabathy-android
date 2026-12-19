package au.opendepth.app.map

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.core.content.edit
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.storage.HighDetailDepths
import au.opendepth.app.ui.AreaPicker
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import java.util.concurrent.Executors

/**
 * The detail map on the chart ([DetailMap]): shown while a seabed box is being drawn with its
 * Detail map ticked, or all the time from Settings → Depths → Where the detail is. Its data is
 * worked out once, off the main thread, the first time it is shown, and kept for the next
 * basemap. It sits just above the user's own layers, under the fishing areas and marine park
 * zones, and fades out as the chart zooms in so it never hides the depth colours close in.
 */
class DetailMapLayer(
    context: Context,
    private val mapHolder: MapHolder,
    private val prefs: SharedPreferences,
    /** Shown or hidden: its credit comes or goes. */
    private val onShownChanged: () -> Unit
) {
    private val app = context.applicationContext

    /** On from Settings: shown all the time, not only while a box is drawn. */
    var always: Boolean = prefs.getBoolean(KEY_ON, false)
        private set
    private var picking = false
    val shown: Boolean get() = always || picking

    private class Built(val json: String, val index: DetailMap.Index)

    @Volatile private var built: Built? = null
    private var building = false
    private var givenStyle: Style? = null
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "detail-map").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    fun setAlways(on: Boolean) {
        prefs.edit { putBoolean(KEY_ON, on) }
        change { always = on }
    }

    private fun setPicking(on: Boolean) = change { picking = on }

    private fun change(assign: () -> Unit) {
        val was = shown
        assign()
        apply()
        if (shown != was) onShownChanged()
    }

    /** The credit while it shows. */
    fun credits(): List<String> = if (shown) listOf(DetailMap.CREDIT) else emptyList()

    /**
     * The seabed box picker's Detail map tick box: on at first for High detail and off for
     * Standard, then as last left in each. The map shows while it is ticked and the picker is open.
     */
    fun pickerToggle(highDetail: Boolean): AreaPicker.Toggle {
        val key = if (highDetail) KEY_PICKING else KEY_PICKING_STANDARD
        val initial = prefs.getBoolean(key, highDetail)
        setPicking(initial)
        return AreaPicker.Toggle(
            label = "Detail map",
            initial = initial,
            legend = legend(),
            onChange = { on ->
                prefs.edit { putBoolean(key, on) }
                setPicking(on)
            },
            onDismiss = { setPicking(false) }
        )
    }

    /** The colours' key: a coloured square before each tier's detail. */
    fun legend(): CharSequence {
        val sb = SpannableStringBuilder()
        DetailMap.TIER_COLOURS.zip(DetailMap.TIER_LABELS).forEachIndexed { i, (colour, label) ->
            if (i > 0) sb.append("  ")
            val start = sb.length
            sb.append("■")
            sb.setSpan(ForegroundColorSpan(DetailMap.colour(colour)), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append(" ").append(label)
        }
        return sb
    }

    // The map --------------------------------------------------------------------------------------

    /**
     * Puts the layers on a style that has just loaded, just above the user's own layers. Called
     * after the fishing layers are installed, so their areas (and the marine park zones) stay on
     * top of it.
     */
    fun install() {
        val style = mapHolder.style ?: return
        if (style.getLayer(MODELS) == null) runCatching {
            if (style.getSource(SOURCE) == null) style.addSource(GeoJsonSource(SOURCE, MapLayerIds.EMPTY_GEOJSON))
            var previous: String? = null
            // Over the sea picture when it is on, else just above the user's layers.
            val base = MapLayerIds.areasBase { style.getLayer(it) != null }
            for (layer in layers(style)) {
                val anchor = previous ?: base
                if (style.getLayer(anchor) != null) style.addLayerAbove(layer, anchor) else style.addLayer(layer)
                previous = layer.id
            }
        }.onFailure { DiagnosticLog.logError(TAG, "install failed", it) }
        apply()
    }

    private fun layers(style: Style): List<Layer> {
        val k = Expression.get("k")
        val tier = Expression.toNumber(Expression.get("tier"))
        val stops = DetailMap.TIER_COLOURS.mapIndexed { i, c -> Expression.stop(i, c) }.toTypedArray()
        val colour = Expression.match(tier, Expression.literal(DetailMap.TIER_COLOURS.last()), *stops)
        // The coarsest tier (the national model) covers everything, land too, so it is the faintest.
        fun fading(opacity: Float) = Expression.interpolate(Expression.linear(), Expression.zoom(),
            Expression.stop(FADE_START_ZOOM, Expression.match(tier, Expression.literal(opacity),
                Expression.stop(DetailMap.TIERS - 1, COARSEST_OPACITY))),
            Expression.stop(DetailMap.FADE_END_ZOOM, 0f))
        val hidden = PropertyFactory.visibility(Property.NONE)
        // The areas are cut into bands that meet edge to edge: an anti-aliased edge would draw a
        // faint line along every join. Gone by the fade's end, so not drawn past it.
        val seamless = PropertyFactory.fillAntialias(false)
        return listOf(
            FillLayer(MODELS, SOURCE).withFilter(Expression.eq(k, Expression.literal("m"))).withProperties(
                PropertyFactory.fillColor(colour),
                PropertyFactory.fillOpacity(fading(MODEL_OPACITY)),
                seamless,
                hidden
            ).apply { maxZoom = DetailMap.FADE_END_ZOOM.toFloat() },
            // Over the models: a survey shows in its own colour wherever it lies.
            FillLayer(SURVEYS, SOURCE).withFilter(Expression.eq(k, Expression.literal("s"))).withProperties(
                PropertyFactory.fillColor(colour),
                PropertyFactory.fillOpacity(fading(SURVEY_OPACITY)),
                seamless,
                hidden
            ).apply { maxZoom = DetailMap.FADE_END_ZOOM.toFloat() },
            // The finest surveys' edges stay once the colours have faded.
            LineLayer(OUTLINES, SOURCE).withFilter(Expression.eq(k, Expression.literal("o"))).withProperties(
                PropertyFactory.lineColor(colour),
                PropertyFactory.lineOpacity(0.9f),
                PropertyFactory.lineWidth(Expression.interpolate(Expression.linear(), Expression.zoom(),
                    Expression.stop(7, 0.6f), Expression.stop(13, 1.4f))),
                hidden
            ).apply { minZoom = 7f },
            // Overseas: dashed, a nominal outline rather than data.
            LineLayer(REGIONS, SOURCE).withFilter(Expression.eq(k, Expression.literal("r"))).withProperties(
                PropertyFactory.lineColor(colour),
                PropertyFactory.lineOpacity(0.85f),
                PropertyFactory.lineWidth(1.3f),
                PropertyFactory.lineDasharray(arrayOf(4f, 3f)),
                hidden
            ),
            SymbolLayer(REGION_LABELS, SOURCE).withFilter(Expression.eq(k, Expression.literal("r"))).withProperties(
                PropertyFactory.textField(Expression.get("t")),
                PropertyFactory.textFont(arrayOf(MapStyleFactory.labelFont(style))),
                PropertyFactory.textSize(11f),
                PropertyFactory.textColor("#E2E8F0"),
                PropertyFactory.textHaloColor(HALO),
                PropertyFactory.textHaloWidth(1.3f),
                PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
                PropertyFactory.symbolSpacing(320f),
                PropertyFactory.textOptional(true),
                hidden
            )
        )
    }

    /** Shows or hides the layers as [shown] says, giving the map the data once it's worked out. */
    fun apply() {
        val style = mapHolder.style ?: return
        val on = shown
        if (on) ensureBuilt()
        runCatching {
            val data = built
            if (on && data != null && givenStyle !== style) {
                style.getSourceAs<GeoJsonSource>(SOURCE)?.let { source ->
                    source.setGeoJson(data.json)
                    givenStyle = style
                }
            }
            val visibility = PropertyFactory.visibility(if (on && data != null) Property.VISIBLE else Property.NONE)
            ALL_LAYERS.forEach { style.getLayer(it)?.setProperties(visibility) }
        }.onFailure { DiagnosticLog.logError(TAG, "apply failed", it) }
    }

    /** Works the map out once in the background (the lists are read from the phone, not the internet). */
    private fun ensureBuilt() {
        if (built != null || building) return
        building = true
        val started = runCatching {
            worker.execute {
                val result = runCatching {
                    val sources = HighDetailDepths.detailSources(app)
                    val patches = DetailMap.patches(sources.surveys, sources.ausseabedJson)
                    val regions = DetailMap.regions()
                    Built(DetailMap.geoJson(patches, regions), DetailMap.Index(patches, regions))
                }.onFailure { DiagnosticLog.logError(TAG, "building the detail map FAILED", it) }.getOrNull()
                main.post {
                    building = false
                    if (result != null) {
                        built = result
                        apply()
                    }
                }
            }
        }
        // Refused once released: the app is closing.
        if (started.isFailure) building = false
    }

    /** The card for a tap at this spot while the map's colours show (asked after the buoys and zones on top of it); null otherwise. */
    fun describeAt(lat: Double, lng: Double): MapInfo? {
        if (!shown) return null
        val zoom = mapHolder.map?.cameraPosition?.zoom ?: return null
        if (zoom >= DetailMap.FADE_END_ZOOM) return null
        val hit = built?.index?.at(lat, lng) ?: return null
        return DetailMap.info(hit)
    }

    /** The app is closing: the worker ends. */
    fun release() {
        worker.shutdownNow()
        main.removeCallbacksAndMessages(null)
    }

    companion object {
        private const val TAG = "SeaBathyDetailMap"
        /** Settings → Depths → Where the detail is. */
        const val KEY_ON = "detail_map_on"
        /** The High detail box picker's tick box, and the Standard one's. */
        const val KEY_PICKING = "detail_map_picking"
        const val KEY_PICKING_STANDARD = "detail_map_picking_standard"

        private const val SOURCE = "detail-map-src"
        private const val MODELS = MapLayerIds.DETAIL_MAP_BOTTOM
        private const val SURVEYS = "detail-map-surveys"
        private const val OUTLINES = "detail-map-outlines"
        private const val REGIONS = "detail-map-regions"
        private const val REGION_LABELS = "detail-map-region-labels"
        private val ALL_LAYERS = listOf(MODELS, SURVEYS, OUTLINES, REGIONS, REGION_LABELS)

        /** The colours start fading here and are gone by [DetailMap.FADE_END_ZOOM]. */
        private const val FADE_START_ZOOM = 10f
        /** The models lie under the surveys, so they are fainter: where both are, the survey's colour wins. */
        private const val MODEL_OPACITY = 0.25f
        private const val SURVEY_OPACITY = 0.35f
        private const val COARSEST_OPACITY = 0.15f
        private const val HALO = "#0B1622"
    }
}
