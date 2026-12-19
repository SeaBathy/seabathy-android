package au.opendepth.app.ui

import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import au.opendepth.app.conditions.ConditionsFeature
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.map.MapHolder
import au.opendepth.app.map.MapLayerIds
import au.opendepth.app.map.MapStyleFactory
import au.opendepth.app.map.OverlayLayerController
import au.opendepth.app.map.SavedAreasOutline
import au.opendepth.app.tides.TideFeature
import au.opendepth.app.util.DisplayTime
import au.opendepth.app.util.NetworkGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import java.util.Locale

/**
 * The offline test (Settings > Online and offline maps): SeaBathy acts as if there is no signal
 * ([NetworkGate]) so the user can check their downloads before a trip. While it is on, a banner
 * sits under the top bar and what is saved is outlined on the chart ([SavedAreasOutline]); the
 * "What's saved" card lists it and what is missing at the crosshair and the boat. It ends when
 * turned off, or by itself after 12 hours.
 */
class OfflineTest(
    private val activity: AppCompatActivity,
    private val preferences: SharedPreferences,
    private val mapHolder: MapHolder,
    private val scope: CoroutineScope,
    private val topBar: LinearLayout,
    private val overlays: OverlayLayerController,
    private val conditions: ConditionsFeature,
    private val tides: TideFeature,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        /** The test went on: the chart goes to the offline canvas, as with no signal. */
        fun wentOffline()
        /** The test ended: what comes back with the internet comes back. */
        fun cameBack()
        /** The chart's crosshair, or null. */
        fun crosshair(): Pair<Double, Double>?
        /** The boat's last GPS position, or null. */
        fun boat(): Pair<Double, Double>?
        fun toast(message: String)
    }

    private val palette = AppTheme.palette
    private val handler = Handler(Looper.getMainLooper())
    private val expire: Runnable = object : Runnable {
        override fun run() {
            if (!shownOn || released) return
            // The timer counts awake time and the clock may have moved: still on, look again shortly.
            if (NetworkGate.offlineTest) handler.postDelayed(this, (NetworkGate.untilMillis - System.currentTimeMillis()).coerceIn(0L, RECHECK_MS) + EXPIRY_SLACK_MS)
            else finish(auto = true)
        }
    }

    /** The banner and outlines are up. */
    private var shownOn = false
    private var released = false
    private var gatherJob: Job? = null
    /** The outlines' GeoJSON last worked out, given to each new style. */
    private var json: String? = null

    val isOn: Boolean get() = NetworkGate.offlineTest

    private val banner: LinearLayout by lazy { buildBanner() }

    init {
        // On from before (the app restarted within the 12 hours).
        if (NetworkGate.offlineTest) showOn()
    }

    /** Settings' row: asks before turning on; turns off straight away. */
    fun toggle() = if (isOn) turnOff() else confirmOn()

    private fun confirmOn() {
        InfoCard(activity).apply {
            title = "Act as if there's no signal?"
            paragraphs += "SeaBathy won't use the internet until you turn this off (or for 12 hours). What's saved is outlined on the chart."
            actions += InfoCard.Action("Cancel")
            actions += InfoCard.Action("Turn on", primary = true) { turnOn() }
        }.show()
    }

    private fun turnOn() {
        if (released) return
        NetworkGate.turnOn(preferences)
        showOn()
        callbacks.wentOffline()
    }

    fun turnOff() {
        NetworkGate.turnOff(preferences)
        if (shownOn) finish(auto = false)
    }

    private fun showOn() {
        shownOn = true
        banner.visibility = View.VISIBLE
        handler.removeCallbacks(expire)
        handler.postDelayed(expire, (NetworkGate.untilMillis - System.currentTimeMillis()).coerceAtLeast(0L) + EXPIRY_SLACK_MS)
        gather()
    }

    private fun finish(auto: Boolean) {
        shownOn = false
        handler.removeCallbacks(expire)
        gatherJob?.cancel()
        json = null
        banner.visibility = View.GONE
        removeLayers()
        callbacks.cameBack()
        if (auto) callbacks.toast("Offline test ended after 12 hours: SeaBathy uses the internet again")
    }

    /** After every style rebuild: the outlines go back on while the test is on. */
    fun onStyleInstalled() {
        if (!shownOn) return
        if (!NetworkGate.offlineTest) {
            finish(auto = true)
            return
        }
        installLayers()
        giveData()
    }

    /** Back in the app: ends a test that ran out meanwhile, else reads what's saved again. */
    fun onResume() {
        if (!shownOn) return
        if (!NetworkGate.offlineTest) finish(auto = true) else gather()
    }

    fun release() {
        released = true
        handler.removeCallbacks(expire)
        gatherJob?.cancel()
    }

    // What's saved -----------------------------------------------------------------------

    /** Reads what's saved (layers here, sea areas and tides from their files) and redraws the outlines; then [then]. */
    private fun gather(then: ((SavedAreasOutline.Saved) -> Unit)? = null) {
        gatherJob?.cancel()
        val layers = layerAreas()
        gatherJob = scope.launch {
            val now = System.currentTimeMillis()
            val sea = quietly { conditions.savedAreas() }.orEmpty().map { s ->
                SavedAreasOutline.Area(
                    SavedAreasOutline.Kind.SEA, s.name, SavedAreasOutline.seaDetail(s.forecastUntilMillis, now, ::day),
                    s.west, s.south, s.east, s.north, untilMillis = s.forecastUntilMillis
                )
            }
            val spots = quietly { tides.savedTideSpots(now) }.orEmpty()
            val saved = SavedAreasOutline.Saved(layers + sea, spots)
            val built = withContext(Dispatchers.Default) { SavedAreasOutline.geoJson(saved, ::date) }
            if (!shownOn || released) return@launch
            json = built
            giveData()
            then?.invoke(saved)
        }
    }

    /** The user's own saved layers with where they lie: map packs, depth layers and charts, shown or hidden. */
    private fun layerAreas(): List<SavedAreasOutline.Area> = overlays.stackTopFirst.mapNotNull { layer ->
        val kind = SavedAreasOutline.kindOf(layer.kind) ?: return@mapNotNull null
        val b = overlays.boundsOf(layer.id)?.takeIf { it.isValid } ?: return@mapNotNull null
        val pack = kind == SavedAreasOutline.Kind.PACK
        val minZoom = if (pack) overlays.minZoomOf(layer.id)?.toInt() else null
        val maxZoom = if (pack) overlays.packMaxZoomOf(layer.id) ?: layer.maxZoom else null
        SavedAreasOutline.Area(
            kind, layer.name, SavedAreasOutline.layerDetail(kind, minZoom, maxZoom, layer.visible),
            b.west, b.south, b.east, b.north, maxZoom = maxZoom
        )
    }

    /** The banner's "What's saved": the list, with what's missing at the crosshair and the boat. */
    fun showSaved() = gather { saved -> showCard(saved) }

    private fun showCard(saved: SavedAreasOutline.Saved) {
        val now = System.currentTimeMillis()
        InfoCard(activity).apply {
            title = "What's saved"
            subtitle = "On this phone, for use with no signal"
            if (saved.isEmpty) {
                paragraphs += "Nothing is saved yet. Offline maps, depth layers, sea conditions and tides you save show here."
            }
            val all = saved.areas.map { a ->
                InfoCard.Row(a.name, a.detail.replaceFirstChar { it.uppercase() }, if (a.kind == SavedAreasOutline.Kind.SEA) SEA_COLOUR_INT else MAP_COLOUR_INT)
            } + saved.tides.map { t -> InfoCard.Row(t.name, "Tides to ${date(t.untilMillis)}", TIDE_COLOUR_INT) }
            rows += all.take(MAX_ROWS)
            if (all.size > MAX_ROWS) paragraphs += "And ${all.size - MAX_ROWS} more."
            callbacks.crosshair()?.let { (lat, lng) ->
                paragraphs += SavedAreasOutline.gapSentence("At the crosshair", SavedAreasOutline.gaps(SavedAreasOutline.here(lat, lng, saved, now)))
            }
            callbacks.boat()?.let { (lat, lng) ->
                paragraphs += SavedAreasOutline.gapSentence("At the boat", SavedAreasOutline.gaps(SavedAreasOutline.here(lat, lng, saved, now)))
            }
            fine = "Outlined on the chart: white for maps and depths, cyan for sea conditions, amber for tides." +
                (if (isOn) " The offline test ends ${DisplayTime.format("EEE HH:mm", NetworkGate.untilMillis, Locale.getDefault())}." else "")
            if (isOn) actions += InfoCard.Action("Turn off test") { turnOff() }
            actions += InfoCard.Action("Close", primary = true)
        }.show()
    }

    // Chart --------------------------------------------------------------------------------

    private fun installLayers() {
        val style = mapHolder.style ?: return
        runCatching {
            if (style.getSource(MapLayerIds.OFFLINE_TEST_SOURCE) == null) {
                style.addSource(GeoJsonSource(MapLayerIds.OFFLINE_TEST_SOURCE, json ?: MapLayerIds.EMPTY_GEOJSON))
            }
            // Over the user's layers and the sea colours, under the tracks, route, waypoints and boat.
            val below = MapLayerIds.TRACK_CASING.takeIf { style.getLayer(it) != null }
            fun add(layer: Layer) {
                if (style.getLayer(layer.id) != null) return
                if (below != null) style.addLayerBelow(layer, below) else style.addLayer(layer)
            }
            val k = Expression.get("k")
            val colour = Expression.match(
                k, Expression.literal(MAP_COLOUR),
                Expression.stop("s", SEA_COLOUR), Expression.stop("t", TIDE_COLOUR), Expression.stop("tp", TIDE_COLOUR)
            )
            val point = Expression.eq(k, Expression.literal("tp"))
            add(LineLayer(MapLayerIds.OFFLINE_TEST_LINE, MapLayerIds.OFFLINE_TEST_SOURCE).withFilter(Expression.not(point)).withProperties(
                PropertyFactory.lineColor(colour),
                PropertyFactory.lineWidth(1.6f),
                PropertyFactory.lineOpacity(0.95f),
                PropertyFactory.lineDasharray(arrayOf(3f, 2f))
            ))
            add(CircleLayer(MapLayerIds.OFFLINE_TEST_POINT, MapLayerIds.OFFLINE_TEST_SOURCE).withFilter(point).withProperties(
                PropertyFactory.circleRadius(4f),
                PropertyFactory.circleColor(TIDE_COLOUR),
                PropertyFactory.circleStrokeColor(HALO),
                PropertyFactory.circleStrokeWidth(1.2f)
            ))
            add(SymbolLayer(MapLayerIds.OFFLINE_TEST_LABEL, MapLayerIds.OFFLINE_TEST_SOURCE).withFilter(Expression.not(point)).withProperties(
                PropertyFactory.textField(Expression.get("t")),
                // The bundled font on the offline canvas: labels draw with no signal.
                PropertyFactory.textFont(arrayOf(MapStyleFactory.labelFont(style))),
                PropertyFactory.textSize(11f),
                PropertyFactory.textColor(colour),
                PropertyFactory.textHaloColor(HALO),
                PropertyFactory.textHaloWidth(1.3f),
                PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
                PropertyFactory.symbolSpacing(320f)
            ))
        }.onFailure { DiagnosticLog.logError(TAG, "outlines not added", it) }
    }

    private fun giveData() {
        val data = json ?: return
        runCatching { mapHolder.style?.getSourceAs<GeoJsonSource>(MapLayerIds.OFFLINE_TEST_SOURCE)?.setGeoJson(data) }
            .onFailure { DiagnosticLog.logError(TAG, "outlines not updated", it) }
    }

    private fun removeLayers() {
        val style = mapHolder.style ?: return
        runCatching {
            listOf(MapLayerIds.OFFLINE_TEST_LABEL, MapLayerIds.OFFLINE_TEST_POINT, MapLayerIds.OFFLINE_TEST_LINE).forEach { style.removeLayer(it) }
            style.removeSource(MapLayerIds.OFFLINE_TEST_SOURCE)
        }.onFailure { DiagnosticLog.logError(TAG, "outlines not removed", it) }
    }

    // Banner -------------------------------------------------------------------------------

    /** A slim bar at the foot of the top bar, so the chips, values box and compass sit below it. */
    private fun buildBanner(): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        setBackgroundColor(BANNER_FILL)
        setPadding(activity.dp(12), activity.dp(6), activity.dp(12), activity.dp(8))
        addView(TextView(activity).apply {
            text = "Offline test on: no internet used. Outlined: what's saved."
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(WARNING_INT)
        })
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        fun button(label: String, onClick: () -> Unit) = Button(activity).apply {
            text = label
            applySecondaryStyle(palette)
            textSize = 13f
            minHeight = activity.dp(36)
            minimumHeight = activity.dp(36)
            setPadding(activity.dp(14), 0, activity.dp(14), 0)
            setOnClickListener { onClick() }
        }
        row.addView(button("What's saved") { showSaved() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, activity.dp(36)))
        row.addView(button("Turn off") { turnOff() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, activity.dp(36)).apply {
            marginStart = activity.dp(8)
        })
        addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(6)
        })
        // Beside a side rail (phone on its side) the frame floats it along the top instead.
        val frame = ChartFrame.of(topBar)
        if (frame != null) frame.hostBanner(this)
        else topBar.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    internal companion object {
        const val TAG = "OfflineTest"
        const val MAX_ROWS = 24
        /** The timer fires a moment after the end, so the gate already reads off. */
        const val EXPIRY_SLACK_MS = 1_000L
        /** A timer that fired early looks again within this. */
        const val RECHECK_MS = 60_000L
        const val MAP_COLOUR = "#FFFFFF"
        const val SEA_COLOUR = "#22D3EE"
        const val TIDE_COLOUR = "#F5B942"
        const val HALO = "#0B1622"
        const val MAP_COLOUR_INT = 0xFFFFFFFF.toInt()
        const val SEA_COLOUR_INT = 0xFF22D3EE.toInt()
        const val TIDE_COLOUR_INT = 0xFFF5B942.toInt()
        /** The sea conditions card's warning amber. */
        const val WARNING_INT = 0xFFF5B942.toInt()
        const val BANNER_FILL = 0x33F5B942

        fun day(millis: Long): String = DisplayTime.format("EEE d MMM", millis, Locale.getDefault())
        fun date(millis: Long): String = DisplayTime.format("d MMM yyyy", millis, Locale.getDefault())

        /** [block]'s answer, or null when it fails (a cancel still cancels). */
        suspend fun <T> quietly(block: suspend () -> T): T? = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagnosticLog.logError(TAG, "reading what's saved FAILED", e)
            null
        }
    }
}
