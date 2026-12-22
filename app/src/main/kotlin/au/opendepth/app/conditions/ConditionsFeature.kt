package au.opendepth.app.conditions

import android.app.Dialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.map.MapHolder
import au.opendepth.app.map.MapLayerIds
import au.opendepth.app.map.MapStyleFactory
import au.opendepth.app.model.GeoBounds
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.SeaSpeedUnit
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.ui.AppTheme
import au.opendepth.app.ui.PanelDialogs
import au.opendepth.app.ui.applyPrimaryStyle
import au.opendepth.app.ui.applySecondaryStyle
import au.opendepth.app.ui.dp
import au.opendepth.app.ui.roundedBackground
import au.opendepth.app.util.DisplayTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngQuad
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.ImageSource
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Sea conditions for fishing: surface currents (tidal flow included), waves,
 * swell and wind forecast hourly for up to 8 days, plus the latest satellite
 * sea temperature and chlorophyll. Downloaded for the area on screen and
 * saved, so it works offline at sea. Shown as a colour layer (with its own
 * opacity) and arrows over the chart, a time slider to step through the
 * forecast, and the values under the crosshair.
 */
class ConditionsFeature(
    private val activity: AppCompatActivity,
    private val panels: PanelDialogs,
    private val mapHolder: MapHolder,
    private val scope: CoroutineScope,
    private val preferences: SharedPreferences,
    private val units: () -> NavUnits,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun toast(message: String)
        fun showArea(bounds: GeoBounds)
        /** The data credits changed (shown or hidden). */
        fun creditsChanged()
        /** Working internet now (checked, not just a network). */
        fun isOnline(): Boolean
        /** The phone's last known position, for following the GPS before this app has had a fix. */
        fun lastKnownPosition(): Pair<Double, Double>?
        /** Turns the GPS on, if it's off. */
        fun startGps()
        /** Navigating a route: the navigation display has the top of the chart. */
        fun isNavigating(): Boolean
        /** The waypoints, wrecks and artificial reefs on screen, for the readings at marks. Main thread. */
        fun marksInView(): List<MarkReadings.Mark> = emptyList()
        /** A time was picked on the time bar, or it went back to now ([barTime]): the tide chip follows it. */
        fun barTimeChanged() {}
        /** The tide at [millis] for the values box's Tide line, when a tide curve is loaded; null otherwise. */
        fun tideAt(millis: Long): au.opendepth.app.tides.TideBoxLine.Line? = null
        /** "About this layer" for the sea map shown (the card's info button). */
        fun aboutLayer(choice: ColourChoice, picture: SatelliteGrid?) {}
        /** The map key, from a tap on the card's colour key. */
        fun showMapKey() {}
    }

    private val store = ConditionsStore(File(activity.filesDir, "conditions"))

    /**
     * Reading and drawing the weather run on their own thread (short jobs, at
     * normal priority, so the picture comes up quickly); downloads on another
     * at background priority, so a long download and its parsing never take
     * the processor from the chart's survey tiles, nor hold up a picture.
     */
    private val work = conditionsThread("sea-conditions", android.os.Process.THREAD_PRIORITY_DEFAULT)
    private val downloads = conditionsThread("sea-conditions-download", android.os.Process.THREAD_PRIORITY_BACKGROUND)
    private val client = ConditionsClient.forApp(preferences)

    /** What to download and when, one at a time: see [WeatherEngine]. */
    private val engine: WeatherEngine by lazy {
        WeatherEngine(
            store = store,
            net = object : WeatherNet {
                private fun grid(south: Double, west: Double, north: Double, east: Double, perSide: Int): GeoGrid =
                    GeoGrid.covering(south, west, north, east, max(MIN_STEP_DEG, max(north - south, east - west) / (perSide - 1)), perSide)

                override fun forecast(south: Double, west: Double, north: Double, east: Double, days: Int, userAsked: Boolean, keepSea: ForecastGrid?, onProgress: (Double) -> Unit): ForecastGrid =
                    client.forecast(
                        grid(south, west, north, east, MAX_POINTS_PER_SIDE), days,
                        grid(south, west, north, east, MAX_WIND_POINTS_PER_SIDE), userAsked, keepSea, ConditionsClient.MAP_PAST_HOURS, onProgress
                    )

                override fun backupForecast(south: Double, west: Double, north: Double, east: Double, days: Int): ForecastGrid =
                    client.backupForecast(
                        grid(south, west, north, east, MAX_POINTS_PER_SIDE), days, grid(south, west, north, east, MAX_WIND_POINTS_PER_SIDE),
                        pastHours = ConditionsClient.MAP_PAST_HOURS
                    )
                override fun satellite(kind: SatelliteKind, south: Double, west: Double, north: Double, east: Double, depthM: Int) =
                    client.satellite(kind, south, west, north, east, depthM)
                override fun seaAt(points: List<Pair<Double, Double>>) = client.seaAt(points)
                override fun latestRuns() = client.latestRuns(windModelHere())
                override fun coastline(south: Double, west: Double, north: Double, east: Double) {
                    if (coastline.fetch(south, west, north, east) > 0) throw java.io.IOException("some coastline tiles didn't come")
                }
                override fun windOutlook(south: Double, west: Double, north: Double, east: Double, fromMillis: Long, toMillis: Long, userAsked: Boolean) =
                    client.windOutlook(grid(south, west, north, east, WindOutlook.POINTS_PER_SIDE), fromMillis, toMillis, userAsked)
            },
            kv = object : WeatherKeyValues {
                // Read directly: asked on every GPS fix. (A value saved as another type by an old version: the slow way.)
                override fun get(key: String): String? =
                    runCatching { preferences.getString(key, null) }.getOrElse { preferences.all[key]?.toString() }
                override fun put(key: String, value: String?) {
                    preferences.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
                }
            },
            settings = { WeatherSettings(days, withSatellite, belowDepthM, keepUpdated, eddyForecast, windOutlook, currentsMeet = meetMode != MeetMode.OFF) },
            clock = System::currentTimeMillis,
            online = ::online,
            scope = scope,
            io = downloads,
            parallel = Dispatchers.IO,
            timer = { delayMs, run ->
                val r = Runnable(run)
                // Nothing waits once the screen is gone: a waiting timer would hold on to it.
                if (!released) ticker.postDelayed(r, delayMs)
                ({ ticker.removeCallbacks(r) })
            },
            events = object : WeatherEvents {
                override fun saved(area: ConditionsArea, isSpot: Boolean) = onSaved(area, isSpot)
                override fun stateChanged(state: WeatherState) {
                    updateBox()
                    refreshDialog()
                }
                override fun finished(area: ConditionsArea?, problems: List<String>, userAsked: Boolean, note: String?, alreadyLatest: Boolean) =
                    onFinished(area, problems, userAsked, note, alreadyLatest)
                override fun coastlineReady() {
                    boatReadingCache = null
                    maskCache = null
                    areaSea = null
                    flowGridKey = null
                    lastPictureKey = null
                    if (shown) redraw()
                }
            }
        )
    }
    /**
     * The wind model the service uses where the spot is, asked once for each stretch of water (and
     * again after a week): so the right model's new runs are watched for. Null when not known.
     * On the download thread.
     */
    private fun windModelHere(): String? {
        val at = engine.spotArea?.let { (it.south + it.north) / 2 to (it.west + it.east) / 2 } ?: gpsFix ?: return null
        val place = String.format(Locale.US, "%.0f,%.0f", at.first / 2, at.second / 2)
        val saved = preferences.getString(KEY_WIND_MODEL, null)?.split('|')
        if (saved != null && saved.size == 3 && saved[0] == place && System.currentTimeMillis() - (saved[2].toLongOrNull() ?: 0L) in 0 until WIND_MODEL_KEEP_MS) {
            return saved[1].ifEmpty { null }
        }
        val model = runCatching { client.windModelAt(at.first, at.second) }.getOrElse { return saved?.getOrNull(1)?.ifEmpty { null } }
        preferences.edit().putString(KEY_WIND_MODEL, "$place|${model.orEmpty()}|${System.currentTimeMillis()}").apply()
        DiagnosticLog.log(TAG, "the wind here comes from ${model ?: "a model that isn't one of the usual three"}: its new runs are watched for")
        return model
    }

    private val palette = AppTheme.palette

    private var shown = preferences.getBoolean(KEY_SHOWN, false)
    private var areaId: String? = preferences.getString(KEY_AREA, null)
    private var colour = runCatching { ColourChoice.valueOf(preferences.getString(KEY_COLOUR, null)!!) }.getOrNull()
        ?.takeIf { it != ColourChoice.NONE } ?: ColourChoice.CURRENT
    /** What's drawn over the colours: the lines that go with them (wind lines on wind, the current under the rest), others, or none. */
    private var over = OverChoice.of(preferences.getString(KEY_OVER, null))

    /** The flow lines' choice for the colours shown ([OverChoice.flow]). */
    private val flow: ArrowChoice get() = over.flow(colour)
    private var opacity = preferences.getFloat(KEY_OPACITY, 0.65f).coerceIn(0f, 1f)
    private var days = preferences.getInt(KEY_DAYS, DEFAULT_DAYS).coerceIn(1, ConditionsClient.MAX_DAYS)
    private var withSatellite = preferences.getBoolean(KEY_SATELLITE, true)
    /** How far down "temperature below the surface" is downloaded for, in metres. */
    private var belowDepthM = preferences.getInt(KEY_BELOW_DEPTH, ConditionsArea.DEFAULT_BELOW_DEPTH_M)
    /** A range for the temperature colours, in °C; null stretches them to the area. */
    private var temperatureRange: Pair<Double, Double>? = preferences.getString(KEY_TEMP_RANGE, null)?.split(',')
        ?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 2 && it[0] < it[1] }?.let { it[0] to it[1] }
    /** Temperature lines: 0 off, -1 automatic, else the step in the user's degrees. */
    private var contourStep: Double = preferences.getFloat(KEY_CONTOUR_STEP, -1f).toDouble()
    /** A temperature band to chase, in °C: shown bright, the rest dimmed; null for none. */
    private var targetBand: Pair<Double, Double>? = preferences.getString(KEY_BAND, null)?.split(',')
        ?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 2 && it[0] < it[1] }?.let { it[0] to it[1] }
    private var eddyMode = runCatching { EddyMode.valueOf(preferences.getString(KEY_EDDIES, null)!!) }.getOrDefault(EddyMode.WITH_SEA_LEVEL)
    private var frontMode = FrontMode.of(preferences.getString(KEY_FRONTS, null))
    /** Where the eddies are expected to move over the next week, from the ocean model ([EddyForecast]). */
    private var eddyForecast = preferences.getBoolean(KEY_EDDY_FORECAST, false)
    /** The wind past the forecast's days, every 3 hours to about 16 days ahead ([WindOutlook]). */
    private var windOutlook = preferences.getBoolean(KEY_WIND_OUTLOOK, false)
    /** The map's lines include eddy forecast paths: the model's credit is shown. */
    private var eddyPathsShown = false
    /** Lines where the surface currents meet ([Convergence]), and those worked out lately. */
    private var meetMode = MeetMode.of(preferences.getString(KEY_MEET, null))
    private val meetLines = MeetLines()
    /** The map's lines include ones from the ocean model's currents: its credit is shown. */
    private var meetModelShown = false
    private var directionStyle = runCatching { DirectionStyle.valueOf(preferences.getString(KEY_STYLE, null)!!) }.getOrDefault(DirectionStyle.FLOW)
    private var boxShown = preferences.getBoolean(KEY_BOX, true)
    /** Sea temperature, current and wind over the marks on screen. */
    private var markReadings = preferences.getBoolean(KEY_MARK_READINGS, true)

    // The spot: where the box reads conditions, and what is kept downloaded.
    private var followGps = preferences.getBoolean(KEY_SPOT_GPS, true)
    private var fixedSpot: Pair<Double, Double>? = preferences.getString(KEY_SPOT, null)?.split(',')
        ?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 2 }?.let { it[0] to it[1] }
    /** The latest GPS position: this run's, or the one remembered from last time until there's a fix. */
    private var gpsFix: Pair<Double, Double>? = preferences.getString(KEY_LAST_FIX, null)?.split(',')
        ?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 2 }?.let { it[0] to it[1] }
    private var fixSavedAt = 0L
    /** Hours between automatic updates of the spot's download; 0 = only when asked. */
    private var autoHours = preferences.getInt(KEY_AUTO_HOURS, if (preferences.getBoolean(KEY_AUTO, true)) 6 else 0)
    private val keepUpdated: Boolean get() = autoHours > 0
    private var boxOpen = preferences.getBoolean(KEY_BOX_OPEN, false)
    private var onlineAt = 0L
    private var onlineNow = true
    private var picking = false
    /** The map's parent, for the alert place picker. */
    private var boundRoot: ViewGroup? = null
    /** The area kept around the spot, when there is one (the engine keeps it). */
    private val spotArea: ConditionsArea? get() = engine.spotArea

    /** Stepping through the forecast by itself, at 1x, 2x or 4x ([TimeLine.delayMillis]). */
    private var playing = false
    private var playSpeed = TimeLine.speedOf(preferences.getInt(KEY_PLAY_SPEED, 1))
    /** Steps put off while the last picture is still drawing. */
    private var playWaits = 0
    private val play = object : Runnable {
        override fun run() {
            if (!playing) return
            // The last hour's picture still drawing: a moment more for it, so a faster speed still
            // shows each hour; then on regardless (the next one cancels it).
            if (drawJob?.isActive == true && playWaits < PLAY_MAX_WAITS) {
                playWaits++
                ticker.postDelayed(this, PLAY_WAIT_MS)
                return
            }
            playWaits = 0
            area?.let { a -> timeLine(a).playStep() }?.let { pickTime(it) }
            ticker.postDelayed(this, TimeLine.delayMillis(playSpeed))
        }
    }

    /** Following the clock, or a time picked on the slider. */
    private var live = true
    private var pickedMillis = 0L
    private val timeMillis: Long get() = if (live) System.currentTimeMillis() else pickedMillis

    private var area: ConditionsArea? = null
    private var drawJob: Job? = null
    /** A download is under way (the engine's). */
    private val downloading: Boolean get() = engine.busy
    /** What's downloading now, or why a download waits (the free limit, a retry), for the settings sheet. */
    private val status: String? get() = when (val st = engine.state) {
        is WeatherState.Working -> st.what
        is WeatherState.Waiting -> st.reason.replaceFirstChar { it.uppercase() }
        else -> null
    }
    private var dialog: Dialog? = null
    private var dialogBody: LinearLayout? = null
    private var cameraListening = false

    /** The last picture drawn, kept to put back after a style change; and what it was drawn from. */
    private var lastBitmap: Bitmap? = null
    private var lastQuad: LatLngQuad? = null
    /** What the last picture covers (south, west, north, east): the whole area, or the part on screen. */
    private var lastRegion: DoubleArray? = null
    /** Where the sea ends, to cut the picture at the shore. */
    private val coastline = Coastline(activity)
    /** The last coastline mask, by region and size: it doesn't change with the time shown. */
    private var maskCache: Pair<String, Bitmap?>? = null
    private var coastFetching = false
    private var coastTriedAt = 0L
    /**
     * The user has asked for sea conditions this run (a download, or the layer turned on): only
     * then is the detailed coastline fetched for a picture. OpenFreeMap allows downloads the user
     * starts, not ones the app makes by itself; meanwhile the built-in outline cuts the shore.
     */
    private var coastAsked = false
    private var lastPictureKey: String? = null
    /** What the drawing under way is of. */
    private var drawingKey: String? = null
    private var drawingArrows: ArrowChoice? = null
    private var drawingContours: String? = null
    /** The time step the drawing under way is for: a satellite picture's key has no time, its forecast lines do. */
    private var drawingStep: Long? = null
    private var contourCache: Pair<String, String>? = null
    /** The lines now on the map, so an unchanged set isn't sent again each forecast step. */
    private var shownContours: String? = null

    /** The arrows' GeoJSON on the map (null when not known): not given to the map again unchanged. */
    private var shownArrows: String? = null

    /** The readings at marks on the map (null when not known), likewise; and their own update when the picture isn't drawn. */
    private var shownMarks: String? = null
    private var marksJob: Job? = null
    /** Counts each look at the marks, so a slower, older one never replaces a newer one's lines. */
    private var marksAsked = 0
    private val marksRefresh = Runnable { refreshMarkLabels() }
    /**
     * The marks on screen as last asked of the map. A step of the time bar or of play redraws
     * but doesn't change them: asking the map again each time (a search of the whole screen per
     * layer, on the main thread) made play and dragging stutter where there are many wrecks.
     */
    private val markQuery = ReusedQuery<MarkQuery?>(MARK_QUERY_REUSE_MS) { android.os.SystemClock.uptimeMillis() }

    /** When the box was last filled during a move (uptime), see [BOX_MOVE_MS]. */
    private var boxMovedAt = 0L
    private var drawingStyle: DirectionStyle? = null
    private var scaleCache: Pair<String, ColourScale>? = null

    private val ticker = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            if (released) return
            if (shown && live) redraw() else updateBox()
            engine.checkRun()
            engine.setSpot(spotTarget())
            area?.let { engine.keepFresh(it) }
            keepHourly()
            ticker.postDelayed(this, TICK_MS)
        }
    }

    // Views ------------------------------------------------------------------------

    private val title = TextView(activity).apply {
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(palette.primaryText)
        // The name, the time, then what is drawn over it (fronts, where currents meet): room for all of it.
        maxLines = 4
    }
    private val legendBar = View(activity)
    private val legendLow = legendLabel(Gravity.START)
    private val legendMid = legendLabel(Gravity.CENTER)
    private val legendHigh = legendLabel(Gravity.END)
    private val legend = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        contentDescription = "Colour key: tap for the map key"
        setOnClickListener { callbacks.showMapKey() }
        addView(legendBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, activity.dp(8)).apply { topMargin = activity.dp(4) })
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(legendLow, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(legendMid, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(legendHigh, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        })
    }
    private val slider = SeekBar(activity).apply {
        progressTintList = ColorStateList.valueOf(palette.accent)
        thumbTintList = ColorStateList.valueOf(palette.accent)
        contentDescription = "Forecast time"
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val times = timeLine(area ?: return).times
                if (times.isEmpty()) return
                setPlaying(false)
                pickTime(times[progress.coerceIn(0, times.size - 1)])
            }

            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
    }
    private val nowButton = smallButton("Now") {
        setPlaying(false)
        live = true
        redraw()
        notifyBarTime()
    }
    private val playButton = smallButton(PLAY) { setPlaying(!playing) }.apply {
        contentDescription = "Play the forecast"
        // Wide enough for "Pause" too, so the slider doesn't jump.
        minWidth = activity.dp(66)
        minimumWidth = activity.dp(66)
    }
    /** An hour earlier; while playing, the play speed (1x, 2x, 4x in turn). */
    private val backButton = smallButton(BACK) {
        if (playing) {
            playSpeed = TimeLine.nextSpeed(playSpeed)
            preferences.edit().putInt(KEY_PLAY_SPEED, playSpeed).apply()
            showBackButton()
        } else {
            step(-1)
        }
    }.apply { contentDescription = "An hour earlier" }
    /** Under the slider: the hours gone, now, the days and the satellite pictures' days. */
    private val timeMarks = TimeMarksView(activity, slider, palette.accent, palette.secondaryText) { marks ->
        callbacks.toast(marks.joinToString("\n") { "${it.satellite?.label ?: "Satellite"}: satellite of ${it.label}" })
    }
    private val timeRow = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(playButton)
        addView(backButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = activity.dp(4) })
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(slider, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(timeMarks, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, activity.dp(10)))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(smallButton("▶") { step(1) }.apply { contentDescription = "An hour later" })
        addView(nowButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, activity.dp(38)).apply { marginStart = activity.dp(4) })
    }

    /** Says when what's shown is old saved data. */
    private val cardWarning = warningText()

    /** The card at the bottom while conditions are shown: what and when, the colour key, and the time slider. */
    private val card = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = activity.roundedBackground(0xEE111827.toInt(), palette.border, 14)
        setPadding(activity.dp(12), activity.dp(8), activity.dp(8), activity.dp(6))
        elevation = activity.dp(5).toFloat()
        visibility = View.GONE
        isClickable = true
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(smallButton("i") { callbacks.aboutLayer(colour, colour.satellite?.let { area?.satellites?.get(it) }) }.apply { contentDescription = "About this sea map" })
            addView(smallButton("⚙") { show() }.apply { contentDescription = "Sea conditions settings" })
            addView(smallButton("✕") { setShown(false) }.apply { contentDescription = "Hide sea conditions" })
        }
        addView(head)
        addView(cardWarning)
        addView(legend)
        addView(timeRow)
    }

    /**
     * The box under the tide chip: wind, waves and current at the spot, or
     * everything at the crosshair while the map layer is on. Tap for settings.
     */
    private val boxTitle = TextView(activity).apply {
        textSize = 11f
        setTextColor(palette.secondaryText)
    }
    private val boxWarning = warningText()
    /** Who the box's values come from, next to them (Open-Meteo asks for a link there). */
    private val boxSource = TextView(activity).apply {
        textSize = 10f
        setTextColor(palette.secondaryText)
        setPadding(0, activity.dp(2), 0, 0)
        visibility = View.GONE
        setOnClickListener { runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://open-meteo.com/"))) } }
    }
    /** Green: the latest forecast. Amber: updating. Red: out of date (tap to update). */
    private val boxDot = View(activity).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(FRESH_COLOUR) }
        visibility = View.GONE
        setOnClickListener { freshnessTapped() }
    }
    /** The area the box's dot is about. */
    private var dotArea: ConditionsArea? = null
    /** Opens the box to everything, or closes it to the wind only. */
    private val boxToggle = TextView(activity).apply {
        textSize = 16f
        setTextColor(palette.primaryText)
        setPadding(activity.dp(12), 0, 0, 0)
        minWidth = activity.dp(36)
        gravity = Gravity.CENTER
        text = if (boxOpen) OPEN_MARK else CLOSED_MARK
        contentDescription = if (boxOpen) "Show less" else "Show waves, swell, current and sea"
        setOnClickListener {
            boxOpen = !boxOpen
            preferences.edit().putBoolean(KEY_BOX_OPEN, boxOpen).apply()
            text = if (boxOpen) OPEN_MARK else CLOSED_MARK
            contentDescription = if (boxOpen) "Show less" else "Show waves, swell, current and sea"
            updateBox()
        }
    }
    private val boxRows = List(BOX_ROWS) { BoxRow() }
    private val box = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = activity.roundedBackground(0xE6111827.toInt(), palette.border, 14)
        setPadding(activity.dp(10), activity.dp(6), activity.dp(10), activity.dp(7))
        elevation = activity.dp(4).toFloat()
        visibility = View.GONE
        contentDescription = "Sea conditions — open the settings"
        setOnClickListener { show() }
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // A small dot with a bigger touch area round it.
            addView(android.widget.FrameLayout(activity).apply {
                setPadding(0, activity.dp(4), activity.dp(7), activity.dp(4))
                addView(boxDot, android.widget.FrameLayout.LayoutParams(activity.dp(9), activity.dp(9), Gravity.CENTER))
                setOnClickListener { freshnessTapped() }
            })
            addView(boxTitle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(boxToggle)
        })
        boxRows.forEach { addView(it.view) }
        addView(boxWarning)
        addView(boxSource)
    }

    /** The box's size, for keeping the map's compass clear of it. */
    val boxView: View get() = box

    /** The card along the bottom while sea conditions are shown, for keeping the chart's scale bar above it. */
    val cardView: View get() = card

    /**
     * One line of the box. Tapping it shows that on the map (or hides it, when it's already showing);
     * a long press puts its lines over the colours instead ([putOver]).
     */
    private inner class BoxRow {
        var layer: ColourChoice? = null
        /** Which line it is ("Wind", "Sea", "Tide"...). */
        var name: String? = null
        /** The area the line's values came from: tapping shows that one. */
        var from: ConditionsArea? = null
        val arrow = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val text = TextView(activity).apply {
            textSize = 13f
            setTextColor(palette.primaryText)
        }
        val view = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(4), activity.dp(3), activity.dp(6), activity.dp(3))
            minimumHeight = activity.dp(30)
            isClickable = true
            addView(arrow, LinearLayout.LayoutParams(activity.dp(18), activity.dp(18)).apply { marginEnd = activity.dp(6) })
            addView(text)
            setOnClickListener { layer?.let { toggleLayer(boxStep(it, from), from) } }
            setOnLongClickListener { name?.let { putOver(it, from) } ?: false }
        }

        /** [value] with "1 of 2" after it, smaller, while this line's map is one of several. */
        fun showText(value: String, step: String?) {
            if (step == null) {
                text.text = value
                return
            }
            val tag = "  $step"
            text.text = android.text.SpannableString(value + tag).apply {
                val start = value.length
                setSpan(android.text.style.RelativeSizeSpan(0.8f), start, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(android.text.style.ForegroundColorSpan(palette.secondaryText), start, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }

        /** [on]: the colours' own line; [over]: the line of what's drawn over them, outlined only. */
        fun highlight(on: Boolean, over: Boolean = false) {
            view.background = when {
                on -> activity.roundedBackground(0x3319C6B3, palette.accent, 8)
                over -> activity.roundedBackground(0x00000000, palette.accent, 8)
                else -> null
            }
            text.setTextColor(if (on) palette.accent else palette.primaryText)
        }

        /** What the picture shows: the arrow, or a sun or moon by its [SkyIcon.key]. */
        private var iconKey: String? = null

        fun showIcon(icon: SkyIcon?) {
            val key = icon?.key ?: ARROW_ICON
            if (key == iconKey) return
            iconKey = key
            if (icon == null) arrow.setImageBitmap(arrowImage) else arrow.setImageDrawable(icon.drawable(activity.dp(18)))
        }
    }

    private val arrowImage: Bitmap by lazy { arrowBitmap() }

    /**
     * The box's line was tapped: show that on the map, from the area [from]
     * the box was reading (the spot's, usually); or hide it if it's showing.
     */
    private fun toggleLayer(layer: ColourChoice, from: ConditionsArea? = null) {
        if (shown && colour == layer && (from == null || from.id == area?.id)) {
            setShown(false)
            return
        }
        colour = layer
        preferences.edit().putString(KEY_COLOUR, colour.name).apply()
        lastPictureKey = null
        if (from != null && from.id != area?.id) {
            area = from
            areaId = from.id
            preferences.edit().putString(KEY_AREA, from.id).apply()
            scaleCache = null
            callbacks.creditsChanged()
        }
        if (area == null) area = spotArea
        if (!shown) setShown(true) else redraw()
        keepHourly()
        refreshDialog()
    }

    /** The hourly satellite passes, while their map shows: the engine fetches them at most once an hour ([HourlySeaTemp]). */
    private fun keepHourly() {
        if (shown && colour == ColourChoice.SEA_TEMP_HOURLY) area?.let { engine.keepHourly(it) }
    }

    /**
     * A long press on the box line [row]: its lines go over the colours ([OverChoice.ofRow]), or
     * back to the matching lines when they're there already. Shows the layer when it's off.
     * False (nothing done) for a line with nothing to put over the colours.
     */
    private fun putOver(row: String, from: ConditionsArea?): Boolean {
        val a = from ?: area ?: spotArea
        val picked = OverChoice.ofRow(row, a?.satellites?.containsKey(SatelliteKind.SEA_TEMP) == true)
        if (picked == null) {
            // The sun, moon and tide lines aren't maps: a long press is just a press there.
            if (row in setOf("Sun", "Moon", "Tide")) return false
            callbacks.toast("Only current, wind, waves, swell and satellite sea temperature go over the colours")
            return true
        }
        setOver(if (over == picked && shown) OverChoice.MATCHING else picked)
        // Moving lines picked while the direction is off: on, as moving lines.
        if (over.flow(colour) != ArrowChoice.NONE && directionStyle == DirectionStyle.NONE) {
            directionStyle = DirectionStyle.FLOW
            preferences.edit().putString(KEY_STYLE, directionStyle.name).apply()
        }
        callbacks.toast("Over the colours: ${over.label.lowercase(Locale.US)}")
        // As a tap does: the area the line was read from is the one shown (not one shown earlier elsewhere).
        if (from != null && from.id != area?.id) {
            area = from
            areaId = from.id
            preferences.edit().putString(KEY_AREA, from.id).apply()
            scaleCache = null
            callbacks.creditsChanged()
        }
        if (area == null) area = a
        if (!shown) setShown(true) else redraw()
        refreshDialog()
        return true
    }

    /** The settings line for [over]. */
    private fun overLabel(): String = when (over) {
        OverChoice.MATCHING -> "Matching lines: wind on wind, waves on waves, the current under the rest"
        OverChoice.TEMP_LINES -> "Satellite temperature lines on every map"
        OverChoice.NONE -> "Nothing"
        else -> "${over.label} on every map"
    }

    /** What's drawn over the colours, saved. */
    private fun setOver(value: OverChoice) {
        over = value
        preferences.edit().putString(KEY_OVER, over.name).apply()
    }

    /**
     * What a tap on a box line shows: its [layer], or while the line's map shows, the next of
     * its maps ([BoxCycle]: the Sea line's sea temperature then chlorophyll, the Water line's
     * sea level, water clarity, salinity). After the last, what already shows: [toggleLayer]
     * then hides it.
     */
    private fun boxStep(layer: ColourChoice, from: ConditionsArea?): ColourChoice {
        val a = from ?: area ?: return layer
        val sameArea = from == null || from.id == area?.id
        val row = rowNameOf(layer) ?: return layer
        if (!shown || !sameArea || rowNameOf(colour) != row) return layer
        return BoxCycle.next(rowCycle(row, a), colour) ?: colour
    }

    /** The maps [row] steps through for [a]. */
    private fun rowCycle(row: String, a: ConditionsArea): List<ColourChoice> =
        BoxCycle.of(row, a.satellites.keys, a.forecast?.has(ForecastField.SEA_TEMP) == true)

    /** The flow lines, drawn over the map and under everything else. */
    private val flowLines = FlowLinesView(activity, mapHolder)

    // Setup ------------------------------------------------------------------------

    private var topViews: () -> List<View> = { emptyList() }

    /**
     * Adds the flow lines over [mapView], the bottom card, and the values box
     * under the lowest of [topViews] on the right; [bottomViews] are kept clear of.
     */
    fun bind(root: ViewGroup, mapView: View, topViews: () -> List<View>, bottomViews: List<View>) {
        this.topViews = topViews
        boundRoot = root
        // Every change of the camera, however it came about: a mouse wheel moves the map with no
        // gesture, so nothing says it has come to rest. A moment after the last change counts as that.
        (mapView as? org.maplibre.android.maps.MapView)?.addOnCameraDidChangeListener {
            markQuery.forget()
            ticker.removeCallbacks(cameraSettled)
            ticker.postDelayed(cameraSettled, CAMERA_SETTLE_MS)
        }
        root.addView(flowLines, root.indexOfChild(mapView) + 1, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        flowLines.visibility = View.GONE
        root.addView(card, CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM
            marginStart = activity.dp(8)
            marginEnd = activity.dp(8)
            bottomMargin = activity.dp(CARD_BOTTOM_DP)
        })
        root.addView(box, CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.END
            marginEnd = activity.dp(10)
        })
        root.addView(pickBanner, CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP
            marginStart = activity.dp(8)
            marginEnd = activity.dp(8)
        })
        boxRows.forEach { it.showIcon(null) }
        // Beside a side rail (phone on its side) the box, banner and card move in past it.
        val frame = au.opendepth.app.ui.ChartFrame.of(root)
        frame?.clearSides(card, activity.dp(8), activity.dp(8))
        frame?.clearSides(box, 0, activity.dp(10))
        frame?.clearSides(pickBanner, activity.dp(8), activity.dp(8))
        // Sit above the route, measure or hint card when one is up, rather than behind it.
        root.viewTreeObserver.addOnGlobalLayoutListener {
            val rootHeight = root.height
            if (rootHeight == 0) return@addOnGlobalLayoutListener
            // The box sits just under the tide chip (or the top bar, or the navigation display); beside a
            // side rail only what shares its width counts, and never higher than the status bar's foot.
            val gap = activity.dp(6)
            val boxTop = frame?.below(box, this.topViews(), gap)
                ?: ((this.topViews().filter { it.visibility == View.VISIBLE }.maxOfOrNull { it.bottom } ?: 0) + gap)
            val bannerTop = frame?.below(pickBanner, this.topViews(), gap) ?: boxTop
            (box.layoutParams as ViewGroup.MarginLayoutParams).let { if (it.topMargin != boxTop) { it.topMargin = boxTop; box.requestLayout() } }
            (pickBanner.layoutParams as ViewGroup.MarginLayoutParams).let { if (it.topMargin != bannerTop) { it.topMargin = bannerTop; pickBanner.requestLayout() } }
            val clear = bottomViews.filter { it.visibility == View.VISIBLE && it.height > 0 }
                .maxOfOrNull { rootHeight - it.top } ?: 0
            val lift = max(activity.dp(CARD_BOTTOM_DP), clear + activity.dp(6))
            val params = card.layoutParams as ViewGroup.MarginLayoutParams
            if (params.bottomMargin != lift) {
                params.bottomMargin = lift
                card.requestLayout()
            }
        }
        scope.launch {
            val started = System.nanoTime()
            val (picked, spot) = withContext(work) { pickArea() to store.load(SPOT_ID) }
            DiagnosticLog.log(TAG, "saved areas read in ${(System.nanoTime() - started) / 1_000_000} ms")
            area = picked ?: spot
            engine.start(spot)
            // Last time's picture straight away; the fresh one replaces it when drawn.
            val choice = colour
            if (shown && picked != null && lastBitmap == null) {
                withContext(work) { loadPreview(picked, choice) }?.let { showPicture(picked, it, "preview") }
            }
            if (shown) redraw() else updateBox()
            callbacks.creditsChanged()
            removeOldAreas()
            // Let the chart and its layers load first; the update can wait a moment.
            delay(STARTUP_DOWNLOAD_DELAY_MS)
            startupDone = true
            engine.setSpot(spotTarget())
            engine.checkRun(force = true)
        }
    }

    /**
     * What the sea is doing at a point now, as the values box words it, for
     * a waypoint photo's record. The sun and moon are always there; the rest
     * when a downloaded area covers the point.
     */
    fun snapshot(lat: Double, lng: Double, now: Long = System.currentTimeMillis(), withSatellite: Boolean = true): List<String> {
        val format = NavFormat(units())
        val a = listOfNotNull(area, spotArea).firstOrNull { it.contains(lat, lng) }
        var list = if (a != null) values(a, lat, lng, now, format, outlook = shownOutlook(a)) else skyValues(lat, lng, now)
        // The satellite layers are of today: not for an older photo.
        if (!withSatellite) list = list.filter { it.row !in SATELLITE_ROWS }
        return list.map { it.spoken }
    }

    /** Read only, for the drift planner: the saved area (on show, or round the spot) covering a point, or null. */
    fun areaCovering(lat: Double, lng: Double): ConditionsArea? = listOfNotNull(area, spotArea).firstOrNull { it.contains(lat, lng) }

    /**
     * Read only: the sea at a point and time, as the values box reads it, from the saved area
     * covering the point; null when none does. Off the main thread: the coastline there may be
     * read from the phone's storage the first time.
     */
    fun readingsAt(lat: Double, lng: Double, time: Long): SeaReading? {
        val a = areaCovering(lat, lng) ?: return null
        return SeaReadings.at(a, lat, lng, time, coastline.isSea(lat, lng))
    }

    /**
     * The sea and tide graph at a place (a waypoint's "Sea and tide here"), reading the saved
     * areas and coastline here; [tides] gives the tides at a place. Nothing is downloaded.
     */
    fun pointForecastPanel(tides: suspend (Double, Double) -> au.opendepth.app.nav.RouteTides): PointForecastPanel =
        PointForecastPanel(activity, panels, preferences, units, scope, object : PointForecastPanel.Source {
            override fun areaAt(lat: Double, lng: Double) = areaCovering(lat, lng)
            override fun seaAt(lat: Double, lng: Double) = coastline.isSea(lat, lng)
            override suspend fun tidesAt(lat: Double, lng: Double) = tides(lat, lng)
            override fun openConditions() = show()
        })

    /**
     * Waypoints were added, moved or removed, or the wrecks or artificial reefs turned on or off:
     * the readings at marks are looked at again. The map draws a layer just turned on a moment
     * later (the first time, once its file is read), so they are looked at once more after that.
     */
    fun marksChanged() {
        if (released) return
        markQuery.forget()
        ticker.removeCallbacks(marksRefresh)
        ticker.postDelayed(marksRefresh, MARKS_CHANGED_MS)
        ticker.postDelayed(marksRefresh, MARKS_CHANGED_LATE_MS)
    }

    /** Read only, for the plotter export: the area on show, what its colours show, and the lines drawn over it (GeoJSON); null when hidden. */
    fun shownForExport(): Triple<ConditionsArea, ColourChoice, String?>? = area?.takeIf { shown }?.let { Triple(it, colour, shownContours) }

    /** A GPS fix: the spot follows it when set to. */
    fun onLocation(lat: Double, lng: Double) {
        gpsFix = lat to lng
        // Remembered now and then, not on every fix.
        val now = System.currentTimeMillis()
        if (now - fixSavedAt > FIX_SAVE_MS) {
            fixSavedAt = now
            preferences.edit().putString(KEY_LAST_FIX, String.format(Locale.US, "%.5f,%.5f", lat, lng)).apply()
        }
        if (!followGps) return
        updateBox()
        if (startupDone) engine.setSpot(spotTarget())
    }

    /**
     * The network says it has working internet. Android says so on every
     * small change (signal, network type), not just when it comes back, so
     * only a return from offline (seen by [online]) checks straight away.
     */
    fun onConnectivityRestored() {
        // Said on every change of network too: a server whose name didn't look up a moment ago
        // (no signal) is asked again at the next update, whether or not offline was seen.
        client.connectionBack()
        if (!wasOffline) return
        wasOffline = false
        onlineAt = 0L
        DiagnosticLog.log(TAG, "back online: checking for updates")
        engine.onOnline()
        updateBox()
    }

    /** The offline test went on: the next look at the connection asks again rather than trusting the last answer. */
    fun onConnectivityLost() {
        onlineAt = 0L
        updateBox()
    }

    /** The saved sea conditions areas, for the offline test's outlines. Reads the files the first time: off the main thread. */
    suspend fun savedAreas(): List<ConditionsStore.Summary> = withContext(Dispatchers.IO) { store.summaries() }

    /** Seen offline since the last check; cleared when back online. */
    private var wasOffline = false

    /** The saved data has been read and the start-up check done. */
    private var startupDone = false

    fun onResume() {
        if (released) return
        ticker.removeCallbacks(tick)
        ticker.postDelayed(tick, TICK_MS)
        if (shown) redraw() else updateBox()
        // Back to the app after a while: is there a newer forecast? (At start-up
        // the saved data is still being read: the start-up check comes after.)
        if (startupDone) {
            engine.checkRun()
            engine.setSpot(spotTarget())
            // The alert's check may have saved a forecast while the app was away.
            scope.launch {
                withContext(work) {
                    store.forget(ConditionsAlerts.AREA_PREFIX)
                    store.summaries()
                }
                showNewestHere()
            }
        }
    }

    fun onPause() {
        pendingPreview?.let { (key, bitmap) -> writePreview(key, bitmap) }
        pendingPreview = null
        ticker.removeCallbacks(tick)
        setPlaying(false)
        // No drawing while the app is in the background.
        stopFlowLines()
    }

    /** Units changed in Settings: the box and the card show their values again in the new ones. */
    fun unitsChanged() {
        val a = area
        if (shown && a != null) refreshCard(a)
        updateBox()
        // The temperature lines' labels and steps follow the unit.
        if (shown) redraw()
    }

    /** Set once the screen is gone, so nothing restarts the timer afterwards. */
    private var released = false

    fun release() {
        released = true
        work.close()
        downloads.close()
        // Everything waiting on this screen's timer, the download engine's retries and holds too:
        // those can wait hours, and would keep the closed screen in memory all that time.
        ticker.removeCallbacksAndMessages(null)
        drawJob?.cancel()
        marksJob?.cancel()
    }

    /** The style was rebuilt: everything custom is gone, so put the layers back. */
    fun onStyleInstalled() {
        listenToCamera()
        val style = mapHolder.style ?: return
        runCatching {
            if (style.getImage(ARROW_IMAGE) == null) style.addImage(ARROW_IMAGE, arrowBitmap())
            if (style.getSource(ARROW_SOURCE) == null) style.addSource(GeoJsonSource(ARROW_SOURCE, MapLayerIds.EMPTY_GEOJSON))
            if (style.getLayer(ARROW_LAYER) == null) {
                style.addLayerAbove(
                    SymbolLayer(ARROW_LAYER, ARROW_SOURCE).withProperties(
                        PropertyFactory.iconImage(ARROW_IMAGE),
                        PropertyFactory.iconRotate(Expression.get("rot")),
                        PropertyFactory.iconSize(Expression.get("size")),
                        PropertyFactory.iconAllowOverlap(true),
                        PropertyFactory.iconIgnorePlacement(true),
                        PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                        PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                        PropertyFactory.iconOpacity(arrowOpacity())
                    ),
                    MapLayerIds.OVERLAY_ANCHOR
                )
            }
        }.onFailure { DiagnosticLog.logError(TAG, "installing arrow layer FAILED", it) }
        installContourLayers(style)
        installMarkLabels(style)
        markQuery.forget()
        // A new style starts with an empty source.
        shownContours = null
        shownArrows = null
        shownMarks = null
        // A new style has none of the layers: put the picture back (drawn
        // before, or saved last time) rather than drawing it again.
        val a = area
        val bitmap = lastBitmap
        if (shown && a != null && bitmap != null) showPicture(a, bitmap, lastPictureKey ?: "", lastRegion)
        if (shown) redraw() else clearMap()
        // The wrecks' and reefs' layers go on the new style after this and are drawn a moment
        // later: their readings are looked at again then, not left off until the map moves.
        if (shown) marksChanged()
    }

    /** The map has stopped moving: the box, the newest data here, and the picture for what's on screen now. */
    private val cameraSettled = Runnable {
        updateBox()
        showNewestHere()
        // Zoomed in or out, or moved on: a new picture (with the readings at marks), or just the marks now on screen.
        val a = area
        if (shown && a != null && coastAsked && !coastline.covers(a.south, a.west, a.north, a.east)) scope.launch { fetchCoastline(a) }
        if (shown && a != null && lastRegion?.let { regionKey(it) } != regionKey(pictureRegion(a))) redraw() else refreshMarkLabels()
    }

    private fun listenToCamera() {
        if (cameraListening) return
        val map = mapHolder.map ?: return
        cameraListening = true
        // Moving the map by hand with the sea on show asks for what is on it, the sharp shore included:
        // without this, a new place kept the rough built-in outline until something was tapped.
        map.addOnCameraMoveStartedListener { reason ->
            if (shown && reason == org.maplibre.android.maps.MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) coastAsked = true
        }
        map.addOnCameraMoveListener {
            flowLines.cameraMoved()
            markQuery.forget()
            // A move calls this up to 30 times a second; the box keeps up a few times a second, and
            // is filled once more when the map stops (cameraSettled).
            val now = android.os.SystemClock.uptimeMillis()
            if (now - boxMovedAt >= BOX_MOVE_MS) {
                boxMovedAt = now
                updateBox()
            }
        }
        map.addOnCameraIdleListener {
            ticker.removeCallbacks(cameraSettled)
            cameraSettled.run()
        }
    }

    /** The values box's short credit for [a]'s forecast: the main service, or the backup when that was used. */
    private fun boxSourceOf(a: ConditionsArea): String? {
        val f = a.forecast ?: return null
        val names = buildList {
            // The wind outlook is Open-Meteo's, even beside the backup forecast.
            if (WindOutlook.openMeteoShown(f, a.isBackup, shownOutlook(a))) add("Open-Meteo.com (CC BY 4.0)")
            if (a.isBackup) add("NOAA GFS, WaveWatch III (PacIOOS)") else if (a.windFromBackup) add("NOAA GFS (PacIOOS)")
        }
        return "Data: " + names.joinToString(", ")
    }

    /** The credits for whatever is shown, for the attribution line. */
    fun credits(): List<String> {
        val a = area ?: return emptyList()
        if (!shown) return emptyList()
        val sources = buildList {
            val f = a.forecast
            // The main service: all of the forecast, its sea alone under the backup's wind, or under the backup its wind alone (the one with gusts);
            // and the wind outlook, always its own, which may be kept beside a backup forecast.
            if (WindOutlook.openMeteoShown(f, a.isBackup, shownOutlook(a))) add("Open-Meteo (CC BY 4.0): Copernicus Marine, Météo-France, ECMWF, DWD, NOAA")
            // The backup forecast, or its wind standing in for the main one's.
            if (f != null && a.isBackup) add("NOAA GFS and WaveWatch III (PacIOOS)")
            else if (f != null && a.windFromBackup) add("NOAA GFS (PacIOOS)")
            // The satellite maps, each by who made it (Copernicus Marine, NOAA, NASA).
            addAll(SatelliteCredits.of(a.satellites))
            // The ocean model's sea level, while the eddy forecast's paths are on the map.
            // And its currents, while lines worked out from them are (the same model: credited once).
            if ((eddyPathsShown && SatelliteKind.MODEL_SEA_LEVEL in a.satellites) || meetModelShown) add(EDDY_FORECAST_CREDIT)
        }
        return if (sources.isEmpty()) emptyList() else listOf("Sea: " + sources.joinToString(", "))
    }

    private val seaDrapeTiles by lazy { SeaDrapeTiles(coastline) }

    /**
     * The sea layer on the time bar, at the bar's time, as a map for the 3D seabed's Map list
     * (empty when nothing is shown). Only the colours: lines and flow stay on the 2D chart.
     */
    fun terrainDrapes(): List<au.opendepth.app.terrain.TerrainDrape> {
        val a = area ?: return emptyList()
        val choice = colour
        if (!shown || released || choice == ColourChoice.NONE) return emptyList()
        val satellite = choice.satellite?.let { a.satellites[it] }
        if ((choice.satellite != null && satellite == null) || (choice.forecast && a.forecast == null)) return emptyList()
        val time = timeMillis
        val whenText = if (satellite != null && choice == ColourChoice.SEA_TEMP_HOURLY) "passes to " + HourlySeaTemp.passTime(satellite.dateMillis, System.currentTimeMillis())
        else if (satellite != null && !choice.forecast) day(satellite.dateMillis)
        else DisplayTime.format("EEE HH:mm", time, Locale.getDefault()) + zoneTag(time)
        val band = targetBand?.takeIf { choice.isTemperature }?.let { it.first..it.second }
        val reader = seaDrapeTiles.reader(
            a, lazy { scaleFor(a, choice) },
            clipped = lazy { sampler(a, choice, time, clipped = true) },
            plain = lazy { sampler(a, choice, time) }, band = band
        )
        return listOf(ConditionsTiles.drape(a, choice, time, satellite?.dateMillis, whenText, credits().joinToString(" · "), reader))
    }

    // Showing ----------------------------------------------------------------------

    private fun setShown(value: Boolean, byUser: Boolean = true) {
        if (value && byUser) coastAsked = true
        shown = value
        preferences.edit().putBoolean(KEY_SHOWN, value).apply()
        if (value) redraw() else clearMap()
        callbacks.creditsChanged()
        refreshDialog()
    }

    private fun clearMap() {
        drawJob?.cancel()
        marksJob?.cancel()
        setPlaying(false)
        card.visibility = View.GONE
        notifyBarTime()
        stopFlowLines()
        updateBox()
        val style = mapHolder.style ?: return
        runCatching {
            style.getLayer(IMAGE_LAYER)?.let { style.removeLayer(it) }
            style.getSource(IMAGE_SOURCE)?.let { style.removeSource(it) }
            style.getSourceAs<GeoJsonSource>(ARROW_SOURCE)?.setGeoJson(MapLayerIds.EMPTY_GEOJSON)
            style.getSourceAs<GeoJsonSource>(CONTOUR_SOURCE)?.setGeoJson(MapLayerIds.EMPTY_GEOJSON)
            style.getSourceAs<GeoJsonSource>(MARKS_SOURCE)?.setGeoJson(MapLayerIds.EMPTY_GEOJSON)
        }
        shownContours = null
        shownArrows = null
        shownMarks = null
        lastPictureKey = null
        eddyPathsShown = false
        meetModelShown = false
    }

    private fun pickArea(): ConditionsArea? {
        val t0 = System.nanoTime()
        val summaries = store.summaries()
        val t1 = System.nanoTime()
        val id = areaId?.takeIf { wanted -> summaries.any { it.id == wanted } } ?: summaries.firstOrNull()?.id
        return id?.let { store.load(it) }.also {
            DiagnosticLog.log(TAG, "list ${(t1 - t0) / 1_000_000} ms, area ${(System.nanoTime() - t1) / 1_000_000} ms")
        }
    }

    /** Draws the colour picture and arrows for the current choices and time, off the main thread. */
    private fun redraw() {
        val a = area
        if (!shown || a == null) {
            clearMap()
            return
        }
        refreshCard(a)
        updateBox()
        val time = timeMillis
        val choice = colour
        val arrowChoice = flow
        showFlowLines(a, time)
        // A satellite picture doesn't change with the time; a range set for the colours changes any temperature's.
        val region = pictureRegion(a)
        val key = "${a.id}:${a.fetchedMillis}:$choice:${regionKey(region)}:" + (if (choice.forecast) (time / PICTURE_STEP_MS) else 0) +
            (if (choice.isTemperature) ":$temperatureRange:$targetBand" else "")
        // Already drawing this very picture (a style change asks again at start-up): let it finish.
        val u = units()
        // The eddy forecast's "+3 d" and "+7 d" count from today (UTC): worked out again when the day turns.
        val forecastDay = if (eddyForecast) CopernicusTiles.dayOf(System.currentTimeMillis()) else 0L
        // Where the currents meet: the bar's day over a forecast map, so the lines change once a day, not every hour.
        val meetDay = meetLines.dayFor(meetMode, choice, time, System.currentTimeMillis())
        val contourKey = "$contourStep:$targetBand:$eddyMode:$frontMode:$eddyForecast:$forecastDay:${u.temperature}:${u.distance}:${u.tide}:${over.name}" +
            ":$meetMode:${meetLines.dayKey(meetDay)}"
        // The arrows and the readings at marks follow the time even over a satellite picture (forecast lines over it).
        val timeStep = time / PICTURE_STEP_MS
        if (key == drawingKey && drawJob?.isActive == true && arrowChoice == drawingArrows && directionStyle == drawingStyle &&
            contourKey == drawingContours && timeStep == drawingStep
        ) return
        drawingStep = timeStep
        drawingContours = contourKey
        drawingKey = key
        drawingArrows = arrowChoice
        drawingStyle = directionStyle
        // The marks on screen (asked of the map on the main thread, again only when they may have
        // changed), read for the same time as the arrows.
        val marks = markQuery.get(::markCandidates)
        val markFormat = NavFormat(u)
        val marksTicket = ++marksAsked
        drawJob?.cancel()
        marksJob?.cancel()
        drawJob = scope.launch {
            val satellite = choice.satellite?.let { a.satellites[it] }
            val picture = if (choice == ColourChoice.NONE || (choice.satellite != null && satellite == null) || (choice.forecast && a.forecast == null)) {
                null
            } else if (key == lastPictureKey) {
                lastBitmap
            } else {
                withContext(work) {
                    val started = System.nanoTime()
                    val sampler = sampler(a, choice, time, clipped = true) ?: return@withContext null
                    val maxSide = satellite?.let { min(MAX_PICTURE_SIDE, max(it.grid.rows, it.grid.cols) * 2) } ?: FORECAST_PICTURE_SIDE
                    val band = targetBand?.takeIf { choice.isTemperature }?.let { it.first..it.second }
                    // The values change gently from place to place, so they're worked out small;
                    // the shore is then cut at the size of the screen ([sharpen]).
                    val side = if (isWhole(a, region)) max(64, maxSide) else VALUES_REGION_SIDE
                    val pixels = ConditionsPicture.render(region[0], region[1], region[2], region[3], side, scaleFor(a, choice), sampler, band) { !isActive }
                    if (!isActive) return@withContext null
                    sharpen(a, region, pixels).also {
                        DiagnosticLog.log(TAG, "picture $choice ${pixels.width}x${pixels.height}, at the shore ${it.width}x${it.height}, in ${(System.nanoTime() - started) / 1_000_000} ms")
                    }
                }
            }
            val arrowJson = if (directionStyle.arrows) withContext(work) { arrowGeoJson(a, arrowChoice, time, region) } else MapLayerIds.EMPTY_GEOJSON
            val marksJson = withContext(work) { markJson(a, marks, time, markFormat) }
            // The lines don't change with the forecast time: worked out once per area and settings.
            val linesKey = OverLayer.linesKey(a.id, a.fetchedMillis, choice, over, contourKey)
            val contourJson = contourCache?.takeIf { it.first == linesKey }?.second ?: withContext(work) {
                runCatching { contourGeoJson(a, choice, u, meetDay) }.onFailure { DiagnosticLog.logError(TAG, "contours FAILED", it) }.getOrNull()
            }?.also { contourCache = linesKey to it } ?: MapLayerIds.EMPTY_GEOJSON
            val newLines = contourJson !== shownContours
            showPicture(a, picture, key, region)
            // Redrawn every minute while shown: the map parses and draws the arrows again only if they changed.
            if (arrowJson != shownArrows) {
                mapHolder.style?.getSourceAs<GeoJsonSource>(ARROW_SOURCE)?.setGeoJson(arrowJson)
                shownArrows = arrowJson
            }
            if (newLines) {
                mapHolder.style?.getSourceAs<GeoJsonSource>(CONTOUR_SOURCE)?.setGeoJson(contourJson)
                shownContours = contourJson
                val paths = "\"kind\":\"path_" in contourJson
                val meetModel = MeetLines.fromModel(contourJson)
                if (paths != eddyPathsShown || meetModel != meetModelShown) {
                    eddyPathsShown = paths
                    meetModelShown = meetModel
                    callbacks.creditsChanged()
                }
            }
            showMarks(marksJson, marksTicket)
            if (picture != null && isWhole(a, region)) savePreview(a, choice, picture)
        }
    }

    // Readings at marks -------------------------------------------------------------------

    /** The marks on screen and the middle of the chart, as the map has them now. */
    private class MarkQuery(val marks: List<MarkReadings.Mark>, val lat: Double, val lng: Double)

    /** What to read the marks at: null when the readings are off or the chart is zoomed out too far for them. Main thread. */
    private fun markCandidates(): MarkQuery? {
        if (!markReadings) return null
        val camera = mapHolder.map?.cameraPosition ?: return null
        val target = camera.target ?: return null
        if (camera.zoom < MarkReadings.MIN_ZOOM) return null
        val marks = runCatching { callbacks.marksInView() }
            .onFailure { DiagnosticLog.logError(TAG, "marks on screen FAILED", it) }.getOrDefault(emptyList())
        return MarkQuery(marks, target.latitude, target.longitude)
    }

    /** The readings at [q]'s marks at [time] from [a], as the map's GeoJSON. On the drawing thread. */
    private fun markJson(a: ConditionsArea, q: MarkQuery?, time: Long, format: NavFormat): String {
        if (q == null || q.marks.isEmpty()) return MapLayerIds.EMPTY_GEOJSON
        return runCatching {
            // The shore the values box goes by, so a mark's line and the box over it agree.
            MarkReadings.geoJson(MarkReadings.labels(q.marks, a, time, format, q.lat, q.lng, seaAt = coastline::isSea))
        }.onFailure { DiagnosticLog.logError(TAG, "readings at marks FAILED", it) }.getOrDefault(MapLayerIds.EMPTY_GEOJSON)
    }

    /** The readings at marks for what's on screen now, without drawing the picture again. */
    private fun refreshMarkLabels() {
        val a = area
        if (!shown || a == null || released) return
        val q = markQuery.fresh(::markCandidates)
        val time = timeMillis
        val format = NavFormat(units())
        val ticket = ++marksAsked
        marksJob?.cancel()
        marksJob = scope.launch {
            val json = withContext(work) { markJson(a, q, time, format) }
            showMarks(json, ticket)
        }
    }

    /** Gives the map the readings at marks for look [ticket], when they changed and no newer look has been asked for. */
    private fun showMarks(json: String, ticket: Int) {
        if (ticket != marksAsked || json == shownMarks) return
        val source = mapHolder.style?.getSourceAs<GeoJsonSource>(MARKS_SOURCE) ?: return
        runCatching { source.setGeoJson(json) }.onFailure { DiagnosticLog.logError(TAG, "showing the readings at marks FAILED", it) }
        shownMarks = json
    }

    /**
     * The readings' layer: just above the arrows, under the waypoints', wrecks' and reefs' own
     * names, which are higher and so win where they would cross. The line sits above its mark,
     * the names below.
     */
    private fun installMarkLabels(style: org.maplibre.android.maps.Style) {
        runCatching {
            if (style.getSource(MARKS_SOURCE) == null) style.addSource(GeoJsonSource(MARKS_SOURCE, MapLayerIds.EMPTY_GEOJSON))
            if (style.getLayer(MARK_LABEL_LAYER) != null) return@runCatching
            val layer = SymbolLayer(MARK_LABEL_LAYER, MARKS_SOURCE).withProperties(
                PropertyFactory.textField(Expression.get("label")),
                PropertyFactory.textFont(arrayOf(MapStyleFactory.labelFont(style))),
                PropertyFactory.textSize(10.5f),
                PropertyFactory.textColor("#FFFFFF"),
                PropertyFactory.textHaloColor("#0B1622"),
                PropertyFactory.textHaloWidth(1.3f),
                PropertyFactory.textAnchor(Property.TEXT_ANCHOR_BOTTOM),
                PropertyFactory.textOffset(arrayOf(0f, -1.1f)),
                // One line: at the map's usual 10 ems it would break between a speed and its direction.
                PropertyFactory.textMaxWidth(40f),
                PropertyFactory.textAllowOverlap(false)
            ).apply { minZoom = MarkReadings.MIN_ZOOM.toFloat() }
            if (style.getLayer(ARROW_LAYER) != null) style.addLayerAbove(layer, ARROW_LAYER)
            else style.addLayerAbove(layer, MapLayerIds.OVERLAY_ANCHOR)
        }.onFailure { DiagnosticLog.logError(TAG, "installing the readings at marks FAILED", it) }
    }

    private fun showPicture(a: ConditionsArea, bitmap: Bitmap?, key: String, region: DoubleArray? = null) {
        val r = region ?: doubleArrayOf(a.south, a.west, a.north, a.east)
        val style = mapHolder.style
        if (style == null) {
            // Drawn before the map was ready: kept, and put on when it is.
            if (bitmap != null) {
                lastBitmap = bitmap
                lastPictureKey = key
                lastRegion = r
            }
            return
        }
        if (bitmap == null) {
            runCatching {
                style.getLayer(IMAGE_LAYER)?.let { style.removeLayer(it) }
                style.getSource(IMAGE_SOURCE)?.let { style.removeSource(it) }
            }
            lastPictureKey = null
            return
        }
        val quad = LatLngQuad(LatLng(r[2], r[1]), LatLng(r[2], r[3]), LatLng(r[0], r[3]), LatLng(r[0], r[1]))
        runCatching {
            val source = style.getSourceAs<ImageSource>(IMAGE_SOURCE)
            if (source == null) {
                style.addSource(ImageSource(IMAGE_SOURCE, quad, bitmap))
            } else {
                if (lastQuad != quad) source.setCoordinates(quad)
                if (bitmap !== lastBitmap || lastPictureKey == null) source.setImage(bitmap)
            }
            if (style.getLayer(IMAGE_LAYER) == null) {
                val layer = RasterLayer(IMAGE_LAYER, IMAGE_SOURCE).withProperties(
                    PropertyFactory.rasterOpacity(opacity),
                    PropertyFactory.rasterResampling(Property.RASTER_RESAMPLING_LINEAR),
                    PropertyFactory.rasterFadeDuration(0f)
                )
                // Above every imported layer; under the detail map, the fishing areas, the lines and the arrows.
                val above = MapLayerIds.seaPictureBelow({ style.getLayer(it) != null }, listOf(CONTOUR_CASING_LAYER, CONTOUR_LINE_LAYER, ARROW_LAYER))
                if (above != null) style.addLayerBelow(layer, above)
                else style.addLayerAbove(layer, MapLayerIds.OVERLAY_ANCHOR)
            }
        }.onFailure { DiagnosticLog.logError(TAG, "showing the picture FAILED", it) }
        lastBitmap = bitmap
        lastQuad = quad
        lastPictureKey = key
        lastRegion = r
    }

    /**
     * What the picture covers: the screen and half as much again, inside the area. The picture
     * in place is kept while the screen is still inside it and it isn't much bigger than the
     * screen: so a small move draws nothing new, and zooming in gets a sharper one.
     */
    private fun pictureRegion(a: ConditionsArea): DoubleArray {
        val whole = doubleArrayOf(a.south, a.west, a.north, a.east)
        val b = mapHolder.map?.projection?.visibleRegion?.latLngBounds ?: return whole
        val latSpan = b.latitudeNorth - b.latitudeSouth
        val lngSpan = b.longitudeEast - b.longitudeWest
        if (latSpan <= 0 || lngSpan <= 0 || lngSpan > 180) return whole
        lastRegion?.let { r ->
            // Inside it, or at the area's own edge where there's nothing further to draw.
            val inside = (b.latitudeSouth >= r[0] || r[0] <= a.south) && (b.latitudeNorth <= r[2] || r[2] >= a.north) &&
                (b.longitudeWest >= r[1] || r[1] <= a.west) && (b.longitudeEast <= r[3] || r[3] >= a.east)
            val sharpEnough = (r[2] - r[0]) <= REGION_KEEP * latSpan && (r[3] - r[1]) <= REGION_KEEP * lngSpan
            if (inside && sharpEnough && r[0] >= a.south && r[2] <= a.north && r[1] >= a.west && r[3] <= a.east) return r
        }
        val cLat = (b.latitudeSouth + b.latitudeNorth) / 2
        val cLng = (b.longitudeWest + b.longitudeEast) / 2
        val s = max(a.south, cLat - REGION_REACH * latSpan)
        val n = min(a.north, cLat + REGION_REACH * latSpan)
        val w = max(a.west, cLng - REGION_REACH * lngSpan)
        val e = min(a.east, cLng + REGION_REACH * lngSpan)
        if (s >= n || w >= e || (s <= a.south && n >= a.north && w <= a.west && e >= a.east)) return whole
        return doubleArrayOf(s, w, n, e)
    }

    /**
     * [pixels] (the values, worked out small) as the picture for the map: stretched to
     * [sharpSide] and cut at the shore at that size, so the coast is as sharp as the screen
     * whatever the data's own spacing: the land see-through, the layers under it showing as
     * before. On the drawing thread.
     */
    private fun sharpen(a: ConditionsArea, region: DoubleArray, pixels: ConditionsPicture.Pixels): Bitmap {
        val small = Bitmap.createBitmap(pixels.argb, pixels.width, pixels.height, Bitmap.Config.ARGB_8888)
        val scale = max(1f, sharpSide.toFloat() / max(pixels.width, pixels.height))
        val width = max(2, (pixels.width * scale).roundToInt())
        val height = max(2, (pixels.height * scale).roundToInt())
        val mask = maskFor(a, region, width, height) ?: return small
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        // The values are the paint, stretched smoothly to this size; the sea (an alpha picture) is
        // the shape it's laid on through. Nothing lands where the mask is empty: the land.
        val values = android.graphics.BitmapShader(small, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
        values.setLocalMatrix(android.graphics.Matrix().apply { setScale(width / pixels.width.toFloat(), height / pixels.height.toFloat()) })
        canvas.drawBitmap(mask, 0f, 0f, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG).apply { shader = values })
        small.recycle()
        return out
    }

    /** The picture's longer side on the map, in pixels: as sharp as the phone's memory comfortably allows. */
    private val sharpSide: Int by lazy {
        val memory = (activity.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager).memoryClass
        when {
            memory >= 256 -> 2048
            memory >= 128 -> 1536
            else -> 1024
        }
    }

    /** The sea at a point, by the same shore the colours are cut at: the picture's own block first, then the whole area's. Null when there's no coastline to tell. */
    private fun seaAt(a: ConditionsArea, lat: Double, lng: Double): Boolean? =
        seaMask?.isSea(lat, lng) ?: areaSea?.takeIf { it.first == blockKey(a) }?.second?.isSea(lat, lng) ?: a.isSea(lat, lng)

    /** An area's block: the spot keeps its name when the boat moves on and its block is made afresh. */
    private fun blockKey(a: ConditionsArea) = "${a.id}:${a.south},${a.west},${a.north},${a.east}"

    /** The whole of [a]'s sea at a few hundred metres, kept until the coastline changes: for flow lines and arrows away from the picture's block. On the drawing thread. */
    private fun areaSeaFor(a: ConditionsArea): SeaMask? {
        areaSea?.takeIf { it.first == blockKey(a) }?.let { return it.second }
        val widthDeg = a.east - a.west
        val heightDeg = Math.toDegrees(Coastline.mercatorY(a.north) - Coastline.mercatorY(a.south))
        val width = if (widthDeg >= heightDeg) AREA_SEA_SIDE else max(2, (AREA_SEA_SIDE * widthDeg / heightDeg).roundToInt())
        val height = if (widthDeg >= heightDeg) max(2, (AREA_SEA_SIDE * heightDeg / widthDeg).roundToInt()) else AREA_SEA_SIDE
        val mask = runCatching { coastline.mask(a.south, a.west, a.north, a.east, width, height) }.getOrNull()
            ?.let { SeaMask(it, width, height, a.south, a.west, a.north, a.east) }
        areaSea = blockKey(a) to mask
        return mask
    }

    @Volatile private var seaMask: SeaMask? = null
    @Volatile private var areaSea: Pair<String, SeaMask?>? = null

    private fun isWhole(a: ConditionsArea, r: DoubleArray) = r[0] == a.south && r[1] == a.west && r[2] == a.north && r[3] == a.east

    private fun regionKey(r: DoubleArray) = String.format(Locale.US, "%.4f,%.4f,%.4f,%.4f", r[0], r[1], r[2], r[3])

    /**
     * The shore cut-out for a [width]x[height] picture of [region]: OpenStreetMap's coastline in
     * the tiles that are saved (the rest fetched now, then the picture is drawn again), the
     * built-in outline in the others meanwhile. On the drawing thread.
     */
    private fun maskFor(a: ConditionsArea, region: DoubleArray, width: Int, height: Int): Bitmap? {
        val (saved, needed) = coastline.saved(region[0], region[1], region[2], region[3])
        val key = "${regionKey(region)}:${width}x$height:$saved"
        maskCache?.takeIf { it.first == key }?.let { return it.second }
        if (coastAsked && !coastline.covers(a.south, a.west, a.north, a.east)) scope.launch { fetchCoastline(a) }
        val started = System.nanoTime()
        val mask = runCatching { coastline.maskBitmap(region[0], region[1], region[2], region[3], width, height) }
            .onFailure { DiagnosticLog.logError(TAG, "coastline mask FAILED", it) }.getOrNull()
        // The same shore, for the flow lines and arrows.
        seaMask = mask?.let { SeaMask(Coastline.bytesOf(it), width, height, region[0], region[1], region[2], region[3]) }
        DiagnosticLog.log(TAG, "coastline mask ${width}x$height (OpenStreetMap in $saved of $needed tiles) in ${(System.nanoTime() - started) / 1_000_000} ms")
        maskCache = key to mask
        return mask
    }

    /** Saves the coastline for [a] when it isn't saved yet (online, and not more often than every few minutes), then draws again. */
    private suspend fun fetchCoastline(a: ConditionsArea) {
        val now = System.currentTimeMillis()
        if (coastFetching || now - coastTriedAt < COAST_RETRY_MS || !online()) return
        coastFetching = true
        coastTriedAt = now
        val failed = try {
            withContext(Dispatchers.IO) {
                runCatching { coastline.fetch(a.south, a.west, a.north, a.east) }
                    .onFailure { DiagnosticLog.logError(TAG, "coastline FAILED", it) }.getOrDefault(-1)
            }
        } finally {
            // However it ends (cancelled too), it's free for the next try.
            coastFetching = false
        }
        if (failed == 0) {
            maskCache = null
            areaSea = null
            flowGridKey = null
            lastPictureKey = null
            if (shown) redraw()
        }
    }

    // The last picture, saved so the next start shows colours at once ----------

    private val previewFile get() = File(File(activity.filesDir, "conditions"), "preview.png")

    private fun previewKey(a: ConditionsArea, choice: ColourChoice) = "${a.id}:${a.fetchedMillis}:$choice"

    /** Saves [bitmap] for the next start, at most every few minutes, off the main thread. */
    /**
     * Keeps the whole area's picture to show straight away next time. A new
     * area or colour is written now; a newer picture of the same one (every
     * 10 minutes, following the clock) only when leaving ([onPause]), not a
     * full-size PNG every time.
     */
    private fun savePreview(a: ConditionsArea, choice: ColourChoice, bitmap: Bitmap) {
        val key = previewKey(a, choice)
        if (key == preferences.getString(KEY_PREVIEW, null)) {
            pendingPreview = key to bitmap
            return
        }
        pendingPreview = null
        writePreview(key, bitmap)
    }

    /** A newer picture of the saved area and colour, written on leaving. */
    private var pendingPreview: Pair<String, Bitmap>? = null

    private fun writePreview(key: String, bitmap: Bitmap) {
        scope.launch(work) {
            runCatching {
                val temp = File(previewFile.parentFile, "preview.tmp")
                temp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                if (temp.renameTo(previewFile)) preferences.edit().putString(KEY_PREVIEW, key).apply()
            }.onFailure { DiagnosticLog.logError(TAG, "saving the preview FAILED", it) }
        }
    }

    /** The picture saved last time, when it's of [a] with [choice]. Off the main thread. */
    private fun loadPreview(a: ConditionsArea, choice: ColourChoice): Bitmap? {
        if (preferences.getString(KEY_PREVIEW, null) != previewKey(a, choice)) return null
        return runCatching { android.graphics.BitmapFactory.decodeFile(previewFile.path) }.getOrNull()
    }


    private fun applyOpacity() {
        val style = mapHolder.style ?: return
        runCatching {
            style.getLayer(IMAGE_LAYER)?.setProperties(PropertyFactory.rasterOpacity(opacity))
            style.getLayer(ARROW_LAYER)?.setProperties(PropertyFactory.iconOpacity(arrowOpacity()))
        }
    }

    /** Arrows stay readable when the colours are faded right down. */
    private fun arrowOpacity(): Float = max(0.55f, opacity)

    /**
     * What the colours show at a point. [clipped]: the picture is cut at the shore afterwards
     * (the coastline), so the values reach right to it. Otherwise the satellite temperature's
     * 1 km coastline masks the land, when it's saved.
     */
    private fun sampler(a: ConditionsArea, choice: ColourChoice, time: Long, clipped: Boolean = false): ConditionsPicture.Sampler? {
        if (clipped) return rawSampler(a, choice, time, coastal = true)
        val raw = rawSampler(a, choice, time, coastal = a.satellites.containsKey(SatelliteKind.SEA_TEMP)) ?: return null
        if (choice == ColourChoice.SEA_TEMP_SATELLITE || choice == ColourChoice.SEA_TEMP_BREAKS || !a.satellites.containsKey(SatelliteKind.SEA_TEMP)) return raw
        return ConditionsPicture.Sampler { lat, lng -> if (a.isSea(lat, lng) == false) Float.NaN else raw.at(lat, lng) }
    }

    private fun rawSampler(a: ConditionsArea, choice: ColourChoice, time: Long, coastal: Boolean): ConditionsPicture.Sampler? {
        val f = a.forecast
        return when (choice) {
            ColourChoice.NONE -> null
            // With a finer coastline to cut at, the satellite's values are carried the last cell or two to the shore.
            ColourChoice.SEA_TEMP_SATELLITE -> {
                val sat = (if (coastal) a.toShore(SatelliteKind.SEA_TEMP) else a.satellites[SatelliteKind.SEA_TEMP]) ?: return null
                ConditionsPicture.Sampler { lat, lng -> if (coastal) sat.sampleToShore(lat, lng) else sat.sample(lat, lng) }
            }
            ColourChoice.SEA_TEMP_BREAKS -> {
                val breaks = (if (coastal) a.breaksToShore else a.breaks) ?: return null
                ConditionsPicture.Sampler { lat, lng -> if (coastal) breaks.sampleToShore(lat, lng) else breaks.sample(lat, lng) }
            }
            // The day and night blend, and the hourly passes (their cloud gaps stay gaps): as the satellite's temperature.
            ColourChoice.SEA_TEMP_BLEND, ColourChoice.SEA_TEMP_HOURLY -> {
                val kind = choice.satellite ?: return null
                val sat = (if (coastal) a.toShore(kind) else a.satellites[kind]) ?: return null
                ConditionsPicture.Sampler { lat, lng -> if (coastal) sat.sampleToShore(lat, lng) else sat.sample(lat, lng) }
            }
            ColourChoice.CHLOROPHYLL -> {
                val sat = (if (coastal) a.toShore(SatelliteKind.CHLOROPHYLL) else a.satellites[SatelliteKind.CHLOROPHYLL]) ?: return null
                ConditionsPicture.Sampler { lat, lng -> if (coastal) sat.sampleToShore(lat, lng) else sat.sample(lat, lng) }
            }
            ColourChoice.WATER_CLARITY -> {
                val sat = (if (coastal) a.toShore(SatelliteKind.WATER_CLARITY) else a.satellites[SatelliteKind.WATER_CLARITY]) ?: return null
                ConditionsPicture.Sampler { lat, lng -> WaterClarity.visibilityMetres(if (coastal) sat.sampleToShore(lat, lng) else sat.sample(lat, lng)) }
            }
            // Coarse: with a finer coastline to hide the land, they reach the shore.
            ColourChoice.TEMP_BELOW, ColourChoice.SEA_LEVEL, ColourChoice.SALINITY -> {
                val sat = a.satellites[choice.satellite] ?: return null
                ConditionsPicture.Sampler { lat, lng -> if (coastal) sat.sampleToShore(lat, lng) else sat.sample(lat, lng) }
            }
            ColourChoice.CURRENT -> f?.let { magnitude(it, ForecastField.CURRENT_U, ForecastField.CURRENT_V, time, KNOTS_PER_MS, coastal) }
            // Past the forecast's end, the wind outlook's (coarser, every 3 hours) while it lasts.
            ColourChoice.WIND -> WindOutlook.windAt(f, shownOutlook(a), time)?.let { magnitude(it, ForecastField.WIND_U, ForecastField.WIND_V, time, KNOTS_PER_MS, coastal) }
            ColourChoice.WAVES -> f?.let { ConditionsPicture.Sampler { lat, lng -> it.sample(ForecastField.WAVE_HEIGHT, lat, lng, time, coastal) } }
            ColourChoice.SWELL -> f?.let { ConditionsPicture.Sampler { lat, lng -> it.sample(ForecastField.SWELL_HEIGHT, lat, lng, time, coastal) } }
            ColourChoice.SEA_TEMP_FORECAST -> f?.let { ConditionsPicture.Sampler { lat, lng -> it.sample(ForecastField.SEA_TEMP, lat, lng, time, coastal) } }
        }
    }

    private fun magnitude(f: ForecastGrid, u: ForecastField, v: ForecastField, time: Long, factor: Double, coastal: Boolean) =
        ConditionsPicture.Sampler { lat, lng ->
            val east = f.sample(u, lat, lng, time, coastal)
            val north = f.sample(v, lat, lng, time, coastal)
            if (east.isNaN() || north.isNaN()) Float.NaN else (hypot(east, north) * factor).toFloat()
        }

    /** The colour range; the stretched ones come from all of the area's values, so they hold still as the time changes. */
    private fun scaleFor(a: ConditionsArea, choice: ColourChoice): ColourScale {
        val range = temperatureRange.takeIf { choice.isTemperature }
        val key = "${a.id}:${a.fetchedMillis}:$choice:$range"
        scaleCache?.takeIf { it.first == key }?.let { return it.second }
        val scale = if (range != null) {
            ColourScale.temperatureRange(range.first, range.second)
        } else {
            val values = when (choice) {
                ColourChoice.SEA_TEMP_BREAKS -> a.breaks?.values
                ColourChoice.SEA_TEMP_FORECAST -> a.forecast?.fields?.get(ForecastField.SEA_TEMP)
                else -> choice.satellite?.let { Contours.scaleValues(choice, a.satellites[it], a.south, a.west, a.north, a.east) }
            }
            ColourScale.forChoice(choice, values)
        }
        scaleCache = key to scale
        return scale
    }

    /** Moving flow lines for the chosen direction, at [time]; off when not chosen. */
    private fun showFlowLines(a: ConditionsArea, time: Long) {
        val choice = flow
        // The wind's lines go on into the wind outlook, past the forecast's end.
        val f = if (choice == ArrowChoice.WIND) WindOutlook.windAt(a.forecast, shownOutlook(a), time) else a.forecast
        val fields = choice.fields
        if (!directionStyle.flow || f == null || fields == null) {
            stopFlowLines()
            return
        }
        val (u, v) = fields
        val heightField = when (choice) {
            ArrowChoice.WAVES -> ForecastField.WAVE_HEIGHT
            ArrowChoice.SWELL -> ForecastField.SWELL_HEIGHT
            else -> null
        }
        // Following the clock, worked out afresh every 10 minutes (the forecast is hourly), not on every redraw.
        val at = if (live) time / PICTURE_STEP_MS * PICTURE_STEP_MS else time
        val key = "${a.id}:${a.fetchedMillis}:$choice:$at:${shownOutlook(a)?.endMillis}"
        if (key == flowGridKey) return
        flowGridKey = key
        flowGridJob?.cancel()
        // The flow is worked out once onto a grid, off the main thread: the specks then read the
        // grid every frame instead of the forecast, which keeps the map and panels smooth.
        flowGridJob = scope.launch {
            val grid = withContext(work) {
                // The shore the colours are cut at: the lines stop at it too.
                val sea = areaSeaFor(a)
                val masked = sea != null || a.satellites.containsKey(SatelliteKind.SEA_TEMP)
                FlowGrid.build(a.south, a.west, a.north, a.east, FLOW_GRID_SIDE) { lat, lng, out ->
                    if ((sea?.isSea(lat, lng) ?: a.isSea(lat, lng)) == false) return@build false
                    val east = f.sample(u, lat, lng, at, coastal = masked)
                    val north = f.sample(v, lat, lng, at, coastal = masked)
                    if (east.isNaN() || north.isNaN()) return@build false
                    // Waves and swell store a direction only: their height sets the speed.
                    var scale = 1f
                    if (heightField != null) {
                        scale = f.sample(heightField, lat, lng, at, coastal = masked)
                        if (scale.isNaN()) return@build false
                    }
                    out[0] = east.toDouble() * scale
                    out[1] = north.toDouble() * scale
                    true
                }
            }
            // Each speck is tested against the sharp shore as it moves: none runs over an island or a headland.
            val field = FlowLinesView.Field { lat, lng, out -> seaAt(a, lat, lng) != false && grid.at(lat, lng, out) }
            flowLines.show(field, choice.reference, a.south, a.west, a.north, a.east)
        }
    }

    private fun stopFlowLines() {
        flowGridJob?.cancel()
        flowGridKey = null
        flowLines.stop()
    }

    private var flowGridKey: String? = null
    private var flowGridJob: kotlinx.coroutines.Job? = null

    /** About a dozen arrows across [region] (the part of the area being drawn), each where there's flow at [time]. */
    private fun arrowGeoJson(a: ConditionsArea, choice: ArrowChoice, time: Long, region: DoubleArray): String {
        val f = (if (choice == ArrowChoice.WIND) WindOutlook.windAt(a.forecast, shownOutlook(a), time) else a.forecast) ?: return MapLayerIds.EMPTY_GEOJSON
        val (u, v) = choice.fields ?: return MapLayerIds.EMPTY_GEOJSON
        val reference = choice.reference
        val sb = StringBuilder("""{"type":"FeatureCollection","features":[""")
        var first = true
        // Evenly over what's drawn, not on the forecast's own points: zoomed in, those can all be off the screen.
        // No more than about a dozen across: the flow lines show the detail.
        val kmLng = KM_PER_DEGREE * max(0.01, kotlin.math.cos(Math.toRadians((region[0] + region[2]) / 2)))
        val tallKm = (region[2] - region[0]) * KM_PER_DEGREE
        val wideKm = (region[3] - region[1]) * kmLng
        val spacingKm = max(tallKm, wideKm) / MAX_ARROWS_PER_SIDE
        if (spacingKm <= 0) return MapLayerIds.EMPTY_GEOJSON
        val rows = max(1, (tallKm / spacingKm).roundToInt())
        val cols = max(1, (wideKm / spacingKm).roundToInt())
        for (r in 0 until rows) for (c in 0 until cols) {
            val lat = region[0] + (r + 0.5) * (region[2] - region[0]) / rows
            val lng = region[1] + (c + 0.5) * (region[3] - region[1]) / cols
            if (seaAt(a, lat, lng) == false) continue
            val flow = f.vector(u, v, lat, lng, time) ?: continue
            val strength = when (choice) {
                ArrowChoice.WAVES -> f.sample(ForecastField.WAVE_HEIGHT, lat, lng, time).toDouble()
                ArrowChoice.SWELL -> f.sample(ForecastField.SWELL_HEIGHT, lat, lng, time).toDouble()
                else -> flow.speed
            }
            if (!strength.isFinite() || strength < 0.01) continue
            val size = 0.3 + 0.7 * min(1.0, strength / reference)
            if (!first) sb.append(',')
            first = false
            sb.append(String.format(Locale.US, """{"type":"Feature","geometry":{"type":"Point","coordinates":[%.5f,%.5f]},"properties":{"rot":%.1f,"size":%.2f}}""", lng, lat, flow.towardsDegrees, size))
        }
        return sb.append("]}").toString()
    }

    // Bottom card ------------------------------------------------------------------

    /** The satellite day of the fronts drawn over a forecast map (they don't follow its slider); null when none are. */
    private fun frontsDay(a: ConditionsArea): String? {
        if (!colour.forecast) return null
        val kinds = frontMode.kindsOver(colour)
        val first = kinds.firstNotNullOfOrNull { a.satellites[if (it == FrontLines.Kind.TEMP) SatelliteKind.SEA_TEMP else SatelliteKind.CHLOROPHYLL] }
        return first?.let { day(it.dateMillis) }
    }

    private fun refreshCard(a: ConditionsArea) {
        card.visibility = View.VISIBLE
        val forecast = a.forecast
        val usesForecast = (colour.forecast || (directionStyle != DirectionStyle.NONE && flow != ArrowChoice.NONE)) && forecast != null
        // No slider with this layer: back to the time now, not an hour picked earlier that couldn't be changed here.
        if (!usesForecast && !live) {
            setPlaying(false)
            live = true
        }
        // Off the Wind map, a time picked in the wind outlook goes back to the forecast's last hour.
        if (usesForecast && !live && (!windTimeline() || shownOutlook(a) == null) && WindOutlook.pastForecast(forecast, pickedMillis) &&
            pickedMillis <= (WindOutlook.windEnd(forecast, a.outlook) ?: 0L)
        ) pickedMillis = forecast.endMillis
        val time = timeMillis
        // Past the forecast's end on the Wind map: the coarser wind outlook is what shows.
        val inOutlook = usesForecast && windTimeline() && WindOutlook.pastForecast(forecast, time)
        val endShown = (if (windTimeline()) WindOutlook.windEnd(forecast, shownOutlook(a)) else forecast?.endMillis) ?: 0L
        // "Wind speed", not "Wind speed · wind flow": the lines are the layer's own.
        val ownFlow = colour in OWN_FLOW && flow == ArrowChoice.SAME.resolve(colour)
        val layerName = if (colour == ColourChoice.TEMP_BELOW) "Temperature ${NavFormat(units()).depth(a.belowDepthM.toDouble())} down (model)" else colour.label
        val linesName = flow.takeIf { it != ArrowChoice.NONE && forecast != null && !ownFlow }?.short
        // Satellite temperature lines over another map: named, with their picture's day.
        val tempLinesDay = a.satellites[SatelliteKind.SEA_TEMP]?.takeIf { OverLayer.tempLinesOverOther(over, colour) }?.let { day(it.dateMillis) }
        val what = listOfNotNull(
            layerName.takeIf { colour != ColourChoice.NONE },
            linesName,
            "temperature lines".takeIf { tempLinesDay != null }
        ).joinToString(" · ").replaceFirstChar { it.uppercase() }.ifEmpty { "Sea conditions" }
        val satellite = colour.satellite?.let { a.satellites[it] }
        val source = if (colour == ColourChoice.TEMP_BELOW) "model" else "satellite"
        val linesNote = OverLayer.tempLinesNote(over, colour, tempLinesDay)
        val whenText = when {
            colour == ColourChoice.SEA_TEMP_HOURLY && satellite == null && !HourlySeaTemp.covers(a) -> HourlySeaTemp.WHERE
            colour == ColourChoice.SEA_TEMP_HOURLY && satellite == null && withSatellite ->
                "No hourly passes saved here yet: looked for online, once an hour while this map shows"
            colour.satellite != null && satellite == null ->
                if (withSatellite) "No ${colour.satellite?.label?.lowercase(Locale.US)} saved here: update the area"
                else "Satellite sea maps are off: turn them on in ⚙, then update"
            colour.forecast && forecast == null -> "No forecast saved for this area"
            usesForecast && time > endShown + ForecastGrid.HOUR_MS -> "The forecast ran out ${day(endShown)}: update it"
            usesForecast -> clock(time) + zoneTag(time) + phaseTag(a) + (satellite?.let { " · $source ${day(it.dateMillis)}" } ?: "") +
                (frontsDay(a)?.let { " · fronts: satellite $it" } ?: "") + linesNote
            satellite != null -> if (colour == ColourChoice.TEMP_BELOW) "Ocean model's estimate for ${day(satellite.dateMillis)}"
                else when (colour.satellite) {
                    SatelliteKind.SEA_TEMP -> "Satellite map for ${day(satellite.dateMillis)} (whole-day average)"
                    SatelliteKind.SEA_TEMP_BLEND -> "Satellite blend for ${day(satellite.dateMillis)}: day and night passes, the day's warming allowed for"
                    SatelliteKind.SEA_TEMP_HOURLY -> "Satellite passes to ${HourlySeaTemp.passTime(satellite.dateMillis, System.currentTimeMillis())}: cloud leaves gaps"
                    SatelliteKind.CHLOROPHYLL -> SatelliteCredits.chlorophyllCardLine(satellite, day(satellite.dateMillis))
                    SatelliteKind.WATER_CLARITY -> "Satellite estimate, up to ${day(satellite.dateMillis)}"
                    else -> "Satellite map for ${day(satellite.dateMillis)}"
                }
            else -> ""
        }
        // Where the currents meet, when drawn: of the bar's day over a forecast map, today's over the others.
        val meetDay = meetLines.dayFor(meetMode, colour, time, System.currentTimeMillis())
        val meetNote = meetLines.source(a, meetDay)?.let { model ->
            " · currents meet: ${if (model) "model" else "forecast"}, ${day(Convergence.noonOf(meetDay!!))}"
        }.orEmpty()
        // The eddy forecast on, its outlines drawn, but no paths it could draw: why, in words.
        val eddiesDrawn = eddyMode == EddyMode.ALWAYS || (eddyMode == EddyMode.WITH_SEA_LEVEL && colour == ColourChoice.SEA_LEVEL)
        val eddyNote = EddyForecast.missingNote(
            eddyForecast && eddiesDrawn && withSatellite, a.satellites[SatelliteKind.SEA_LEVEL], a.satellites[SatelliteKind.MODEL_SEA_LEVEL]
        )?.let { " · $it" }.orEmpty()
        title.text = when {
            // A forecast's lines over a satellite (or model) picture: both times, the picture's day and the bar's hour.
            usesForecast && satellite != null && linesName != null && time <= endShown + ForecastGrid.HOUR_MS ->
                OverLayer.bothDates(layerName, source, day(satellite.dateMillis), linesName, clock(time) + zoneTag(time) + phaseTag(a))
            whenText.isEmpty() -> "$what — ${a.name}"
            satellite != null && !usesForecast -> "$what\n$whenText$linesNote"
            else -> "$what\n$whenText"
        } + meetNote + eddyNote
        val frontKinds = if (frontsDay(a) != null) frontMode.kindsOver(colour).map { if (it == FrontLines.Kind.TEMP) SatelliteKind.SEA_TEMP else SatelliteKind.CHLOROPHYLL } else emptyList()
        showWarning(
            cardWarning, a, OUTLOOK_NOTE.takeIf { inOutlook && time <= endShown + ForecastGrid.HOUR_MS },
            listOfNotNull(colour.satellite, SatelliteKind.SEA_TEMP.takeIf { tempLinesDay != null }) + frontKinds
        )

        // Colour key.
        if (colour == ColourChoice.NONE || (colour.satellite != null && satellite == null) || (colour.forecast && forecast == null)) {
            legend.visibility = View.GONE
        } else {
            legend.visibility = View.VISIBLE
            val scale = scaleFor(a, colour)
            val band = targetBand?.takeIf { colour.isTemperature }
            legendBar.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, IntArray(32) {
                val c = scale.colourAt(it / 31.0)
                if (band == null || scale.valueAt(it / 31.0) in band.first..band.second) c else ConditionsPicture.dim(c)
            }).apply {
                cornerRadius = activity.dp(3).toFloat()
            }
            legendLow.text = legendValue(scale.valueAt(0.0))
            legendMid.text = legendValue(scale.valueAt(0.5))
            // The fixed ranges show anything stronger in the top colour.
            legendHigh.text = legendValue(scale.valueAt(1.0)) + if (colour.fixedRange) "+" else ""
        }

        // Time slider, for the forecast.
        if (usesForecast) {
            timeRow.visibility = View.VISIBLE
            val line = timeLine(a)
            slider.max = (line.times.size - 1).coerceAtLeast(0)
            slider.progress = line.index
            nowButton.alpha = if (live) 0.45f else 1f
            val pictures = if (withSatellite) a.satellites.filterKeys { it in SatelliteKind.observed && it != SatelliteKind.TEMP_BELOW }.mapValues { it.value.dateMillis } else emptyMap()
            timeMarks.show(line, line.marks(satellites = pictures))
        } else {
            timeRow.visibility = View.GONE
        }
        notifyBarTime()
    }

    /** " (now)" following the clock or at this hour, " (hindcast)" at an hour gone, else nothing. */
    private fun phaseTag(a: ConditionsArea): String = when (timeLine(a).phase) {
        TimeLine.Phase.NOW -> " (now)"
        TimeLine.Phase.HINDCAST -> " (hindcast)"
        TimeLine.Phase.FORECAST -> ""
    }

    /**
     * What the map key needs ([au.opendepth.app.ui.MapKey.Sea]): the colours with their key as the
     * card shows them, the kinds of line on the map and whether the time bar shows; null while the
     * sea conditions are hidden.
     */
    fun keySnapshot(): au.opendepth.app.ui.MapKey.Sea? {
        val a = area ?: return null
        if (!shown || released || card.visibility != View.VISIBLE) return null
        val colours = legend.visibility == View.VISIBLE && colour != ColourChoice.NONE
        val scale = if (colours) scaleFor(a, colour) else null
        return au.opendepth.app.ui.MapKey.Sea(
            choice = colour,
            gradient = scale?.let { sc -> (0 until KEY_STEPS).map { sc.colourAt(it / (KEY_STEPS - 1.0)) } },
            low = legendLow.text.toString(),
            high = legendHigh.text.toString(),
            lineKinds = au.opendepth.app.ui.MapKey.kindsIn(shownContours),
            timeBar = timeRow.visibility == View.VISIBLE
        )
    }

    /**
     * The time picked on the time bar while the sea conditions show it, or null while it follows
     * the clock (or isn't shown): for the tide chip, which follows it ([Callbacks.barTimeChanged]).
     */
    fun barTime(): Long? = if (shown && !live && card.visibility == View.VISIBLE && timeRow.visibility == View.VISIBLE) pickedMillis else null

    private var barTimeSaid: Long? = null

    private fun notifyBarTime() {
        val now = barTime()
        if (now == barTimeSaid) return
        barTimeSaid = now
        callbacks.barTimeChanged()
    }

    /** The bar for [a] now: its times ([sliderTimes]), the time picked, and the play speed. */
    private fun timeLine(a: ConditionsArea): TimeLine =
        TimeLine(sliderTimes(a), System.currentTimeMillis(), if (live) null else pickedMillis, playSpeed, a.forecast?.endMillis)

    /** Shows [millis] (a time on the bar) instead of now. */
    private fun pickTime(millis: Long) {
        live = false
        pickedMillis = millis
        redraw()
    }

    private fun legendValue(value: Double): String {
        val u = units()
        return when (colour) {
            ColourChoice.CURRENT -> legendSpeed(value, u.current)
            ColourChoice.WIND -> legendSpeed(value, u.wind)
            ColourChoice.WAVES, ColourChoice.SWELL -> legendNumber(u.waves.of(value), u.waves.label)
            ColourChoice.SEA_TEMP_SATELLITE, ColourChoice.SEA_TEMP_FORECAST, ColourChoice.TEMP_BELOW,
            ColourChoice.SEA_TEMP_BLEND, ColourChoice.SEA_TEMP_HOURLY -> NavFormat(u).temperature(value)
            ColourChoice.SEA_TEMP_BREAKS -> String.format(Locale.US, "%.2f %s/km", u.temperature.ofDifference(value), u.temperature.label)
            ColourChoice.CHLOROPHYLL -> String.format(Locale.US, if (value < 1) "%.2f" else "%.1f", value) + " mg/m³"
            ColourChoice.SEA_LEVEL -> NavFormat(u).seaLevel(value)
            ColourChoice.SALINITY -> String.format(Locale.US, "%.1f PSU", value)
            ColourChoice.WATER_CLARITY -> WaterClarity.text(value, NavFormat(u))
            ColourChoice.NONE -> ""
        }
    }

    /** [hours] places along the bar (back when negative), stopping at its ends. */
    private fun step(hours: Int) {
        setPlaying(false)
        timeLine(area ?: return).step(hours)?.let { pickTime(it) }
    }

    /**
     * The Wind map (or its lines over a satellite picture) is on: the slider goes on into the wind
     * outlook. Not with wind lines over another forecast's colours: those end with the forecast.
     */
    private fun windTimeline(): Boolean = colour == ColourChoice.WIND || (flow == ArrowChoice.WIND && !colour.forecast)

    private var sliderTimesCache: Triple<ForecastGrid?, ForecastGrid?, LongArray>? = null

    /**
     * The times the slider steps through for [a]: the forecast's hours, and on the Wind map the
     * wind outlook's 3-hour steps after them ([WindOutlook.sliderTimes]).
     */
    private fun sliderTimes(a: ConditionsArea): LongArray {
        val f = a.forecast ?: return LongArray(0)
        val outlook = shownOutlook(a)
        if (!windTimeline() || outlook == null) return f.times
        sliderTimesCache?.takeIf { it.first === f && it.second === outlook }?.let { return it.third }
        return WindOutlook.sliderTimes(f, outlook).also { sliderTimesCache = Triple(f, outlook, it) }
    }

    /** [a]'s wind outlook while the setting is on (one saved before it was turned off isn't shown). */
    private fun shownOutlook(a: ConditionsArea): ForecastGrid? = if (windOutlook) a.outlook else null

    private fun setPlaying(value: Boolean) {
        if (playing == value) return
        playing = value
        ticker.removeCallbacks(play)
        playButton.text = if (value) PAUSE else PLAY
        playButton.contentDescription = if (value) "Pause" else "Play the forecast"
        playWaits = 0
        showBackButton()
        if (value) ticker.postDelayed(play, TimeLine.delayMillis(playSpeed))
    }

    /** The back button: the play speed while playing ("2x"), else a step back. */
    private fun showBackButton() {
        backButton.text = if (playing) "${playSpeed}x" else BACK
        backButton.contentDescription = if (playing) "Play speed ${playSpeed}x: tap for ${TimeLine.nextSpeed(playSpeed)}x" else "An hour earlier"
    }

    // Values box --------------------------------------------------------------------

    private fun updateBox() {
        fillBox()
        // What the box says changed. When that happens while the screen is being laid out (a camera
        // move does it), Android keeps the box at its old size and the new words are cut off: so
        // it's measured afresh straight after.
        val says = buildString {
            append(box.visibility).append('|').append(boxTitle.text).append('|').append(boxWarning.visibility).append(boxWarning.text)
            for (row in boxRows) append('|').append(row.view.visibility).append(row.text.text)
        }
        if (says == boxSaid) return
        boxSaid = says
        box.removeCallbacks(remeasureBox)
        box.post(remeasureBox)
    }

    private var boxSaid = ""
    private val remeasureBox = Runnable {
        fun fresh(view: View) {
            view.forceLayout()
            if (view is ViewGroup) for (i in 0 until view.childCount) fresh(view.getChildAt(i))
        }
        fresh(box)
        box.requestLayout()
    }

    private fun fillBox() {
        val map = mapHolder.map
        val target = map?.cameraPosition?.target
        // While navigating, the navigation display already fills the top of the chart.
        if (!boxShown || map == null || callbacks.isNavigating()) {
            box.visibility = View.GONE
            return
        }
        box.visibility = View.VISIBLE
        val time = timeMillis
        val format = NavFormat(units())
        val loaded = listOfNotNull(area, spotArea)
        // Sea, by OpenStreetMap's coastline where it's saved (else the satellite's, else the forecast's),
        // with values to show.
        val hasSea = { a: ConditionsArea, lat: Double, lng: Double ->
            val sea = coastline.isSea(lat, lng)
            sea != false && values(a, lat, lng, time, format, sea, shownOutlook(a)).any { it.row !in SKY_ROWS }
        }
        val boat = spot()
        // The map layer on, the crosshair over sea with data: everything there. Otherwise the boat (or
        // the set spot): its own reading, or the nearest sea when it's on land. Whatever is saved
        // shows, old or not, while anything downloads.
        val atCrosshair = if (shown && target != null) {
            WeatherReadings.best(loaded, target.latitude, target.longitude, time, nearest = false, hasSea = hasSea)
        } else null
        val reading = atCrosshair ?: boat?.let { b -> boatReading(loaded, b, time, hasSea) }
        if (reading == null) {
            boxTitle.text = when (val st = engine.state) {
                is WeatherState.Working -> "Sea conditions · downloading…"
                is WeatherState.Waiting -> "Sea conditions · ${st.reason}"
                else -> when {
                    boat == null && followGps -> "Sea conditions · waiting for the GPS"
                    keepUpdated && !online() -> "Sea conditions · none saved here (offline)"
                    engine.noSeaInReach -> "Sea conditions · no sea within ${SpotBlock.RINGS_KM.last().toInt()} km"
                    else -> "Sea conditions · tap to set up"
                }
            }
            boxRows.forEach { it.view.visibility = View.GONE }
            boxWarning.visibility = View.GONE
            boxSource.visibility = View.GONE
            showFreshness(null)
            return
        }
        val a = reading.area
        val source = boxSourceOf(a)
        boxSource.text = source
        boxSource.visibility = if (source == null) View.GONE else View.VISIBLE
        val lat = reading.lat
        val lng = reading.lng
        val wanted: Set<String>?
        if (reading === atCrosshair) {
            wanted = if (boxOpen) null else setOfNotNull("Wind", rowNameOf(colour))
            boxTitle.text = "At the crosshair · " + if (live) "now" else clock(time) + zoneTag(time)
        } else {
            wanted = if (boxOpen) null else setOfNotNull("Wind", rowNameOf(colour).takeIf { shown })
            boxTitle.text = (
                if (reading.distanceKm >= 0.5) String.format(Locale.US, if (reading.distanceKm < 10) "Nearest sea, %.1f km" else "Nearest sea, %.0f km", reading.distanceKm)
                else if (followGps) "At the boat" else "At your spot"
                ) + " · " + if (live) "now" else clock(time) + zoneTag(time)
        }
        showFreshness(a)
        // The card already says when the layer's area is old.
        if (shown && a === area) boxWarning.visibility = View.GONE
        else showWarning(boxWarning, a, kinds = if (boxOpen) a.satellites.keys.filter { it in SatelliteKind.observed } else emptyList())
        // Wind first (it's what the box shows closed), then the rest in a fixed order.
        // The tide at the same time, from the tides on the chart (not the crosshair's own: the tide spot's).
        val tide = if (wanted == null) callbacks.tideAt(time)?.let { Value(null, it.text, "Tide", spoken = it.spoken) } else null
        val values = (values(a, lat, lng, time, format, coastline.isSea(lat, lng), shownOutlook(a)) + listOfNotNull(tide))
            .filter { wanted == null || it.row in wanted }
            .sortedBy { ROW_ORDER.indexOf(it.row).let { i -> if (i < 0) ROW_ORDER.size else i } }
        val bearing = map.cameraPosition.bearing
        // The line of what's drawn over the colours, outlined.
        val overRow = if (shown) OverLayer.overRow(
            over, colour, directionStyle != DirectionStyle.NONE && a.forecast != null, rowNameOf(colour), SatelliteKind.SEA_TEMP in a.satellites
        ) else null
        boxRows.forEachIndexed { i, row ->
            val value = values.getOrNull(i)
            if (value == null) {
                row.view.visibility = View.GONE
                return@forEachIndexed
            }
            row.view.visibility = View.VISIBLE
            row.layer = layerOfRow(value.row, a)
            // The showing layer's own line (chlorophyll and the temperature breaks are the Sea line's).
            val showing = shown && row.layer != null && value.row == rowNameOf(colour)
            // "1 of 2" on it while its map is one of several, so it's clear another tap shows the next.
            val cycle = if (showing) rowCycle(value.row, a) else emptyList()
            val step = BoxCycle.label(cycle, colour)
            // While one of the line's maps shows, only its reading: the line names what the map shows.
            val alone = if (showing) BoxCycle.textFor(value.parts, colour) else null
            row.showText(alone ?: value.text, step)
            row.view.contentDescription = (alone ?: value.spoken) + when {
                step != null && BoxCycle.next(cycle, colour) != null -> ". Map $step: tap again for the next"
                step != null -> ". Map $step: tap again to hide it"
                row.layer != null -> ". Tap to show it on the map"
                else -> ""
            } + if (value.row == overRow) ". Over the colours" else ""
            row.from = a
            row.name = value.row
            row.highlight(showing, over = value.row == overRow)
            row.showIcon(value.icon)
            if (value.icon != null) {
                row.arrow.visibility = View.VISIBLE
                row.arrow.rotation = 0f
            } else if (value.towardsDegrees == null) {
                row.arrow.visibility = View.INVISIBLE
            } else {
                row.arrow.visibility = View.VISIBLE
                // As it points on the chart, which may be turned.
                row.arrow.rotation = (value.towardsDegrees - bearing).toFloat()
            }
        }
        if (values.isEmpty()) {
            val forecast = a.forecast
            boxTitle.text = if (forecast != null && time > forecast.endMillis + ForecastGrid.HOUR_MS) "The forecast has run out: update it"
            else "Sea conditions · nothing at this time"
        }
    }

    /** The last boat reading worked out, and what for: the box is updated on every map move. */
    private var boatReadingCache: Pair<String, WeatherReadings.Reading?>? = null

    /** What the box shows for the boat: its own reading, or on land the nearest sea (remembered until something changes). */
    private fun boatReading(
        loaded: List<ConditionsArea>, b: Pair<Double, Double>, time: Long, hasSea: (ConditionsArea, Double, Double) -> Boolean
    ): WeatherReadings.Reading? {
        val key = loaded.joinToString { "${it.id}:${it.fetchedMillis}:${it.satellites.size}" } +
            String.format(Locale.US, "|%.4f,%.4f|%d|%b", b.first, b.second, time / (15 * 60_000L), coastline.isSea(b.first, b.second))
        boatReadingCache?.takeIf { it.first == key }?.let { return it.second }
        val r = WeatherReadings.best(loaded, b.first, b.second, time, nearest = false, hasSea = hasSea)
            // On land (at the ramp, on an island): the nearest water by the coastline, read there.
            ?: nearestSeaByCoast(loaded, b)?.let { sea ->
                WeatherReadings.best(loaded, sea.first, sea.second, time, nearest = false, hasSea = hasSea)?.let { r ->
                    r.copy(distanceKm = au.opendepth.app.nav.NavGeo.distanceM(b.first, b.second, r.lat, r.lng) / 1000)
                }
            }
            // Without a coastline to tell: the nearest forecast point at sea.
            ?: WeatherReadings.best(loaded, b.first, b.second, time, hasSea = hasSea)
            ?: engine.nearestSeaFor(b)?.let { sea ->
                WeatherReadings.best(loaded, sea.first, sea.second, time, hasSea = hasSea)?.let { r ->
                    r.copy(distanceKm = au.opendepth.app.nav.NavGeo.distanceM(b.first, b.second, r.lat, r.lng) / 1000)
                }
            }
        boatReadingCache = key to r
        return r
    }

    /**
     * The nearest sea to a point on land, by the coastline. (The nearest forecast point at sea can
     * be 30 km off: a boat at the ramp read "nearest sea, 32 km".) From the area's sea mask, which
     * is worked out in the background the first time it's wanted; null until then.
     */
    private fun nearestSeaByCoast(loaded: List<ConditionsArea>, b: Pair<Double, Double>): Pair<Double, Double>? {
        val a = loaded.firstOrNull { it.contains(b.first, b.second) } ?: return null
        val sea = areaSea?.takeIf { it.first == blockKey(a) }
        if (sea == null) {
            if (!areaSeaWanted) {
                areaSeaWanted = true
                scope.launch {
                    try {
                        withContext(work) { areaSeaFor(a) }
                    } finally {
                        areaSeaWanted = false
                    }
                    boatReadingCache = null
                    updateBox()
                }
            }
            return null
        }
        // Water by the exact coastline too, or the box would have nothing to read there.
        return sea.second?.nearestSea(b.first, b.second, WeatherReadings.SHORE_KM) { lat, lng -> coastline.isSea(lat, lng) != false }
    }

    private var areaSeaWanted = false

    /**
     * Where the spot's area is kept: the spot (the boat, or the set spot), or while there's no
     * position, the middle of what's saved for it.
     */
    private fun spotTarget(): Pair<Double, Double>? =
        spot() ?: spotArea?.let { (it.south + it.north) / 2 to (it.west + it.east) / 2 }

    /** An area was saved by the engine: shown straight away where it belongs. */
    private fun onSaved(saved: ConditionsArea, isSpot: Boolean) {
        // The very first download: show it on the map, so it's clear it worked. Once only:
        // after that the layer stays as the user leaves it.
        if (!preferences.contains(KEY_SHOWN) && saved.forecast != null) {
            if (!preferences.contains(KEY_COLOUR)) {
                colour = ColourChoice.WIND
                preferences.edit().putString(KEY_COLOUR, colour.name).apply()
            }
            area = saved
            areaId = saved.id
            setShown(true, byUser = false)
        }
        val current = area
        // The map shows it when it's what's on the map, or the spot's and nothing else is shown.
        if (current == null || current.id == saved.id || (isSpot && !shown)) {
            area = saved
            areaId = saved.id
            preferences.edit().putString(KEY_AREA, saved.id).apply()
            lastPictureKey = null
            scaleCache = null
            maskCache = null
            // The lines too: a satellite-only update keeps the forecast's download time, which their key goes by.
            contourCache = null
            // And a drawing of the old data under way is redone, not left to finish.
            drawingKey = null
        }
        if (shown && area?.id == saved.id) redraw() else updateBox()
        callbacks.creditsChanged()
        refreshDialog()
    }

    /** A download finished: messages for one the user asked for; the first ever shows on the map. */
    private fun onFinished(result: ConditionsArea?, problems: List<String>, userAsked: Boolean, note: String?, alreadyLatest: Boolean) {
        if (result == null) {
            if (userAsked) callbacks.toast("Couldn't get the sea conditions. " + problems.joinToString(" "))
            updateBox()
            refreshDialog()
            return
        }
        if (userAsked) {
            coastAsked = true
            val where = if (result.id == SPOT_ID) SPOT_NAME else result.name
            val saved = when {
                // Nothing newer was out: no download was spent on the same forecast.
                alreadyLatest && problems.isEmpty() -> "$where already has the latest forecast. Nothing newer is out yet."
                problems.isEmpty() -> "Sea conditions saved for $where."
                else -> "Saved ${result.name}, but: " + problems.joinToString(" ")
            }
            callbacks.toast(listOfNotNull(saved, note).joinToString(" "))
            if (result.id != SPOT_ID) live = true
        }
        if (userAsked && result.id != SPOT_ID) {
            area = result
            areaId = result.id
            preferences.edit().putString(KEY_AREA, result.id).apply()
            lastPictureKey = null
            if (!shown) setShown(true) else redraw()
        }
        updateBox()
        removeOldAreas()
        refreshDialog()
    }

    /** Working internet, asked of the phone at most every few seconds (this runs as the map moves). */
    private fun online(): Boolean {
        val now = System.currentTimeMillis()
        if (now - onlineAt > ONLINE_CHECK_MS) {
            onlineNow = callbacks.isOnline()
            onlineAt = now
            if (!onlineNow) wasOffline = true
        }
        return onlineNow
    }

    /** [view] shows a note when [a] is old saved data (offline, or not updated for a while); hidden otherwise. */
    /**
     * The notes under the card or in the box for [a] ([SourceHealth]): the backup forecast, old data,
     * why an update waits, and the sources of [kinds] (satellite pictures on show) that are down or old.
     */
    private fun showWarning(view: TextView, a: ConditionsArea, extra: String? = null, kinds: Collection<SatelliteKind> = emptyList()) {
        val now = System.currentTimeMillis()
        val online = online()
        val note = (listOfNotNull(extra) + SourceHealth.notes(
            a, satellitesRetry(a), now, online, engine.state, a.id == SPOT_ID, kinds.takeIf { withSatellite }.orEmpty(), ::day,
            staleNote(a.fetchedMillis, now, online)
        )).joinToString("\n").ifEmpty { null }
        view.text = note.orEmpty()
        view.visibility = if (note == null) View.GONE else View.VISIBLE
    }

    // The spot --------------------------------------------------------------------

    /**
     * Where the spot is now: the boat when following the GPS (this app's
     * latest fix, or the phone's last known position before that), else the
     * set point. Null while there's no position at all.
     */
    private fun spot(): Pair<Double, Double>? =
        if (followGps) gpsFix ?: lastKnown() else fixedSpot

    private var lastKnownAt = 0L
    private var lastKnownValue: Pair<Double, Double>? = null

    /** The phone's last known position, asked at most every half minute (this runs as the map moves). */
    private fun lastKnown(): Pair<Double, Double>? {
        val now = System.currentTimeMillis()
        if (now - lastKnownAt > LAST_KNOWN_MS) {
            lastKnownValue = callbacks.lastKnownPosition()
            lastKnownAt = now
        }
        return lastKnownValue
    }

    private fun spotLabel(): String =
        if (followGps) "Following the GPS" else fixedSpot?.let { (lat, lng) -> defaultName(lat, lng, lat, lng) } ?: "Not set"

    /** The box line ([Value.row]) that shows [layer]. */
    private fun rowNameOf(layer: ColourChoice): String? = when (layer) {
        ColourChoice.WIND -> "Wind"
        ColourChoice.CURRENT -> "Current"
        ColourChoice.WAVES -> "Waves"
        ColourChoice.SWELL -> "Swell"
        ColourChoice.SEA_TEMP_SATELLITE, ColourChoice.SEA_TEMP_BREAKS, ColourChoice.SEA_TEMP_FORECAST, ColourChoice.CHLOROPHYLL,
        ColourChoice.SEA_TEMP_BLEND, ColourChoice.SEA_TEMP_HOURLY -> "Sea"
        ColourChoice.TEMP_BELOW -> "Depth"
        ColourChoice.SEA_LEVEL, ColourChoice.SALINITY, ColourChoice.WATER_CLARITY -> "Water"
        ColourChoice.NONE -> null
    }

    /** What tapping a box line shows on the map. */
    private fun layerOfRow(name: String, a: ConditionsArea): ColourChoice? = when (name) {
        "Wind" -> ColourChoice.WIND
        "Current" -> ColourChoice.CURRENT
        "Waves" -> ColourChoice.WAVES
        "Swell" -> ColourChoice.SWELL
        // The first of the line's maps: another tap steps on ([boxStep]).
        "Sea" -> rowCycle(name, a).firstOrNull()
        // Keeps the layer showing when it's one of this line's.
        "Depth" -> ColourChoice.TEMP_BELOW
        "Water" -> rowCycle(name, a).firstOrNull()
        else -> null
    }

    /**
     * Keeps the area round the spot downloaded: when online, if there's none,
     * it's older than the update interval, or the spot has moved out of its middle.
     */
    private fun freshnessOf(a: ConditionsArea): ConditionsPolicy.Freshness = ConditionsPolicy.freshness(
        a, engine.latestRun, System.currentTimeMillis(), engine.isWorkingOn(a.id), engine.runSeen(a.id)
    )

    /** The pictures whose server failed at [a]'s last try; none while satellite maps are off. */
    private fun satellitesRetry(a: ConditionsArea): Set<SatelliteKind> = if (withSatellite) engine.satellitesRetry(a.id) else emptySet()

    /** Only a satellite source of [a]'s is down or old ([SourceHealth.satelliteDown]). */
    private fun satelliteDown(a: ConditionsArea): Boolean =
        withSatellite && SourceHealth.satelliteDown(a.satellites, satellitesRetry(a), System.currentTimeMillis(), online())

    /** The box's dot for [a]: green, amber or red; hidden with nothing on show. */
    private fun showFreshness(a: ConditionsArea?) {
        dotArea = a
        if (a == null) {
            boxDot.visibility = View.GONE
            return
        }
        val state = freshnessOf(a)
        // Up to date, but a satellite source is down or old: amber, not red (the forecast is fine).
        val satelliteDown = state == ConditionsPolicy.Freshness.CURRENT && satelliteDown(a)
        (boxDot.background as? GradientDrawable)?.setColor(
            when (state) {
                ConditionsPolicy.Freshness.CURRENT -> if (satelliteDown) UPDATING_COLOUR else FRESH_COLOUR
                ConditionsPolicy.Freshness.UPDATING -> UPDATING_COLOUR
                ConditionsPolicy.Freshness.OUT_OF_DATE -> OLD_COLOUR
            }
        )
        boxDot.contentDescription = when (state) {
            ConditionsPolicy.Freshness.CURRENT -> if (satelliteDown) "Forecast up to date; a satellite source is down" else "Up to date"
            ConditionsPolicy.Freshness.UPDATING -> "Updating"
            ConditionsPolicy.Freshness.OUT_OF_DATE -> "Out of date: tap to update"
        }
        boxDot.visibility = View.VISIBLE
    }

    /** Tapping the dot: says how fresh the data is, and updates it when it's out of date. */
    private fun freshnessTapped() {
        val a = dotArea ?: return
        val now = System.currentTimeMillis()
        val age = "forecast downloaded ${ago(a.fetchedMillis, now)}"
        when (freshnessOf(a)) {
            ConditionsPolicy.Freshness.UPDATING -> callbacks.toast("Updating the sea conditions…")
            ConditionsPolicy.Freshness.CURRENT -> callbacks.toast(
                "Up to date: $age" + (SourceHealth.satelliteNotes(a.satellites, satellitesRetry(a), now, online(), SatelliteKind.observed, ::day)
                    .takeIf { satelliteDown(a) && it.isNotEmpty() }?.joinToString("\n", prefix = "\n").orEmpty())
            )
            ConditionsPolicy.Freshness.OUT_OF_DATE -> when {
                !online() -> callbacks.toast("Out of date ($age). No internet: it updates when you're back online")
                a.id == SPOT_ID -> {
                    callbacks.toast("Out of date ($age): updating")
                    engine.setSpot(spotTarget())
                    engine.evaluate(userAsked = true)?.let { callbacks.toast(it) }
                }
                else -> {
                    callbacks.toast("Out of date ($age): updating")
                    engine.downloadArea(a.south, a.west, a.north, a.east, a.id, userAsked = true)?.let { callbacks.toast(it) }
                }
            }
        }
        updateBox()
    }

    /**
     * Removes saved areas that are of no more use: forecasts that ran out
     * days ago, and older copies wholly covered by a newer download (the
     * spot's area is replaced by each update instead, never removed here).
     */
    private fun removeOldAreas() {
        scope.launch {
            val removed = withContext(work) {
                val now = System.currentTimeMillis()
                ConditionsPolicy.toRemove(store.summaries(), SPOT_ID, now).onEach { (summary, reason) ->
                    store.delete(summary.id)
                    preferences.edit().remove(KEY_SATELLITES_AT + summary.id)
                        .remove(WeatherEngine.KEY_SATELLITES_TRIED + summary.id)
                        .remove(WeatherEngine.KEY_OUTLOOK_AT + summary.id).remove(WeatherEngine.KEY_OUTLOOK_TRIED + summary.id)
                        .remove(WeatherEngine.KEY_OUTLOOK_FAILS + summary.id).apply()
                    DiagnosticLog.log(TAG, "removed ${summary.name}: " + if (reason == ConditionsPolicy.Reason.EXPIRED) "its forecast ran out" else "a newer download covers it")
                }.also {
                    // The coastline goes with the last area that needed it.
                    if (it.isNotEmpty()) coastline.prune(store.summaries().map { s -> doubleArrayOf(s.south, s.west, s.north, s.east) })
                }
            }
            if (removed.any { it.first.id == area?.id }) {
                area = null
                showNewestHere()
            }
            if (removed.isNotEmpty()) refreshDialog()
        }
    }

    /**
     * The map shows the newest saved data where it's looking: panning into
     * water another (newer) area covers switches to that one, online or not.
     */
    private fun showNewestHere() {
        if (!shown) return
        val target = mapHolder.map?.cameraPosition?.target ?: return
        val summaries = store.cachedSummaries() ?: return
        val newest = ConditionsPolicy.newestCovering(target.latitude, target.longitude, summaries) ?: return
        val current = area
        if (current != null && newest.id == current.id) return
        if (current != null && current.contains(target.latitude, target.longitude) && newest.fetchedMillis <= current.fetchedMillis) return
        scope.launch {
            val loaded = withContext(work) { store.load(newest.id) } ?: return@launch
            if (!shown) return@launch
            DiagnosticLog.log(TAG, "map now shows ${loaded.name}, the newest data here")
            area = loaded
            areaId = loaded.id
            preferences.edit().putString(KEY_AREA, loaded.id).apply()
            scaleCache = null
            redraw()
            callbacks.creditsChanged()
        }
    }

    private fun setSpot() {
        val options = listOf("Follow the GPS", "Choose on the map")
        panels.showChoicePanel("Spot", options, if (followGps) 0 else 1) { i ->
            if (i == 0) {
                followGps = true
                if (gpsFix == null) callbacks.startGps()
                spotChanged()
            } else {
                startPicking()
            }
        }
    }

    /** Puts the map in charge of choosing: the sheet closes and a banner says what to do. */
    private fun startPicking() {
        dialog?.dismiss()
        picking = true
        // Start from the current spot, so "set" without moving keeps it.
        fixedSpot?.let { (lat, lng) ->
            mapHolder.map?.animateCamera(org.maplibre.android.camera.CameraUpdateFactory.newLatLng(LatLng(lat, lng)))
        }
        pickBanner.visibility = View.VISIBLE
    }

    private fun endPicking(set: Boolean) {
        if (!picking) return
        picking = false
        pickBanner.visibility = View.GONE
        if (!set) return
        val target = mapHolder.map?.cameraPosition?.target ?: return
        followGps = false
        fixedSpot = target.latitude to target.longitude
        preferences.edit().putString(KEY_SPOT, String.format(Locale.US, "%.5f,%.5f", target.latitude, target.longitude)).apply()
        spotChanged()
        callbacks.toast("Spot set")
    }

    private fun spotChanged() {
        preferences.edit().putBoolean(KEY_SPOT_GPS, followGps).apply()
        engine.setSpot(spotTarget())
        updateBox()
        refreshDialog()
    }

    /** Shown while choosing the spot on the map. */
    private val pickBanner: LinearLayout by lazy {
        LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = activity.roundedBackground(0xF0111827.toInt(), palette.accent, 14, strokeWidthDp = 2)
            setPadding(activity.dp(14), activity.dp(10), activity.dp(14), activity.dp(10))
            elevation = activity.dp(6).toFloat()
            visibility = View.GONE
            isClickable = true
            addView(TextView(activity).apply {
                text = "Choose the spot"
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.primaryText)
            })
            addView(TextView(activity).apply {
                text = "Move the map so the crosshair is on the spot, then tap Set."
                textSize = 13f
                setTextColor(palette.secondaryText)
            })
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(Button(activity).apply {
                text = "Cancel"
                isAllCaps = false
                applySecondaryStyle(palette)
                setOnClickListener { endPicking(set = false) }
            }, LinearLayout.LayoutParams(0, activity.dp(46), 1f))
            row.addView(Button(activity).apply {
                text = "Set"
                isAllCaps = false
                applyPrimaryStyle(palette)
                setOnClickListener { endPicking(set = true) }
            }, LinearLayout.LayoutParams(0, activity.dp(46), 1f).apply { marginStart = activity.dp(8) })
            addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = activity.dp(8)
            })
        }
    }

    // Settings sheet ---------------------------------------------------------------

    fun show() {
        if (picking) endPicking(set = false)
        // The list of saved areas is read off the main thread, then the sheet fills in.
        if (store.cachedSummaries() == null) {
            scope.launch {
                withContext(Dispatchers.IO) { store.summaries() }
                refreshDialog()
            }
        }
        dialog?.dismiss()
        val body = panels.body()
        dialogBody = body
        fill(body)
        dialog = panels.showPanel("Sea conditions", body, onDismiss = {
            dialog = null
            dialogBody = null
        })
    }

    // Good-weather alerts ---------------------------------------------------------

    private fun alertLabel(r: AlertRules): String {
        if (!r.enabled) return "Off: tell me when wind and waves suit me"
        val u = units()
        val days = when (r.weekdays) {
            AlertRules.ALL_DAYS -> "any day"
            AlertRules.WEEKENDS -> "weekends"
            else -> r.weekdays.sorted().joinToString(", ") { DAY_NAMES[it - 1] }
        }
        val where = when (r.places.size) {
            0 -> "your spot"
            1 -> r.places[0].name
            else -> "${r.places.size} places"
        }
        return "On for $where: wind ≤ ${u.wind.format(r.windMaxKn)}, waves ≤ ${wavesText(r.waveMaxM)}, ${r.minHours} h+, $days"
    }

    private fun hourText(h: Int) = String.format(Locale.US, "%02d:00", h)

    /** Set hours are in the zone times are shown in: it is said when that isn't the phone's. */
    private fun hoursLabel(r: AlertRules) =
        "${r.fromHour?.let { hourText(it) } ?: "Sunrise"} to ${r.toHour?.let { hourText(it) } ?: "sunset"}" +
            (DisplayTime.tag()?.takeIf { r.fromHour != null || r.toHour != null }?.let { " ($it)" } ?: "")

    private fun saveLabel(mode: String) = when (mode) {
        AlertRules.SAVE_WIFI -> "On Wi-Fi only"
        AlertRules.SAVE_OFF -> "Off"
        else -> "Yes, on any connection"
    }

    /** Notifications this app may post: off, the alert can't say anything. */
    private fun notificationsAllowed() = androidx.core.app.NotificationManagerCompat.from(activity).areNotificationsEnabled()

    /** A plain account of the forecast for whoever wonders why it's "only" every six hours. */
    private fun showHowItWorks() {
        val body = panels.body()
        fun part(title: String, text: String) {
            body.addView(panels.sectionHeader(title))
            body.addView(TextView(activity).apply {
                this.text = text
                textSize = 14f
                setTextColor(palette.primaryText)
                setLineSpacing(activity.dp(3).toFloat(), 1f)
                setPadding(activity.dp(2), 0, activity.dp(2), activity.dp(4))
            })
        }
        part(
            "WHERE IT COMES FROM",
            "Weather centres run computer models of the wind and the sea. SeaBathy shows their forecasts, free, through " +
                "Open-Meteo: wind from ECMWF (Europe), NOAA (USA) or DWD (Germany), whichever covers your waters best; " +
                "waves, swell and currents from Météo-France and Copernicus Marine."
        )
        part(
            "HOW OFTEN IT CHANGES",
            "The centres bring out a new wind forecast every 6 hours, waves every 12 and currents once a day. That " +
                "schedule is theirs, not the app's. Each forecast runs hour by hour for days ahead, so what you see stays " +
                "current in between; a new one only refines it."
        )
        part(
            "WHAT THE APP DOWNLOADS",
            "Online, it checks every ${RUN_CHECK_MS / 60_000} minutes whether anything newer is out, and downloads only what has " +
                "changed, for ${SPOT_RADIUS_KM.roundToInt()} km round your spot. Nothing newer, nothing downloaded. It's all saved on " +
                "the phone, so it works offline."
        )
        part(
            "SATELLITE MAPS",
            "Sea temperature, its breaks, chlorophyll, sea level and salinity are measured by satellites: one picture a day, " +
                "usually 2 to 5 days old by the time it's published. They don't change with the forecast, so the time slider is hidden while " +
                "one shows; the card says which day it is of. Temperature at depth is an ocean model's estimate for today. " +
                "Front lines are worked out on the phone from the saved temperature and chlorophyll pictures: one line along " +
                "the sharpest change, graded major, medium or minor by how much the water differs across it (labelled on " +
                "majors), so they are of the satellite's day and don't follow the slider. The eddy forecast, when on, follows " +
                "each eddy on the sea level map through the Copernicus Marine ocean model's next 7 days (dashed paths, marked " +
                "+3 d and +7 d): a guide only, as eddies can stall, split or merge. Chlorophyll comes from Copernicus " +
                "Marine's daily map with the gaps clouds leave filled in, or NOAA's 5-day blend when that can't be had. " +
                "No open service gives chlorophyll hour by hour: one map a day is the most there is. Where currents meet, " +
                "when on, follows the surface water back 3 days through the same ocean model's daily currents and draws " +
                "lime dashed lines where it has been drawn together: of the time bar's day on forecast maps (changing once " +
                "a day), today's on the others. For a day without the model's currents saved, the forecast's own currents " +
                "stand in, from about when it was downloaded on. A guide only. " +
                "Sea temperature, day and night is NOAA's daily blend of day and night passes from many satellites, corrected " +
                "for the day's warming, with no gaps (5 km): it covers Australia. ${HourlySeaTemp.WHERE} Where they reach, " +
                "the latest hourly passes show the newest clear value of each spot over the last 6 hours, fetched once an hour " +
                "while that map shows; cloud leaves gaps, so no breaks, fronts or temperature lines are drawn from them."
        )
        part(
            "DIRECTION",
            "The moving lines and arrows show where the wind or water is going. The values box says where the wind and " +
                "waves come from, as marine forecasts do."
        )
        part(
            "THE FREE LIMIT",
            "The free service allows each internet connection a set number of requests a day. Normal use takes a small " +
                "part of it. If it's ever reached, a backup forecast from NOAA (coarser, and without currents) fills in " +
                "until the main one is back."
        )
        part(
            "HOW FAR TO TRUST IT",
            "A forecast is a model's best estimate, not a measurement. The next day or two are the most reliable, and " +
                "close to shore the real wind can differ. The wind outlook past the forecast's days (to day 16, when on) is " +
                "coarser, every 3 hours, and a rough guide only. Check the official marine forecast and warnings before you go."
        )
        panels.showPanel("How the forecast works", body)
    }

    /** The alert's settings: places, limits, hours, days, and saving the forecast. */
    private fun showAlerts() {
        val r = ConditionsAlerts.load(preferences)
        val u = units()
        fun update(new: AlertRules) {
            ConditionsAlerts.save(activity, preferences, new)
            store.forget(ConditionsAlerts.AREA_PREFIX)
            if (new.enabled && !r.enabled && android.os.Build.VERSION.SDK_INT >= 33) {
                androidx.core.app.ActivityCompat.requestPermissions(activity, arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 41)
            }
            refreshDialog()
            showAlerts()
        }
        val body = panels.body()
        body.addView(panels.caption(
            "Every ${ConditionsAlerts.CHECK_HOURS} hours Android wakes a small check for a few seconds (the app doesn't run, " +
                "so it costs next to no battery) that looks at the forecast for your places. It tells you when a day looks " +
                "good, and when one stops looking good, with a short breakdown. Nothing is sent between 9 pm and 7 am.",
            topPaddingDp = 0
        ))
        panels.addRow(body, panels.row("Alert", if (r.enabled) "On" else "Off") { update(r.copy(enabled = !r.enabled)) })
        if (r.enabled && !notificationsAllowed()) {
            panels.addRow(body, panels.row("Notifications are off", "Tap to allow them for SeaBathy, or the alert can't tell you") {
                runCatching {
                    activity.startActivity(
                        android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, activity.packageName)
                    )
                }
            })
        }

        body.addView(panels.sectionHeader("PLACES"))
        if (r.places.isEmpty()) {
            body.addView(panels.caption(
                "Add the water you go out on. Until you do, the alert checks your spot " +
                    "(${if (followGps) "the boat's last position" else "the spot you set"}).",
                topPaddingDp = 0
            ))
        }
        r.places.forEach { place ->
            panels.addRow(body, panels.row(place.name, "Within ${place.radiusKm.toInt()} km · tap to change") {
                val options = listOf("Show on the map", "Move or resize", "Rename", "Remove")
                panels.showChoicePanel(place.name, options, -1) { i ->
                    when (i) {
                        0 -> {
                            panels.dismissAll()
                            showAlertPlace(place.lat, place.lng, place.radiusKm)
                        }
                        1 -> pickAlertPlace(place)
                        2 -> nameAlertPlace(place.name) { name -> update(r.copy(places = r.places.map { if (it.id == place.id) it.copy(name = name) else it })) }
                        else -> panels.confirm("Remove ${place.name}?", "The alert stops checking it, and its saved forecast is removed.", "Remove") {
                            update(r.copy(places = r.places.filter { it.id != place.id }))
                        }
                    }
                }
            })
        }
        if (r.places.size < AlertRules.MAX_PLACES) {
            panels.addRow(body, panels.row("Add a place", "Choose it on the map, with how far round it to check") { pickAlertPlace(null) })
        }

        body.addView(panels.sectionHeader("GOOD MEANS"))
        panels.addRow(body, panels.row("Wind at most", u.wind.format(r.windMaxKn)) {
            val choices = if (u.wind == SeaSpeedUnit.BEAUFORT) BEAUFORT_WIND_LIMITS else listOf(5.0, 8.0, 10.0, 12.0, 15.0, 18.0, 20.0, 25.0)
            panels.showChoicePanel("Wind at most", choices.map { u.wind.format(it) }, tick(choices, r.windMaxKn, u)) { i -> update(r.copy(windMaxKn = choices[i])) }
        })
        panels.addRow(body, panels.row("Gusts at most", if (r.gustMaxKn > 0) u.wind.format(r.gustMaxKn) else "Any") {
            val choices = listOf(0.0) + if (u.wind == SeaSpeedUnit.BEAUFORT) BEAUFORT_GUST_LIMITS else listOf(10.0, 12.0, 15.0, 18.0, 20.0, 25.0, 30.0)
            panels.showChoicePanel("Gusts at most", choices.map { if (it > 0) u.wind.format(it) else "Any (no gust limit)" }, tick(choices, r.gustMaxKn, u)) { i ->
                update(r.copy(gustMaxKn = choices[i]))
            }
        })
        panels.addRow(body, panels.row("Waves at most", wavesText(r.waveMaxM)) {
            val choices = listOf(0.5, 0.75, 1.0, 1.25, 1.5, 2.0, 2.5, 3.0)
            panels.showChoicePanel("Waves at most", choices.map { wavesText(it) }, choices.indexOf(r.waveMaxM)) { i -> update(r.copy(waveMaxM = choices[i])) }
        })
        panels.addRow(body, panels.row("For at least", "${r.minHours} hours in a row") {
            val choices = listOf(2, 3, 4, 5, 6, 8)
            panels.showChoicePanel("For at least", choices.map { "$it hours" }, choices.indexOf(r.minHours)) { i -> update(r.copy(minHours = choices[i])) }
        })
        panels.addRow(body, panels.row("Between", hoursLabel(r)) {
            val starts = listOf<Int?>(null, 4, 5, 6, 7, 8, 9, 10)
            panels.showChoicePanel("From", starts.map { it?.let { h -> hourText(h) } ?: "Sunrise" }, starts.indexOf(r.fromHour)) { i ->
                val from = starts[i]
                val ends = listOf<Int?>(null, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20).filter { it == null || from == null || it >= from + 2 }
                panels.showChoicePanel("Until", ends.map { it?.let { h -> hourText(h) } ?: "Sunset" }, ends.indexOf(r.toHour)) { j ->
                    update(r.copy(fromHour = from, toHour = ends[j]))
                }
            }
        })
        panels.addRow(body, panels.row("Look ahead", "Today and the next ${r.daysAhead} days") {
            val choices = (1..7).toList()
            panels.showChoicePanel("Look ahead", choices.map { "Today and the next $it day${if (it == 1) "" else "s"}" }, choices.indexOf(r.daysAhead)) { i -> update(r.copy(daysAhead = choices[i])) }
        })
        val dayText = when (r.weekdays) {
            AlertRules.ALL_DAYS -> "Any day"
            AlertRules.WEEKENDS -> "Weekends"
            else -> r.weekdays.sorted().joinToString(", ") { DAY_NAMES[it - 1] }
        }
        panels.addRow(body, panels.row("Days", dayText) {
            val labels = listOf("Any day", "Weekends") + (1..7).map { d -> (if (d in r.weekdays && r.weekdays != AlertRules.ALL_DAYS) "✓ " else "") + DAY_NAMES_LONG[d - 1] }
            panels.showChoicePanel("Days (tap a day to add or remove it)", labels, -1) { i ->
                val days = when (i) {
                    0 -> AlertRules.ALL_DAYS
                    1 -> AlertRules.WEEKENDS
                    else -> {
                        val d = i - 1
                        val from = if (r.weekdays == AlertRules.ALL_DAYS) emptySet() else r.weekdays
                        (if (d in from) from - d else from + d).ifEmpty { AlertRules.ALL_DAYS }
                    }
                }
                update(r.copy(weekdays = days))
            }
        })

        body.addView(panels.sectionHeader("READY WHEN YOU OPEN THE APP"))
        panels.addRow(body, panels.row("Save the forecast when it looks good", saveLabel(r.saveForecast)) {
            val choices = listOf(AlertRules.SAVE_ANY, AlertRules.SAVE_WIFI, AlertRules.SAVE_OFF)
            panels.showChoicePanel("Save the forecast when it looks good", choices.map { saveLabel(it) }, choices.indexOf(r.saveForecast)) { i ->
                update(r.copy(saveForecast = choices[i]))
            }
        })
        body.addView(panels.caption(
            "When a day looks good, the check also saves the forecast for about 200 km round the place (no satellite " +
                "pictures), so it's on the map as soon as you tap the alert, even offline. Each place keeps one copy, " +
                "replaced each time, and old forecasts are removed by themselves 2 days after they run out.",
            topPaddingDp = 0
        ))

        panels.addRow(body, panels.row("Check now", "Look at the forecast straight away") {
            scope.launch {
                val now = System.currentTimeMillis()
                val result = withContext(Dispatchers.IO) { runCatching { ConditionsAlerts.check(preferences, now) } }
                val found = result.getOrNull()
                when {
                    result.isFailure -> callbacks.toast((result.exceptionOrNull() as? LimitReachedException)?.message ?: "Couldn't get the forecast: check the connection")
                    found == null -> callbacks.toast("Add a place first, or set a spot (Sea conditions → Spot)")
                    else -> {
                        // What's shown here counts as told, so the next notification brings only news.
                        ConditionsAlerts.remember(preferences, found.second)
                        val text = found.second.joinToString("\n\n") { (place, good) ->
                            place.name + "\n" + if (good.isEmpty()) "Nothing inside your limits in the next ${found.first.daysAhead} days"
                            else good.joinToString("\n") { ConditionsAlerts.line(it, u) }
                        }
                        panels.confirm("Good days coming up", text + "\n\nThe worst of the forecast across each place. Check it before you go.\n" + ConditionsAlerts.FORECAST_CREDIT,
                            confirmLabel = "OK", destructive = false) {}
                    }
                }
            }
        })
        body.addView(panels.caption(
            "The checks use about ${ConditionsAlerts.callsPerDay(r)} forecast calls a day (each point checked is one call " +
                "for the sea and one for the wind). Saving the forecast when a day looks good costs about 500 calls more, " +
                "at most once a day for each place. Always check the latest forecast and warnings.",
            topPaddingDp = 4
        ))
        alertsDialog?.dismiss()
        alertsDialog = panels.showPanel("Good-weather alert", body)
    }

    /** Chooses a place on the map ([editing]: moves or resizes that one), then names a new one. */
    private fun pickAlertPlace(editing: AlertPlace?) {
        val root = boundRoot ?: return
        val map = mapHolder.map ?: return
        panels.dismissAll()
        alertsDialog = null
        AlertPlacePicker(activity, root, map, onDone = { lat, lng, radiusKm ->
            val r = ConditionsAlerts.load(preferences)
            if (editing != null) {
                ConditionsAlerts.save(activity, preferences, r.copy(places = r.places.map {
                    if (it.id == editing.id) it.copy(lat = lat, lng = lng, radiusKm = radiusKm) else it
                }))
                showAlerts()
            } else {
                nameAlertPlace("Place ${r.places.size + 1}") { name ->
                    val place = AlertPlace(UUID.randomUUID().toString().take(8), name, lat, lng, radiusKm)
                    val now = ConditionsAlerts.load(preferences)
                    ConditionsAlerts.save(activity, preferences, now.copy(places = (now.places + place).take(AlertRules.MAX_PLACES)))
                    callbacks.toast("$name added")
                    showAlerts()
                }
            }
        }, onCancel = { showAlerts() }).show(editing?.let { it.lat to it.lng }, editing?.radiusKm)
    }

    private fun nameAlertPlace(current: String, onName: (String) -> Unit) {
        val body = panels.body()
        val input = panels.input {
            setText(current)
            setSingleLine(true)
            selectAll()
            hint = "Name, e.g. Home reef"
            filters = arrayOf(android.text.InputFilter.LengthFilter(40))
        }
        panels.addRow(body, input)
        lateinit var dialog: android.app.Dialog
        dialog = panels.showPanel("Name this place", body, actionLabel = "Save", onAction = {
            val name = input.text.toString().trim().ifEmpty { current }
            dialog.dismiss()
            onName(name)
        })
        input.requestFocus()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    /**
     * An alert's place on the map, from a tapped notification or the place list: the sea conditions
     * layer on, the map over the place, and the newest saved forecast there (the alert's check may
     * have just saved it).
     */
    fun showAlertPlace(lat: Double, lng: Double, radiusKm: Double) {
        store.forget(ConditionsAlerts.AREA_PREFIX)
        val b = boxAround(lat, lng, max(radiusKm * 1.5, 15.0))
        callbacks.showArea(GeoBounds(west = b[1], south = b[0], east = b[3], north = b[2]))
        scope.launch {
            val summaries = withContext(work) { store.summaries() }
            // Of the copies saved in the last day, the one reaching furthest (the alert's own reaches its
            // good days; My spot's may be newer but shorter); else the newest.
            val now = System.currentTimeMillis()
            val reaching = summaries.filter { lat in it.south..it.north && lng in it.west..it.east && now - it.fetchedMillis in 0..ALERT_COPY_FRESH_MS }
                .maxWithOrNull(compareBy<ConditionsStore.Summary>({ it.forecastUntilMillis ?: 0L }, { it.fetchedMillis }))
            val newest = reaching ?: ConditionsPolicy.newestCovering(lat, lng, summaries)
            val loaded = newest?.let { s -> withContext(work) { store.load(s.id) } }
            if (loaded != null) {
                area = loaded
                areaId = loaded.id
                preferences.edit().putString(KEY_AREA, loaded.id).apply()
                lastPictureKey = null
                scaleCache = null
            }
            if (!shown) setShown(true) else redraw()
            callbacks.creditsChanged()
            if (loaded == null) callbacks.toast("No forecast saved here yet: open Sea conditions to download it")
        }
    }

    private var alertsDialog: android.app.Dialog? = null

    /** Which of the alert's speed [choices] (knots) is [saved]: in Beaufort, the one of the same force. */
    private fun tick(choices: List<Double>, saved: Double, u: NavUnits): Int =
        if (u.wind != SeaSpeedUnit.BEAUFORT || saved <= 0) choices.indexOf(saved)
        else choices.indexOfFirst { it > 0 && SeaSpeedUnit.beaufort(it) == SeaSpeedUnit.beaufort(saved) }

    /** A wave height in the chosen unit: "1.5 m". */
    private fun wavesText(metres: Double): String {
        val u = units().waves
        return String.format(Locale.US, if (u.of(metres) < 10) "%.1f %s" else "%.0f %s", u.of(metres), u.label)
    }

    private fun refreshDialog() {
        dialogBody?.let { fill(it) }
    }

    private fun fill(body: LinearLayout) {
        body.removeAllViews()
        body.addView(panels.caption(
            "Wind, waves, swell and currents (tidal flow included) for up to 8 days, plus sea temperature and its " +
                "breaks, chlorophyll, sea level, salinity and water clarity from satellites, and temperature at depth from an ocean model. " +
                "Worldwide, and saved on the phone for use offline.",
            topPaddingDp = 8
        ))

        val summaries = store.cachedSummaries().orEmpty()
        panels.addRow(body, panels.row("Show on the map", if (shown) colour.label else "Off") {
            // The forecast's sea temperature isn't offered, but when the Sea line showed it, it's ticked as what shows.
            // The hourly passes only where they reach ([HourlySeaTemp]).
            val offered = HourlySeaTemp.mapChoices(MAP_CHOICES, (area ?: spotArea)?.let { (it.south + it.north) / 2 to (it.west + it.east) / 2 })
            val choices = if (shown && colour != ColourChoice.NONE && colour !in offered) offered + colour else offered
            val labels = listOf("Off") + choices.map { it.label }
            panels.showChoicePanel("Show on the map", labels, if (shown) choices.indexOf(colour) + 1 else 0) { i ->
                if (i == 0) {
                    setShown(false)
                } else if (area == null && spotArea == null && summaries.isEmpty()) {
                    callbacks.toast("Nothing downloaded yet: tap Update now")
                } else if (!(shown && colour == choices[i - 1])) {
                    // Picking what already shows keeps it: only a box line's second tap hides it.
                    toggleLayer(choices[i - 1])
                }
                refreshDialog()
            }
        })
        body.addView(panels.caption(
            "Or tap a line in the box on the chart. The Sea and Water lines step through their maps (it says \"1 of 2\"): " +
                "the Sea line sea temperature then chlorophyll, the Water line sea level, water clarity, then salinity; " +
                "after the last, a tap hides it. " +
                "Wind, current, waves and swell are forecasts: the time slider steps " +
                "through them, from 48 hours back (the forecast for hours gone, marked hindcast) to the last hour, with moving lines " +
                "for their direction. Under it: now, each day, and the days of the satellite pictures (tap a diamond). While " +
                "playing, ◀ sets the speed: 1x, 2x or 4x. The tide chip shows the tide at the time picked. The satellite maps are one picture each, of the day the " +
                "satellite saw (2 to 5 days ago), and temperature at depth is a model's for today: no slider with those, " +
                "unless a forecast's lines are over them (Over the colours, below, or a long press on a line in the box). " +
                "The box's Tide line is the tide at the time picked. " +
                "Temperature breaks are where warm and cold water meet, often where fish gather. " +
                "Front lines mark the sharpest temperature and chlorophyll changes, thicker the bigger the change. " +
                "Sea temperature, day and night is NOAA's daily blend of day and night passes, for every sea. " +
                "${HourlySeaTemp.WHERE} Where they reach, the latest hourly passes are offered too, fetched each hour while shown.",
            topPaddingDp = 0
        ))

        body.addView(panels.sectionHeader("SPOT"))
        panels.addRow(body, panels.row("Spot", spotLabel()) { setSpot() })
        panels.addRow(body, panels.row("Update automatically", autoLabel(autoHours)) {
            val choices = listOf(1, 0)
            panels.showChoicePanel("Update automatically", choices.map { autoLabel(it) }, if (keepUpdated) 0 else 1) { i ->
                autoHours = choices[i]
                preferences.edit().putInt(KEY_AUTO_HOURS, autoHours).apply()
                engine.checkRun(force = true)
                engine.setSpot(spotTarget())
                refreshDialog()
            }
        })
        body.addView(panels.caption(
            "Online, the app checks for a new forecast every ${RUN_CHECK_MS / 60_000} minutes and when you open it, and downloads " +
                "${SPOT_RADIUS_KM.roundToInt()} km round the spot when there is one. Each update replaces the last; " +
                "old copies and forecasts that ran out are removed. Offline, the latest saved data is shown.",
            topPaddingDp = 0
        ))
        panels.addRow(body, panels.row(if (downloading) "Downloading…" else "Update now", "${dayText(days)} of forecast" + if (withSatellite) " + satellite" else "") {
            if (downloading) return@row
            engine.setSpot(spotTarget())
            engine.evaluate(userAsked = true)?.let { callbacks.toast(it) }
        })
        panels.addRow(body, panels.row("How the forecast works", "Where it comes from and how often it changes") { showHowItWorks() })

        body.addView(panels.sectionHeader("ALERTS"))
        panels.addRow(body, panels.row("Good-weather alert", alertLabel(ConditionsAlerts.load(preferences))) { showAlerts() })

        body.addView(panels.sectionHeader("ON THE MAP"))
        panels.addRow(body, panels.row("Direction shown as", directionStyle.label) {
            val choices = DirectionStyle.entries
            panels.showChoicePanel("Direction shown as", choices.map { it.label }, choices.indexOf(directionStyle)) { i ->
                directionStyle = choices[i]
                preferences.edit().putString(KEY_STYLE, directionStyle.name).apply()
                redraw()
                refreshDialog()
            }
        })
        panels.addRow(body, panels.row("Over the colours", overLabel()) {
            val choices = OverChoice.entries
            panels.showChoicePanel("Over the colours", choices.map { it.label }, choices.indexOf(over)) { i ->
                setOver(choices[i])
                redraw()
                refreshDialog()
            }
        })
        body.addView(panels.caption(
            "A forecast's lines over a satellite map bring the time bar with them. A long press on a line of the values box puts it over the colours.",
            topPaddingDp = 0
        ))
        panels.addRow(body, panels.row("Values box on the chart", if (boxShown) "On: at the boat or spot; at the crosshair while a layer shows" else "Off") {
            boxShown = !boxShown
            preferences.edit().putBoolean(KEY_BOX, boxShown).apply()
            updateBox()
            refreshDialog()
        })
        panels.addRow(body, panels.row("Readings at marks", if (markReadings) "On: sea temperature, current and wind at waypoints, wrecks and artificial reefs on screen (zoomed in)" else "Off") {
            markReadings = !markReadings
            preferences.edit().putBoolean(KEY_MARK_READINGS, markReadings).apply()
            markQuery.forget()
            if (markReadings) refreshMarkLabels() else showMarks(MapLayerIds.EMPTY_GEOJSON, ++marksAsked)
            refreshDialog()
        })
        panels.addRow(body, panels.row("Sea temperature colours", temperatureRangeLabel()) { pickTemperatureRange() })
        panels.addRow(body, panels.row("Temperature lines", contourStepLabel()) { pickContourStep() })
        panels.addRow(body, panels.row("Target temperature band", targetBandLabel()) { pickTargetBand() })
        panels.addRow(body, panels.row("Eddy outlines", eddyMode.label) {
            val choices = EddyMode.entries
            panels.showChoicePanel("Eddy outlines", choices.map { it.label }, choices.indexOf(eddyMode)) { i ->
                eddyMode = choices[i]
                preferences.edit().putString(KEY_EDDIES, eddyMode.name).apply()
                redraw()
                refreshDialog()
            }
        })
        panels.addRow(body, panels.row("Eddy forecast", eddyForecastLabel()) {
            val choices = listOf(false, true)
            panels.showChoicePanel("Eddy forecast", listOf("Off", EDDY_FORECAST_ON), choices.indexOf(eddyForecast)) { i ->
                if (choices[i] == eddyForecast) return@showChoicePanel
                eddyForecast = choices[i]
                preferences.edit().putBoolean(KEY_EDDY_FORECAST, eddyForecast).apply()
                if (eddyForecast) {
                    // One kept from before it was turned off, days ago, is asked for again too (WeatherEngine.modelBehind).
                    val saved = (area ?: spotArea)?.satellites?.get(SatelliteKind.MODEL_SEA_LEVEL)
                        ?.let { !WeatherEngine.modelBehind(it, System.currentTimeMillis()) } == true
                    if (!withSatellite) callbacks.toast("Saved: it needs Satellite sea maps on, under Downloads")
                    else if (!saved) callbacks.toast("Saved: the next update gets the eddy forecast")
                    // The ocean model's sea level is due at once, not at the next day's round of pictures.
                    engine.turnedOn(WeatherEngine.Extra.EDDY_FORECAST)
                }
                redraw()
                refreshDialog()
            }
        })
        body.addView(panels.caption(
            "From the Copernicus Marine ocean model, one forecast a day. Eddies can stall, split or merge: a guide only.",
            topPaddingDp = 0
        ))
        panels.addRow(body, panels.row("Front lines", frontMode.label) {
            val choices = FrontMode.entries
            panels.showChoicePanel("Front lines", choices.map { it.label }, choices.indexOf(frontMode)) { i ->
                frontMode = choices[i]
                preferences.edit().putString(KEY_FRONTS, frontMode.name).apply()
                redraw()
                refreshDialog()
            }
        })
        panels.addRow(body, panels.row("Where currents meet", meetMode.label) {
            val choices = MeetMode.entries
            panels.showChoicePanel("Where currents meet", choices.map { it.label }, choices.indexOf(meetMode)) { i ->
                if (choices[i] == meetMode) return@showChoicePanel
                val wasOff = meetMode == MeetMode.OFF
                meetMode = choices[i]
                preferences.edit().putString(KEY_MEET, meetMode.name).apply()
                if (wasOff) {
                    val saved = (area ?: spotArea)?.satellites?.get(SatelliteKind.MODEL_CURRENT_U)
                        ?.let { !WeatherEngine.modelBehind(it, System.currentTimeMillis()) } == true
                    if (!withSatellite) callbacks.toast("Saved: it needs Satellite sea maps on, under Downloads")
                    else if (!saved) callbacks.toast("Saved: the next update gets the ocean model's currents")
                    // Its currents are due at once, not at the next day's round of pictures.
                    engine.turnedOn(WeatherEngine.Extra.CURRENTS_MEET)
                }
                redraw()
                refreshDialog()
            }
        })
        body.addView(panels.caption(
            "Lines the surface water has been drawn together along over the last 3 days: weed, foam and bait often gather there. " +
                "Worked out on the phone from the Copernicus Marine ocean model's daily currents (about 9 km). A guide only.",
            topPaddingDp = 0
        ))
        panels.addRow(body, panels.row("Temperature at depth", "${NavFormat(units()).depth(belowDepthM.toDouble())} down") {
            val choices = BELOW_DEPTHS
            val format = NavFormat(units())
            panels.showChoicePanel("How far down", choices.map { format.depth(it.toDouble()) }, choices.indexOf(belowDepthM)) { i ->
                if (choices[i] == belowDepthM) return@showChoicePanel
                belowDepthM = choices[i]
                preferences.edit().putInt(KEY_BELOW_DEPTH, belowDepthM).apply()
                refreshDialog()
                (area ?: spotArea)?.let { target ->
                    engine.downloadDepth(target.id)?.let { callbacks.toast(it) }
                } ?: callbacks.toast("Saved: the next download gets the temperature at that depth")
            }
        })
        val opacityLabel = panels.caption("Colour opacity ${(opacity * 100).roundToInt()}%", topPaddingDp = 4)
        body.addView(opacityLabel)
        body.addView(SeekBar(activity).apply {
            max = 100
            progress = (opacity * 100).roundToInt()
            contentDescription = "Colour opacity"
            progressTintList = ColorStateList.valueOf(palette.accent)
            thumbTintList = ColorStateList.valueOf(palette.accent)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    opacity = progress / 100f
                    opacityLabel.text = "Colour opacity $progress%"
                    applyOpacity()
                }

                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) {
                    preferences.edit().putFloat(KEY_OPACITY, opacity).apply()
                }
            })
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = activity.dp(6)
        })

        body.addView(panels.sectionHeader("DOWNLOADED AREAS"))
        if (summaries.isEmpty()) body.addView(panels.caption("None yet.", topPaddingDp = 0))
        val format = NavFormat(units())
        for (s in summaries) {
            val active = s.id == area?.id
            val forecastText = s.forecastUntilMillis?.let { until ->
                if (until < System.currentTimeMillis()) "forecast ran out ${day(until)}" else "forecast to ${day(until)}"
            }
            // The wind outlook's reach, for the areas read in (the one on the map, and the spot's).
            val windText = listOfNotNull(area, spotArea).firstOrNull { it.id == s.id }
                ?.let { WindOutlook.windEnd(it.forecast, shownOutlook(it))?.takeIf { end -> end > (it.forecast?.endMillis ?: Long.MAX_VALUE) } }
                ?.takeIf { it > System.currentTimeMillis() }?.let { "wind to ${day(it)}" }
                // Its last try failed (an automatic update says so nowhere else): when it's tried again.
                ?: engine.outlookRetryAt(s.id)?.let { "wind to 16 days failed, again ${format.clock(maxOf(it, System.currentTimeMillis()))}" }
            val maps = s.satellites.filter { !it.isModel }
            val satText = when (maps.size) {
                0 -> null
                1 -> maps.first().label.lowercase(Locale.US)
                else -> "${maps.size} satellite maps"
            }
            val detail = listOfNotNull(
                if (active && shown) "Showing" else null,
                forecastText,
                windText,
                satText,
                "got ${format.clock(s.fetchedMillis)}",
                String.format(Locale.US, "%.0f KB", s.bytes / 1024.0)
            ).joinToString(" · ")
            panels.addRow(body, panels.row((if (active) "● " else "") + (if (s.id == SPOT_ID) SPOT_NAME else s.name), detail) { areaOptions(s) })
        }

        body.addView(panels.sectionHeader("DOWNLOADS"))
        panels.addRow(body, panels.row(if (downloading) "Downloading…" else "Save the area on screen", "As well as the spot: another fishing ground") {
            if (downloading) return@row
            downloadScreenArea()
        })
        panels.addRow(body, panels.row("Days of forecast to save", "${dayText(days)} (up to ${ConditionsClient.MAX_DAYS})") {
            val choices = listOf(1, 2, 3, 5, 7, 8)
            panels.showChoicePanel("Days of forecast", choices.map { dayText(it) }, choices.indexOf(days)) { i ->
                val more = choices[i] > days
                days = choices[i]
                preferences.edit().putInt(KEY_DAYS, days).apply()
                // Downloads use it from the next one: say how to get the extra days now.
                if (more) callbacks.toast("Saved: tap Update now to get ${dayText(days)} straight away")
                refreshDialog()
            }
        })
        panels.addRow(body, panels.row("Wind to 16 days", if (windOutlook) WIND_OUTLOOK_ON else "Off") {
            panels.showChoicePanel("Wind to 16 days", listOf("Off", WIND_OUTLOOK_ON), if (windOutlook) 1 else 0) { i ->
                val on = i == 1
                if (on == windOutlook) return@showChoicePanel
                windOutlook = on
                preferences.edit().putBoolean(KEY_WIND_OUTLOOK, on).apply()
                // The spot's comes at its next look; an area of its own with Update now.
                if (on) {
                    callbacks.toast("Saved: the wind outlook comes with the next update, or tap Update now")
                    // Due at once, whatever an earlier try left (a failure while it was off waits no longer).
                    engine.turnedOn(WeatherEngine.Extra.WIND_OUTLOOK)
                }
                // Turned off, the saved outlook leaves the map at once (and its credit, beside a backup forecast).
                if (shown) redraw()
                callbacks.creditsChanged()
                refreshDialog()
            }
        })
        panels.addRow(body, panels.row("Satellite sea maps", if (withSatellite) "Yes: sea temperature and breaks, chlorophyll, sea level, salinity, water clarity (2 to 10 days old), and temperature at depth (model)" else "No: forecast only") {
            withSatellite = !withSatellite
            preferences.edit().putBoolean(KEY_SATELLITE, withSatellite).apply()
            refreshDialog()
        })
        status?.let { body.addView(panels.caption(it, topPaddingDp = 2)) }
        body.addView(panels.caption(spacingNote(area ?: spotArea), topPaddingDp = 8))
    }

    /** How far apart the forecast's points are where it shows: My spot's wide block gets fewer than a small saved area. */
    private fun spacingNote(a: ConditionsArea?): String {
        val g = a?.forecast?.grid
        val km = if (g != null && g.rows > 1 && g.cols > 1) {
            val midLat = (g.lats.first() + g.lats.last()) / 2
            val latKm = abs(g.lats[1] - g.lats[0]) * KM_PER_DEGREE
            val lngKm = abs(g.lngs[1] - g.lngs[0]) * KM_PER_DEGREE * kotlin.math.cos(Math.toRadians(midLat))
            (latKm + lngKm) / 2
        } else null
        val shore = "Forecasts are less accurate close to shore and in channels."
        return when {
            km == null -> "Forecast points are 9 to 30 km apart (closest in a small saved area), with the colours blended between them. $shore"
            km < 12 -> "Forecast points here are about ${km.roundToInt()} km apart. $shore"
            else -> "Forecast points here are about ${km.roundToInt()} km apart, with the colours blended between them; a saved area " +
                "about 130 km across or smaller gets points about 9 km apart. $shore"
        }
    }

    private fun temperatureRangeLabel(): String {
        val range = temperatureRange ?: return "Automatic: stretched to the area, so small breaks show"
        val format = NavFormat(units())
        return "${format.temperature(range.first)} to ${format.temperature(range.second)}"
    }

    // Temperature lines, target band and eddy outlines -------------------------------

    private fun eddyForecastLabel(): String = when {
        !eddyForecast -> "Off"
        eddyMode == EddyMode.OFF -> "Needs eddy outlines on"
        else -> EDDY_FORECAST_ON
    }

    private fun contourStepLabel(): String {
        val unit = units().temperature
        return when {
            contourStep == 0.0 -> "Off"
            contourStep < 0 -> "Automatic spacing"
            else -> "Every ${stepText(contourStep)} ${unit.label}"
        }
    }

    private fun pickContourStep() {
        val unit = units().temperature
        val values = listOf(-1.0) + Contours.STEPS.toList() + listOf(0.0)
        val labels = values.map { if (it < 0) "Automatic spacing" else if (it == 0.0) "Off" else "Every ${stepText(it)} ${unit.label}" }
        panels.showChoicePanel("Temperature lines", labels, values.indexOf(contourStep).coerceAtLeast(0)) { i ->
            contourStep = values[i]
            preferences.edit().putFloat(KEY_CONTOUR_STEP, contourStep.toFloat()).apply()
            redraw()
            refreshDialog()
        }
    }

    private fun targetBandLabel(): String {
        val band = targetBand ?: return "Off: set one to chase a temperature"
        val format = NavFormat(units())
        return "${format.temperature(band.first)} to ${format.temperature(band.second)}"
    }

    private fun pickTargetBand() {
        panels.showChoicePanel("Target temperature band", listOf("Off", "Set the band"), if (targetBand == null) 0 else 1) { i ->
            if (i == 0) applyTargetBand(null) else editTargetBand()
        }
    }

    private fun editTargetBand() {
        val unit = units().temperature
        val body = panels.body()
        val (startLow, startHigh) = targetBand
            ?: (scaleWithoutRange()?.let { s -> val mid = (s.low + s.high) / 2; (mid - 0.5) to (mid + 0.5) } ?: (22.0 to 24.0))
        fun field(hint: String, celsius: Double) = panels.input {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(String.format(Locale.US, "%.1f", unit.of(celsius)))
            this.hint = hint
        }
        body.addView(panels.caption("Water in this range shows bright with bold edges; the rest is dimmed. Works on the sea temperature maps.", topPaddingDp = 4))
        body.addView(panels.caption("From (${unit.label})", topPaddingDp = 8))
        val low = field("From", startLow)
        panels.addRow(body, low)
        body.addView(panels.caption("To (${unit.label})", topPaddingDp = 8))
        val high = field("To", startHigh)
        panels.addRow(body, high)
        lateinit var d: Dialog
        d = panels.showPanel("Target temperature band", body, actionLabel = "Save", onAction = {
            val a = low.text.toString().toDoubleOrNull()
            val b = high.text.toString().toDoubleOrNull()
            if (a == null || b == null || a >= b) {
                callbacks.toast("Enter two temperatures, the coolest first")
            } else {
                applyTargetBand(unit.toCelsius(a) to unit.toCelsius(b))
                d.dismiss()
            }
        })
    }

    private fun applyTargetBand(band: Pair<Double, Double>?) {
        targetBand = band
        preferences.edit().apply {
            if (band == null) remove(KEY_BAND) else putString(KEY_BAND, String.format(Locale.US, "%.3f,%.3f", band.first, band.second))
        }.apply()
        val a = area
        if (shown && a != null) refreshCard(a)
        redraw()
        refreshDialog()
    }

    /**
     * The map's lines for [choice]: temperature lines, the band's edges, eddy outlines, and where the
     * currents meet on [meetDay] (null: not drawn). Off the main thread.
     */
    private fun contourGeoJson(a: ConditionsArea, choice: ColourChoice, u: NavUnits, meetDay: Long?): String {
        val unit = u.temperature
        val lines = mutableListOf<Pair<ContourLine, Pair<String, String>>>()
        var eddies = emptyList<EddyCentre>()
        val eddySizes = HashMap<EddyCentre, Double>()
        var extra = emptyList<String>()
        // The map's own temperature lines, or the satellite's surface ones over any map ([OverChoice]).
        val tempGrid = over.tempLinesFrom(choice)?.let { a.satellites[it] }
        val contourStep = over.contourStep(contourStep)
        val targetBand = targetBand?.takeIf { over.bandEdges(choice) }
        if (tempGrid != null && (contourStep != 0.0 || targetBand != null)) {
            val smooth = Contours.smooth(tempGrid.grid, tempGrid.values, if (tempGrid.grid.size > 40_000) 2 else 1)
            if (contourStep != 0.0) {
                Contours.range(smooth)?.let { (lo, hi) ->
                    val low = unit.of(lo)
                    val high = unit.of(hi)
                    val step = if (contourStep < 0) Contours.autoStep(high - low) else contourStep
                    val levels = Contours.levels(low, high, step)
                    val inCelsius = DoubleArray(levels.size) { unit.toCelsius(levels[it]) }
                    for (line in Contours.lines(tempGrid.grid, smooth, inCelsius, minPoints = 6, rounding = 2, minShare = MIN_LINE_SHARE)) {
                        val inUnit = unit.of(line.level)
                        val major = Contours.isMajor(inUnit, step, levels.size)
                        lines += line to ((if (major) "temp" else "minor") to stepText(inUnit) + "°")
                    }
                }
            }
            targetBand?.let { (lo, hi) ->
                // From the unsmoothed values, so the edges sit exactly where the bright water ends.
                for (line in Contours.lines(tempGrid.grid, tempGrid.values, doubleArrayOf(lo, hi), minPoints = 4, rounding = 1, minShare = MIN_LINE_SHARE)) {
                    lines += line to ("band" to String.format(Locale.US, "%.1f%s", unit.of(line.level), unit.label))
                }
            }
        }
        val level = a.satellites[SatelliteKind.SEA_LEVEL]
        if (level != null && (eddyMode == EddyMode.ALWAYS || (eddyMode == EddyMode.WITH_SEA_LEVEL && choice == ColourChoice.SEA_LEVEL))) {
            // On the sea level map in red and blue; over other maps white, the way IMOS OceanCurrent draws them.
            val light = choice != ColourChoice.SEA_LEVEL
            // Kept inside the area: the coarse sea level grid reaches a little past it.
            val g = level.grid
            val inside = Contours.inside(g, level.values, a.south, a.west, a.north, a.east)
            for (line in Contours.lines(g, inside, EDDY_LEVELS_CM, minPoints = 4, rounding = 2)) {
                val kind = (if (line.level > 0) "warm" else "cold") + if (light) "_light" else ""
                lines += line to (kind to NavFormat(u).seaLevel(line.level))
            }
            eddies = Contours.eddies(g, inside)
            // Measured on the whole grid, a degree past the area, so an eddy at its edge still closes.
            val all = Contours.eddies(g, level.values)
            for (e in eddies) Contours.eddySize(g, level.values, e, others = all)?.let { eddySizes[e] = it }
            // Where they're expected to go: the ocean model's days, from the eddies on the map.
            val model = a.satellites[SatelliteKind.MODEL_SEA_LEVEL]
            if (eddyForecast && model != null && eddies.isNotEmpty()) {
                extra = EddyForecast.mapFeatures(level, model, eddies, System.currentTimeMillis(), a.south, a.west, a.north, a.east, light) { shortDay(it) }
            }
        }
        lines += FrontLines.mapLines(frontMode, choice, a.satellites, a.south, a.west, a.north, a.east, unit)
        extra = extra + meetLines.features(a, meetDay) { shortDay(it) }
        if (lines.isEmpty() && eddies.isEmpty() && extra.isEmpty()) return MapLayerIds.EMPTY_GEOJSON
        val format = NavFormat(u)
        return Contours.geoJson(lines, eddies, extra) { e ->
            format.seaLevel(e.valueCm) + (eddySizes[e]?.let { " · " + Contours.eddySizeText(it, u.distance) } ?: "")
        }
    }

    private fun installContourLayers(style: org.maplibre.android.maps.Style) {
        runCatching {
            if (style.getSource(CONTOUR_SOURCE) == null) style.addSource(GeoJsonSource(CONTOUR_SOURCE, MapLayerIds.EMPTY_GEOJSON))
            val below = if (style.getLayer(ARROW_LAYER) != null) ARROW_LAYER else null
            fun add(layer: org.maplibre.android.style.layers.Layer) {
                if (style.getLayer(layer.id) != null) return
                if (below != null) style.addLayerBelow(layer, below) else style.addLayerAbove(layer, MapLayerIds.OVERLAY_ANCHOR)
            }
            val kind = Expression.get("kind")
            val isLine = Expression.eq(Expression.geometryType(), Expression.literal("LineString"))
            // Each layer lists its kinds outright ([ContourKinds]), so a new kind never turns up in another's layer.
            fun kindIn(kinds: List<String>) = Expression.any(*kinds.map { Expression.eq(kind, Expression.literal(it)) }.toTypedArray())
            // Wider with zoom, from the width at zoom 5 to twice it at zoom 11.
            // Zoom must be the outer expression: a width for each kind at zoom 5, doubled by zoom 11.
            fun width(default: Float, vararg cases: Pair<String, Float>): Expression {
                fun at(k: Float) = Expression.match(kind, Expression.literal(default * k),
                    *cases.map { Expression.stop(it.first, Expression.literal(it.second * k)) }.toTypedArray())
                return Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(5, at(1f)), Expression.stop(11, at(2f)))
            }
            // A faint light edge under the dark temperature lines keeps them visible over dark blue water.
            add(LineLayer(CONTOUR_CASING_LAYER, CONTOUR_SOURCE).withProperties(
                PropertyFactory.lineColor(Expression.color(0x8CFFFFFF.toInt())),
                PropertyFactory.lineWidth(width(1.8f, "temp" to 2.6f)),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND)
            ).withFilter(Expression.all(isLine, kindIn(ContourKinds.TEMPERATURE))))
            add(LineLayer(CONTOUR_LINE_LAYER, CONTOUR_SOURCE).withProperties(
                PropertyFactory.lineColor(Expression.match(kind, Expression.color(TEMP_LINE_COLOUR),
                    Expression.stop("minor", Expression.color(0xCC0B1622.toInt())),
                    Expression.stop("band", Expression.color(BAND_LINE_COLOUR)),
                    Expression.stop("warm", Expression.color(WARM_EDDY_COLOUR)),
                    Expression.stop("warm_light", Expression.color(LIGHT_EDDY_COLOUR)))),
                PropertyFactory.lineWidth(width(1.1f, "minor" to 0.6f, "band" to 2.4f, "warm" to 1.5f, "warm_light" to 1.3f)),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND)
            ).withFilter(Expression.all(isLine, kindIn(ContourKinds.LINES))))
            add(LineLayer(CONTOUR_DASH_LAYER, CONTOUR_SOURCE).withProperties(
                PropertyFactory.lineColor(Expression.match(kind, Expression.color(COLD_EDDY_COLOUR),
                    Expression.stop("cold_light", Expression.color(LIGHT_EDDY_COLOUR)))),
                PropertyFactory.lineWidth(width(1.5f, "cold_light" to 1.3f)),
                PropertyFactory.lineDasharray(arrayOf(3f, 2f))
            ).withFilter(Expression.all(isLine, kindIn(ContourKinds.COLD))))
            // Eddy forecast paths: thin dashes, red and blue on the sea level map, light over the others.
            add(LineLayer(EDDY_PATH_LAYER, CONTOUR_SOURCE).withProperties(
                PropertyFactory.lineColor(Expression.match(kind, Expression.color(LIGHT_EDDY_COLOUR),
                    Expression.stop("path_warm", Expression.color(WARM_PATH_COLOUR)),
                    Expression.stop("path_cold", Expression.color(COLD_PATH_COLOUR)))),
                PropertyFactory.lineWidth(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(5, 1.2f), Expression.stop(11, 2.4f))),
                PropertyFactory.lineDasharray(arrayOf(2f, 1.5f)),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            ).withFilter(Expression.all(isLine, kindIn(ContourKinds.EDDY_PATHS))))
            // Fronts: one magenta line along the sharpest change, on a dark edge so it shows over any colours;
            // thicker the more the water differs across it. Chlorophyll fronts dashed.
            add(LineLayer(FRONT_CASING_LAYER, CONTOUR_SOURCE).withProperties(
                PropertyFactory.lineColor(Expression.color(0xB30B1622.toInt())),
                PropertyFactory.lineWidth(width(2.4f, "front1" to 4.4f, "chl1" to 4.4f, "front2" to 3.4f, "chl2" to 3.4f)),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND)
            ).withFilter(Expression.all(isLine, kindIn(ContourKinds.FRONTS))))
            add(LineLayer(FRONT_LINE_LAYER, CONTOUR_SOURCE).withProperties(
                PropertyFactory.lineColor(Expression.color(FRONT_COLOUR)),
                PropertyFactory.lineWidth(width(1.2f, "front1" to 3f, "front2" to 2f)),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND)
            ).withFilter(Expression.all(isLine, kindIn(ContourKinds.TEMP_FRONTS))))
            add(LineLayer(CHL_FRONT_LINE_LAYER, CONTOUR_SOURCE).withProperties(
                PropertyFactory.lineColor(Expression.color(FRONT_COLOUR)),
                PropertyFactory.lineWidth(width(1.2f, "chl1" to 3f, "chl2" to 2f)),
                PropertyFactory.lineDasharray(arrayOf(2.5f, 1.5f)),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            ).withFilter(Expression.all(isLine, kindIn(ContourKinds.CHL_FRONTS))))
            // Where the currents meet: lime dashes on a dark edge, a colour no sea map, front or eddy uses; the strongest wider.
            add(LineLayer(CONTOUR_MEET_CASING_LAYER, CONTOUR_SOURCE).withProperties(
                PropertyFactory.lineColor(Expression.color(0x990B1622.toInt())),
                PropertyFactory.lineWidth(width(2.6f, Convergence.KIND_STRONG to 3.6f)),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND)
            ).withFilter(Expression.all(isLine, kindIn(ContourKinds.MEET))))
            add(LineLayer(CONTOUR_MEET_LAYER, CONTOUR_SOURCE).withProperties(
                PropertyFactory.lineColor(Expression.color(MEET_COLOUR)),
                PropertyFactory.lineWidth(width(1.1f, Convergence.KIND_STRONG to 1.8f)),
                PropertyFactory.lineDasharray(arrayOf(3f, 2f)),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            ).withFilter(Expression.all(isLine, kindIn(ContourKinds.MEET))))
            val font = arrayOf(MapStyleFactory.labelFont(style))
            add(SymbolLayer(CONTOUR_LABEL_LAYER, CONTOUR_SOURCE).withProperties(
                PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
                PropertyFactory.symbolSpacing(320f),
                PropertyFactory.textField(Expression.get("label")),
                PropertyFactory.textFont(font),
                PropertyFactory.textSize(Expression.match(kind, Expression.literal(10.5f), Expression.stop("minor", Expression.literal(9f)), Expression.stop("band", Expression.literal(11f)),
                    Expression.stop("front1", Expression.literal(11f)), Expression.stop("chl1", Expression.literal(11f)))),
                PropertyFactory.textColor("#FFFFFF"),
                PropertyFactory.textHaloColor("#0B1622"),
                PropertyFactory.textHaloWidth(1.3f),
                PropertyFactory.textKeepUpright(true),
                PropertyFactory.textMaxAngle(35f)
            ).withFilter(Expression.all(isLine, Expression.neq(Expression.get("label"), Expression.literal("")))))
            // The days marked along the paths: a small dot and "+3 d" / "+7 d".
            val isPoint = Expression.eq(Expression.geometryType(), Expression.literal("Point"))
            add(CircleLayer(EDDY_DAY_DOT_LAYER, CONTOUR_SOURCE).withProperties(
                PropertyFactory.circleRadius(3f),
                PropertyFactory.circleColor(Expression.match(Expression.get("eddy"), Expression.color(0xFFD8281E.toInt()),
                    Expression.stop("cold", Expression.color(0xFF1E4FD8.toInt())))),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
                PropertyFactory.circleStrokeWidth(1.2f)
            ).withFilter(Expression.all(isPoint, kindIn(ContourKinds.EDDY_DAYS))))
            add(SymbolLayer(EDDY_DAY_LAYER, CONTOUR_SOURCE).withProperties(
                PropertyFactory.textField(Expression.get("label")),
                PropertyFactory.textFont(font),
                PropertyFactory.textSize(10f),
                PropertyFactory.textOffset(arrayOf(0f, 1.1f)),
                PropertyFactory.textColor("#0B1622"),
                PropertyFactory.textHaloColor("#FFFFFF"),
                PropertyFactory.textHaloWidth(1.4f)
            ).withFilter(Expression.all(isPoint, kindIn(ContourKinds.EDDY_DAYS))))
            add(SymbolLayer(EDDY_LABEL_LAYER, CONTOUR_SOURCE).withProperties(
                PropertyFactory.textField(Expression.get("label")),
                PropertyFactory.textFont(font),
                PropertyFactory.textSize(15f),
                PropertyFactory.textColor(Expression.match(kind, Expression.color(0xFF1E4FD8.toInt()), Expression.stop("warm", Expression.color(0xFFD8281E.toInt())))),
                PropertyFactory.textHaloColor("#FFFFFF"),
                PropertyFactory.textHaloWidth(2f),
                PropertyFactory.textAllowOverlap(true)
            ).withFilter(Expression.all(Expression.eq(Expression.geometryType(), Expression.literal("Point")), kindIn(ContourKinds.EDDY_POINTS))))
        }.onFailure { DiagnosticLog.logError(TAG, "installing contour layers FAILED", it) }
    }

    private fun pickTemperatureRange() {
        panels.showChoicePanel(
            "Sea temperature colours",
            listOf("Automatic: stretched to the area", "Set the range"),
            if (temperatureRange == null) 0 else 1
        ) { i ->
            if (i == 0) applyTemperatureRange(null) else editTemperatureRange()
        }
    }

    private fun editTemperatureRange() {
        val unit = units().temperature
        val body = panels.body()
        val (startLow, startHigh) = temperatureRange ?: (scaleWithoutRange()?.let { it.low to it.high } ?: (20.0 to 30.0))
        fun field(hint: String, celsius: Double) = panels.input {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(String.format(Locale.US, "%.1f", unit.of(celsius)))
            this.hint = hint
        }
        body.addView(panels.caption("Coolest (${unit.label})", topPaddingDp = 8))
        val low = field("Coolest", startLow)
        panels.addRow(body, low)
        body.addView(panels.caption("Warmest (${unit.label})", topPaddingDp = 8))
        val high = field("Warmest", startHigh)
        panels.addRow(body, high)
        lateinit var d: Dialog
        d = panels.showPanel("Sea temperature colours", body, actionLabel = "Save", onAction = {
            val a = low.text.toString().toDoubleOrNull()
            val b = high.text.toString().toDoubleOrNull()
            if (a == null || b == null || a >= b) {
                callbacks.toast("Enter two temperatures, the coolest first")
            } else {
                applyTemperatureRange(unit.toCelsius(a) to unit.toCelsius(b))
                d.dismiss()
            }
        })
    }

    /** The automatic range for what's on the map now, as a starting point. */
    private fun scaleWithoutRange(): ColourScale? {
        val a = area ?: spotArea ?: return null
        return ColourScale.forChoice(ColourChoice.SEA_TEMP_SATELLITE, a.satellites[SatelliteKind.SEA_TEMP]?.values ?: return null)
    }

    private fun applyTemperatureRange(range: Pair<Double, Double>?) {
        temperatureRange = range
        preferences.edit().apply {
            if (range == null) remove(KEY_TEMP_RANGE)
            else putString(KEY_TEMP_RANGE, String.format(Locale.US, "%.3f,%.3f", range.first, range.second))
        }.apply()
        scaleCache = null
        lastPictureKey = null
        if (shown) redraw()
        refreshDialog()
    }

    private fun areaOptions(s: ConditionsStore.Summary) {
        val options = listOf("Show this area", "Go to it on the map", "Update (download again)", "Rename", "Delete")
        panels.showChoicePanel(s.name, options) { i ->
            when (i) {
                0 -> selectArea(s.id, goTo = false)
                1 -> selectArea(s.id, goTo = true)
                2 -> scope.launch {
                    val saved = withContext(Dispatchers.IO) { store.load(s.id) } ?: return@launch
                    engine.downloadArea(saved.south, saved.west, saved.north, saved.east, saved.id, userAsked = true)?.let { callbacks.toast(it) }
                }
                3 -> rename(s)
                4 -> panels.confirm("Delete ${s.name}?", "Its saved sea conditions are removed from the phone.") {
                    if (s.id == SPOT_ID) engine.spotDeleted()
                    val wasShown = area?.id == s.id
                    if (wasShown) area = null
                    scope.launch {
                        val next = withContext(Dispatchers.IO) {
                            store.delete(s.id)
                            if (wasShown) pickArea() else null
                        }
                        if (wasShown) {
                            area = next
                            if (area == null) setShown(false) else redraw()
                            callbacks.creditsChanged()
                        }
                        updateBox()
                        refreshDialog()
                    }
                }
            }
        }
    }

    private fun selectArea(id: String, goTo: Boolean) {
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { store.load(id) } ?: run {
                callbacks.toast("Couldn't read that area")
                return@launch
            }
            area = loaded
            areaId = id
            preferences.edit().putString(KEY_AREA, id).apply()
            lastPictureKey = null
            if (goTo) callbacks.showArea(GeoBounds(loaded.west, loaded.south, loaded.east, loaded.north))
            if (!shown) setShown(true) else redraw()
            callbacks.creditsChanged()
            refreshDialog()
        }
    }

    private fun rename(s: ConditionsStore.Summary) {
        val body = panels.body()
        val input = panels.input {
            setText(s.name)
            setSingleLine(true)
            setSelection(text.length)
        }
        panels.addRow(body, input)
        lateinit var d: Dialog
        d = panels.showPanel("Rename area", body, actionLabel = "Save", onAction = {
            val name = input.text.toString().trim()
            if (name.isNotEmpty()) {
                scope.launch {
                    val renamed = withContext(Dispatchers.IO) { runCatching { store.rename(s.id, name) }.getOrNull() }
                    if (renamed != null && area?.id == s.id) {
                        area = renamed
                        redraw()
                    }
                    refreshDialog()
                }
            }
            d.dismiss()
        })
    }

    // Downloading ------------------------------------------------------------------

    private fun downloadScreenArea() {
        val bounds = mapHolder.map?.projection?.visibleRegion?.latLngBounds ?: return
        var south = bounds.latitudeSouth
        var north = bounds.latitudeNorth
        var west = bounds.longitudeWest
        var east = bounds.longitudeEast
        // The date line on screen: the data services stop there, so take the side the crosshair is on.
        val crossesDateLine = east < west || abs(east - west) > 180
        if (crossesDateLine) {
            if ((mapHolder.map?.cameraPosition?.target?.longitude ?: 0.0) >= 0) east = ConditionsArea.MAX_LNG else west = -ConditionsArea.MAX_LNG
        }
        // Zoomed out too far: take the middle of the screen, the most an area can be.
        val tooBig = north - south > MAX_SPAN_DEG || east - west > MAX_SPAN_DEG
        // At least a few forecast points across, even zoomed right in.
        fun fit(lo: Double, hi: Double): Pair<Double, Double> {
            val mid = (lo + hi) / 2
            val span = (hi - lo).coerceIn(MIN_SPAN_DEG, MAX_SPAN_DEG)
            return mid - span / 2 to mid + span / 2
        }
        fit(south, north).let { south = it.first.coerceAtLeast(-ConditionsArea.MAX_LAT); north = it.second.coerceAtMost(ConditionsArea.MAX_LAT) }
        fit(west, east).let { west = it.first.coerceAtLeast(-ConditionsArea.MAX_LNG); east = it.second.coerceAtMost(ConditionsArea.MAX_LNG) }
        val note = when {
            tooBig -> "This was the middle ${(MAX_SPAN_DEG * 111).roundToInt()} km of the screen, the most one area holds."
            crossesDateLine -> "This was the side of the date line the crosshair is on."
            else -> null
        }
        engine.downloadArea(south, west, north, east, replacingId = null, userAsked = true, note = note)?.let { callbacks.toast(it) }
    }

    // Helpers ----------------------------------------------------------------------

    private fun smallButton(label: String, onClick: () -> Unit): Button = Button(activity).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        minWidth = activity.dp(40)
        minimumWidth = activity.dp(40)
        minHeight = activity.dp(38)
        minimumHeight = activity.dp(38)
        setPadding(activity.dp(8), 0, activity.dp(8), 0)
        if (label == "Now") applyPrimaryStyle(palette) else applySecondaryStyle(palette)
        setOnClickListener { onClick() }
    }

    private fun warningText(): TextView = TextView(activity).apply {
        textSize = 11f
        setTextColor(WARNING)
        visibility = View.GONE
        setPadding(0, activity.dp(3), 0, 0)
    }

    private fun legendLabel(align: Int): TextView = TextView(activity).apply {
        textSize = 11f
        setTextColor(palette.secondaryText)
        gravity = align
    }

    /** A white arrow with a dark edge, pointing up (north); the layer turns it. */
    private fun arrowBitmap(): Bitmap {
        val size = activity.dp(30)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val s = size.toFloat()
        val path = Path().apply {
            moveTo(s * 0.5f, s * 0.06f)
            lineTo(s * 0.82f, s * 0.46f)
            lineTo(s * 0.6f, s * 0.46f)
            lineTo(s * 0.6f, s * 0.94f)
            lineTo(s * 0.4f, s * 0.94f)
            lineTo(s * 0.4f, s * 0.46f)
            lineTo(s * 0.18f, s * 0.46f)
            close()
        }
        canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = s * 0.1f
            strokeJoin = Paint.Join.ROUND
            color = 0xE60B1622.toInt()
        })
        canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xFFFFFFFF.toInt()
        })
        return bitmap
    }

    companion object {
        private const val TAG = "SeaBathyConditions"

        private const val KEY_SHOWN = "conditions_shown"
        private const val KEY_WIND_MODEL = "conditions_wind_model"
        private const val WIND_MODEL_KEEP_MS = 7 * 24 * 3_600_000L
        private const val KEY_AREA = "conditions_area"
        private const val KEY_COLOUR = "conditions_colour"
        private const val KEY_OPACITY = "conditions_opacity"
        const val KEY_DAYS = "conditions_days"
        /** Days of forecast downloaded unless the user picks more: enough for the next trip, and quick. */
        const val DEFAULT_DAYS = 2
        /** + an area's id: when its satellite pictures were last fetched. */
        private const val KEY_SATELLITES_AT = WeatherEngine.KEY_SATELLITES_AT
        private const val KEY_SATELLITE = "conditions_satellite"
        private const val KEY_STYLE = "conditions_direction_style"
        /** What's drawn over the colours ([OverChoice]). */
        private const val KEY_OVER = "conditions_over"
        private const val KEY_BOX = "conditions_box"
        const val KEY_MARK_READINGS = "conditions_mark_readings"
        private const val MARKS_SOURCE = "conditions-marks-src"
        private const val MARK_LABEL_LAYER = "conditions-mark-labels"
        /** After a change to the marks, they're looked at again this soon, and once more later for a layer still being drawn. */
        private const val MARKS_CHANGED_MS = 400L
        private const val MARKS_CHANGED_LATE_MS = 2_500L
        /** The marks on screen are asked of the map again after this at the latest, for a layer drawn a moment late. */
        private const val MARK_QUERY_REUSE_MS = 2_000L
        private const val KEY_SPOT_GPS = "conditions_spot_gps"
        private const val KEY_SPOT = "conditions_spot"
        private const val KEY_AUTO = "conditions_keep_updated"
        private const val KEY_AUTO_HOURS = "conditions_update_hours"
        private const val KEY_BOX_OPEN = "conditions_box_open"
        private const val KEY_LAST_FIX = "conditions_last_fix"
        private const val KEY_PREVIEW = "conditions_preview"
        private const val KEY_BELOW_DEPTH = "conditions_below_depth_m"
        private const val KEY_TEMP_RANGE = "conditions_temperature_range"
        /** Depths the ocean model reports exactly, in metres. */
        private val BELOW_DEPTHS = listOf(10, 20, 30, 50, 100, 150, 200, 300)
        /** How often, at most, to ask whether there's a new forecast. */
        private const val RUN_CHECK_MS = 15 * 60_000L
        private const val FIX_SAVE_MS = 60_000L
        private const val STARTUP_DOWNLOAD_DELAY_MS = 2_000L
        private const val ONLINE_CHECK_MS = 5_000L
        private const val LAST_KNOWN_MS = 30_000L
        private const val CLOSED_MARK = "▾"
        private val ROW_ORDER = listOf("Wind", "Current", "Waves", "Swell", "Sea", "Depth", "Water", "Tide", "Sun", "Moon")
        /** What "Show on the map" offers, in order (the forecast's own sea temperature is left out: the satellite's is better). */
        private val MAP_CHOICES = listOf(
            ColourChoice.WIND, ColourChoice.CURRENT, ColourChoice.WAVES, ColourChoice.SWELL,
            ColourChoice.SEA_TEMP_SATELLITE, ColourChoice.SEA_TEMP_BLEND, ColourChoice.SEA_TEMP_BREAKS, ColourChoice.TEMP_BELOW,
            ColourChoice.CHLOROPHYLL, ColourChoice.SEA_LEVEL, ColourChoice.SALINITY, ColourChoice.WATER_CLARITY
        )
        private const val OPEN_MARK = "▴"

        /** The area kept round the spot has this id, so each update replaces it. */
        const val SPOT_ID = "spot"
        const val SPOT_NAME = "My spot"
        private const val SPOT_RADIUS_KM = 200.0
        private const val FRESH_COLOUR = 0xFF22C55E.toInt()
        private const val UPDATING_COLOUR = 0xFFF59E0B.toInt()
        private const val OLD_COLOUR = 0xFFEF4444.toInt()
        /** Cells a side in the flow lines' grid: about 3 km apart over a 400 km area. */
        private const val FLOW_GRID_SIDE = 128
        private const val WARNING = 0xFFF5B942.toInt()

        private const val IMAGE_SOURCE = "conditions-image-src"
        private const val CONTOUR_SOURCE = "conditions-contours-src"
        private const val CONTOUR_LINE_LAYER = "conditions-contours"
        private const val CONTOUR_CASING_LAYER = "conditions-contours-casing"
        /** Temperature rings smaller than this share of the area are noise, not features. */
        private const val MIN_LINE_SHARE = 0.03
        private const val CONTOUR_DASH_LAYER = "conditions-contours-cold"
        private const val CONTOUR_LABEL_LAYER = "conditions-contour-labels"
        private const val EDDY_LABEL_LAYER = "conditions-eddy-labels"
        private const val FRONT_CASING_LAYER = "conditions-fronts-casing"
        private const val FRONT_LINE_LAYER = "conditions-fronts"
        private const val EDDY_PATH_LAYER = "conditions-eddy-paths"
        private const val EDDY_DAY_DOT_LAYER = "conditions-eddy-day-dots"
        private const val EDDY_DAY_LAYER = "conditions-eddy-days"
        /** The ocean model behind the eddy forecast, credited as Copernicus Marine asks. */
        const val EDDY_FORECAST_CREDIT = "Generated using E.U. Copernicus Marine Service Information; https://doi.org/10.48670/moi-00016"
        private const val CHL_FRONT_LINE_LAYER = "conditions-fronts-chl"
        private const val CONTOUR_MEET_CASING_LAYER = "conditions-meet-casing"
        private const val CONTOUR_MEET_LAYER = "conditions-meet"
        /** The lines where the currents meet: a lime no sea map's colours use. */
        internal const val MEET_COLOUR = 0xFFC6FF3D.toInt()
        /** Steps along the map key's colour bar. */
        private const val KEY_STEPS = 16
        /** The fronts' colour: a magenta no sea map's colours use. */
        internal const val FRONT_COLOUR = 0xFFFF2BD0.toInt()
        /** Temperature lines, the target band's edges, and eddy outlines and paths (also the map key's, see ui/MapKey). */
        internal const val TEMP_LINE_COLOUR = 0xE60B1622.toInt()
        internal const val BAND_LINE_COLOUR = 0xFFFFFFFF.toInt()
        internal const val WARM_EDDY_COLOUR = 0xFF8E1616.toInt()
        internal const val COLD_EDDY_COLOUR = 0xFF1B3A8C.toInt()
        internal const val WARM_PATH_COLOUR = 0xFFD8281E.toInt()
        internal const val COLD_PATH_COLOUR = 0xFF1E4FD8.toInt()
        /** Eddy outlines and paths over maps other than sea level. */
        internal const val LIGHT_EDDY_COLOUR = 0xE6FFFFFF.toInt()
        /** Sea level lines drawn round eddies, cm from average. */
        private val EDDY_LEVELS_CM = doubleArrayOf(-30.0, -20.0, -10.0, 10.0, 20.0, 30.0)
        private const val KEY_CONTOUR_STEP = "conditions_contour_step"
        private const val KEY_BAND = "conditions_target_band"
        private const val KEY_EDDIES = "conditions_eddies"
        private const val KEY_EDDY_FORECAST = "conditions_eddy_forecast"
        /** The wind outlook to 16 days ([WindOutlook]): off unless turned on. */
        const val KEY_WIND_OUTLOOK = "conditions_wind_outlook"
        private const val WIND_OUTLOOK_ON = "On: wind only after the forecast's days, every 3 hours, to day 16"
        /** On the card while the Wind map shows the wind outlook. */
        private const val OUTLOOK_NOTE = "Wind outlook: coarser, every 3 hours (rough guide)"
        private const val EDDY_FORECAST_ON = "Where eddies move, next 7 days"
        private const val KEY_FRONTS = "conditions_fronts"
        private const val KEY_MEET = "conditions_meet"

        /** "0.25", "0.5", "1", "24.5": no trailing zeros. */
        private fun stepText(value: Double): String =
            java.math.BigDecimal(value).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

        private var astroCache: Pair<String, Astro.Day>? = null

        /** The sun and moon for the day [time] falls in, at about [lat]/[lng] (cached: the box asks often). */
        private fun astroDay(lat: Double, lng: Double, time: Long): Astro.Day {
            // The day in the zone times are shown in: 23 or 25 hours on a day the clocks change.
            val start = DisplayTime.startOfDay(time)
            val end = DisplayTime.startOfDay(time, 1)
            val key = String.format(Locale.US, "%d:%d:%.1f:%.1f", start, end, lat, lng)
            astroCache?.takeIf { it.first == key }?.let { return it.second }
            return Astro.day(start, lat, lng, end - start).also { astroCache = key to it }
        }

        private fun hhmm(millis: Long?): String = if (millis == null) "—" else DisplayTime.format("HH:mm", millis, Locale.getDefault())
        private fun shortDay(millis: Long): String = DisplayTime.format("d MMM", millis, Locale.getDefault())

        private const val IMAGE_LAYER = MapLayerIds.SEA_PICTURE
        private const val ARROW_SOURCE = "conditions-arrows-src"
        /** While the map moves the box is filled at most this often, ms. */
        private const val BOX_MOVE_MS = 150L
        private const val ARROW_LAYER = "conditions-arrows"
        private const val ARROW_IMAGE = "conditions-arrow"

        private const val KNOTS_PER_MS = 1.943844
        /** Largest area: about 500 km a side, so the forecast points stay close enough to be useful. */
        private const val MAX_SPAN_DEG = 4.5
        private const val MIN_SPAN_DEG = 0.3
        /** The current model is about 0.08° apart; closer points add nothing. */
        const val MIN_STEP_DEG = 0.08
        /**
         * Sea points: 16 a side is 256 of the sea forecast's 600 calls a minute, which leaves
         * room for the tides (the same service).
         */
        const val MAX_POINTS_PER_SIDE = 16
        /**
         * The wind is asked on the same points: 256 calls of its own service, which counts apart
         * from the sea forecast's. It was 10 a side, on the thought that wind is smooth; it isn't
         * by the shore, and blended from points 44 km apart it read 3 knots light there.
         */
        const val MAX_WIND_POINTS_PER_SIDE = MAX_POINTS_PER_SIDE
        private const val MAX_ARROWS_PER_SIDE = 12
        private const val KM_PER_DEGREE = 111.2
        /** A saved copy round an alert's place this new can be the one its notification opens. */
        private const val ALERT_COPY_FRESH_MS = 24 * 3_600_000L
        /** "At most force N" in knots: just under force N+1 (forces 2 to 6 for the wind, 3 to 7 for gusts). */
        private val BEAUFORT_WIND_LIMITS = listOf(6.9, 10.9, 16.9, 21.9, 27.9)
        private val BEAUFORT_GUST_LIMITS = listOf(10.9, 16.9, 21.9, 27.9, 33.9)
        private const val BOX_ROWS = 10
        private val SATELLITE_ROWS = setOf("Sea", "Depth", "Water")
        /** Always there, wherever the point: not sea data. */
        private val SKY_ROWS = setOf("Sun", "Moon")
        private const val ARROW_ICON = "arrow"
        private val DAY_NAMES = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
        private val DAY_NAMES_LONG = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
        /** While playing, a step waits up to this many times this long for the last picture. */
        private const val PLAY_MAX_WAITS = 3
        private const val PLAY_WAIT_MS = 100L
        private const val KEY_PLAY_SPEED = "conditions_play_speed"
        private const val BACK = "◀"
        private const val PLAY = "Play"
        private const val PAUSE = "Pause"
        private const val FORECAST_PICTURE_SIDE = 320
        /** Zoomed in: the values for the part on screen are worked out at this size, then stretched and cut at the shore ([sharpen]). */
        private const val VALUES_REGION_SIDE = 384
        /** The map counts as at rest this long after its last move. */
        private const val CAMERA_SETTLE_MS = 350L
        /** The picture reaches this much of the screen's span each way from its middle (0.5 is the screen itself). */
        private const val REGION_REACH = 0.75
        /** A picture this many times the screen's span or more is too coarse to keep: a new one is drawn. */
        private const val REGION_KEEP = 2.2
        /** The whole area's sea, for the flow lines and the nearest water: this many pixels on its longer side. */
        private const val AREA_SEA_SIDE = 1024
        /** Coastline tiles that didn't come are asked for again no sooner than this. */
        private const val COAST_RETRY_MS = 5 * 60_000L
        private const val MAX_PICTURE_SIDE = 512
        /** The forecast picture is redrawn as the time moves on by this much. */
        private const val PICTURE_STEP_MS = 10 * 60_000L
        private const val TICK_MS = 60_000L
        private const val CARD_BOTTOM_DP = 96

        /** In the phone's language at the time, as it can change while the app runs, and in the zone times are shown in. */
        private fun clock(millis: Long): String = DisplayTime.format("EEE d MMM HH:mm", millis, Locale.getDefault())

        private fun day(millis: Long): String = DisplayTime.format("EEE d MMM", millis, Locale.getDefault())

        /** " UTC+10" after a time when times aren't the phone's; else nothing. */
        private fun zoneTag(millis: Long): String = DisplayTime.tag(millis)?.let { " $it" }.orEmpty()

        private fun conditionsThread(name: String, priority: Int) = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
            Thread({
                android.os.Process.setThreadPriority(priority)
                runnable.run()
            }, name).apply { isDaemon = true }
        }.asCoroutineDispatcher()

        fun dayText(days: Int): String = if (days == 1) "1 day" else "$days days"

        fun autoLabel(hours: Int): String = if (hours > 0) "When there's a new forecast" else "Off (only when you tap Update now)"

        /** How long ago, said simply. */
        fun ago(millis: Long, nowMillis: Long): String {
            val minutes = (nowMillis - millis) / 60_000
            return when {
                minutes < 1 -> "just now"
                minutes < 90 -> "$minutes min ago"
                minutes < 48 * 60 -> "${minutes / 60} h ago"
                else -> "${minutes / (24 * 60)} days ago"
            }
        }

        /**
         * The point of the grid [lats] x [lngs] nearest [lat]/[lng] for which [matches] is true,
         * or null when none is. Pure, unit-tested.
         */
        fun nearestMatching(lats: DoubleArray, lngs: DoubleArray, lat: Double, lng: Double, matches: (Double, Double) -> Boolean): Pair<Double, Double>? {
            val cosLat = kotlin.math.cos(Math.toRadians(lat)).coerceAtLeast(0.05)
            val points = ArrayList<Pair<Double, Double>>(lats.size * lngs.size)
            for (pLat in lats) for (pLng in lngs) points += pLat to pLng
            points.sortBy { (pLat, pLng) -> (pLat - lat) * (pLat - lat) + (pLng - lng) * (pLng - lng) * cosLat * cosLat }
            return points.firstOrNull { (pLat, pLng) -> matches(pLat, pLng) }
        }

        /**
         * South, west, north and east of a square [radiusKm] each way from
         * [lat]/[lng], stopping at the date line (the data services do too).
         */
        fun boxAround(lat: Double, lng: Double, radiusKm: Double): DoubleArray {
            val dLat = radiusKm / 111.0
            val dLng = radiusKm / (111.0 * kotlin.math.cos(Math.toRadians(lat)).coerceAtLeast(0.2))
            return doubleArrayOf(
                (lat - dLat).coerceAtLeast(-ConditionsArea.MAX_LAT), (lng - dLng).coerceAtLeast(-ConditionsArea.MAX_LNG),
                (lat + dLat).coerceAtMost(ConditionsArea.MAX_LAT), (lng + dLng).coerceAtMost(ConditionsArea.MAX_LNG)
            )
        }

        /**
         * The note for data downloaded at [fetchedMillis]: says how old it is
         * when offline (after half an hour) or when it hasn't updated for half a day.
         */
        fun staleNote(fetchedMillis: Long, nowMillis: Long, online: Boolean): String? {
            val age = nowMillis - fetchedMillis
            val ago = ago(fetchedMillis, nowMillis)
            return when {
                !online && age > 30 * 60_000L -> "Offline: saved data from $ago (${clock(fetchedMillis)})"
                age > ConditionsPolicy.MAX_AGE_MS -> "Old data: downloaded $ago"
                else -> null
            }
        }

        /** A legend number: whole above 10, one decimal below, plain 0. */
        private fun legendSpeed(knots: Double, unit: SeaSpeedUnit): String =
            if (unit == SeaSpeedUnit.BEAUFORT) unit.format(knots) else legendNumber(knots * unit.perKnot, unit.label)

        private fun legendNumber(value: Double, unit: String): String = when {
            abs(value) < 0.05 -> "0 $unit"
            abs(value) >= 10 -> "${value.roundToInt()} $unit"
            else -> String.format(Locale.US, "%.1f %s", value, unit)
        }

        /** Layers whose own direction the "same as the map layer" lines show. */
        private val OWN_FLOW = setOf(ColourChoice.WIND, ColourChoice.WAVES, ColourChoice.SWELL, ColourChoice.CURRENT)

        fun defaultName(south: Double, west: Double, north: Double, east: Double): String {
            val lat = (south + north) / 2
            val lng = (west + east) / 2
            return String.format(Locale.US, "%.2f°%s %.2f°%s", abs(lat), if (lat < 0) "S" else "N", abs(lng), if (lng < 0) "W" else "E")
        }

        private val POINTS = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

        fun compass(degrees: Double): String = POINTS[(((degrees % 360) + 360) % 360 / 45 + 0.5).toInt() % 8]

        /**
         * One line of the values box: an arrow pointing [towardsDegrees] (none for null), its text, and which
         * [row] it is ("Wind", "Sea", "Depth", "Water"...), which picks the layer a tap on it shows.
         */
        data class Value(
            val towardsDegrees: Double?,
            val text: String,
            val row: String = text.substringBefore(' '),
            /** A small picture in the arrow's place: the sun and moon lines'. */
            val icon: SkyIcon? = null,
            /** The line in full words, for screen readers and a photo's record (the sun and moon lines are short). */
            val spoken: String = text,
            /** Each map's own reading in the line (the Sea and Water lines): shown alone while that map is ([BoxCycle.textFor]). */
            val parts: List<Pair<ColourChoice, String>> = emptyList()
        )

        /**
         * The values at a point and time, in the user's units. With satellite
         * temperature saved, its coastline says where the sea is, so the
         * forecast reaches the shore the way the colours do.
         */
        fun values(
            a: ConditionsArea, lat: Double, lng: Double, time: Long, format: NavFormat,
            /** Whether the point is sea by the coastline the colours are cut at; null when that can't tell (then the satellite temperature's cells say). */
            sea: Boolean? = null,
            /** The wind outlook to read past the forecast's end ([ConditionsArea.outlook]; null while the setting is off). */
            outlook: ForecastGrid? = a.outlook
        ): List<Value> {
            val out = mutableListOf<Value>()
            val isSea = sea ?: a.isSea(lat, lng)
            val masked = sea != null || a.satellites.containsKey(SatelliteKind.SEA_TEMP)
            val f = a.forecast?.takeIf { !masked || isSea != false }
            // Past the forecast's end, in the wind outlook: the wind is all there is to say (and the sun and moon).
            val later = if (f != null && WindOutlook.pastForecast(f, time)) WindOutlook.windAt(f, outlook, time) else null
            if (later != null) {
                windValue(later, lat, lng, time, format, masked)?.let { out += it }
                return out + skyValues(lat, lng, time)
            }
            if (f != null) {
                f.vector(ForecastField.CURRENT_U, ForecastField.CURRENT_V, lat, lng, time, masked)?.let {
                    out += Value(it.towardsDegrees, "Current ${format.current(it.speed * KNOTS_PER_MS)} to ${compass(it.towardsDegrees)}")
                }
                windValue(f, lat, lng, time, format, masked)?.let { out += it }
                wave(f, "Waves", ForecastField.WAVE_HEIGHT, ForecastField.WAVE_PERIOD, ForecastField.WAVE_U, ForecastField.WAVE_V, lat, lng, time, format, masked)?.let { out += it }
                wave(f, "Swell", ForecastField.SWELL_HEIGHT, ForecastField.SWELL_PERIOD, ForecastField.SWELL_U, ForecastField.SWELL_V, lat, lng, time, format, masked)?.let { out += it }
            }
            val water = mutableListOf<Pair<ColourChoice, String>>()
            val satTemp = (if (sea == true) a.toShore(SatelliteKind.SEA_TEMP)?.sampleToShore(lat, lng) else null)?.takeIf { it.isFinite() }
                ?: a.satellites[SatelliteKind.SEA_TEMP]?.sample(lat, lng)
            val modelTemp = f?.sample(ForecastField.SEA_TEMP, lat, lng, time, masked)
            when {
                satTemp != null && satTemp.isFinite() -> water += ColourChoice.SEA_TEMP_SATELLITE to "Surface temp ${format.temperature(satTemp.toDouble())}" +
                    (a.satellites[SatelliteKind.SEA_TEMP]?.let { " (${shortDay(it.dateMillis)})" } ?: "")
                modelTemp != null && modelTemp.isFinite() -> water += ColourChoice.SEA_TEMP_FORECAST to "Surface temp ${format.temperature(modelTemp.toDouble())} (forecast)"
            }
            /** [kind]'s reading here, to the shore where the point is sea by the coastline the colours are cut at. */
            fun surface(kind: SatelliteKind): Float? =
                ((if (sea == true) a.toShore(kind)?.sampleToShore(lat, lng) else null)?.takeIf { it.isFinite() } ?: a.satellites[kind]?.sample(lat, lng))
                    ?.takeIf { it.isFinite() && isSea != false }
            // The hourly passes, near the time shown: "surface temp 22.4 °C (passes to 14:00)".
            val hourly = a.satellites[SatelliteKind.SEA_TEMP_HOURLY]?.takeIf { abs(time - it.dateMillis) <= HourlySeaTemp.MAX_AGE_MS }
            hourly?.let { surface(SatelliteKind.SEA_TEMP_HOURLY) }?.let {
                water += ColourChoice.SEA_TEMP_HOURLY to "surface temp ${format.temperature(it.toDouble())} (passes to ${HourlySeaTemp.passTime(hourly.dateMillis, time)})"
            }
            a.satellites[SatelliteKind.CHLOROPHYLL]?.sample(lat, lng)?.takeIf { it.isFinite() && isSea != false }?.let {
                water += ColourChoice.CHLOROPHYLL to String.format(Locale.US, if (it < 1) "chlorophyll %.2f mg/m³" else "chlorophyll %.1f mg/m³", it)
            }
            // The day and night blend is said only while its map shows ([BoxCycle.textFor]): the line stays short.
            val blend = surface(SatelliteKind.SEA_TEMP_BLEND)?.let {
                ColourChoice.SEA_TEMP_BLEND to "Surface temp ${format.temperature(it.toDouble())} (day and night" +
                    (a.satellites[SatelliteKind.SEA_TEMP_BLEND]?.let { b -> ", ${shortDay(b.dateMillis)}" } ?: "") + ")"
            }
            if (water.isNotEmpty()) out += Value(null, water.joinToString(" · ") { it.second }, "Sea", parts = water + listOfNotNull(blend))
            else if (blend != null) out += Value(null, blend.second, "Sea", parts = listOf(blend))

            // The coarser layers, which change slowly: the temperature at depth, then salinity and sea level.
            if (isSea != false) {
                fun coarse(kind: SatelliteKind) = a.satellites[kind]?.let { if (masked) it.sampleToShore(lat, lng) else it.sample(lat, lng) }?.takeIf { it.isFinite() }
                coarse(SatelliteKind.TEMP_BELOW)?.let {
                    out += Value(null, "Sea temp ${format.depth(a.belowDepthM.toDouble())} down ${format.temperature(it.toDouble())}", "Depth")
                }
                // In the order a tap on the line steps through their maps ([BoxCycle]).
                val surface = listOfNotNull(
                    coarse(SatelliteKind.SEA_LEVEL)?.let { ColourChoice.SEA_LEVEL to "sea level ${format.seaLevelVsAverage(it.toDouble())}" },
                    coarse(SatelliteKind.WATER_CLARITY)?.let { WaterClarity.visibilityMetres(it) }?.takeIf { it.isFinite() }
                        ?.let { ColourChoice.WATER_CLARITY to "visibility about ${WaterClarity.text(it.toDouble(), format)} (estimate)" },
                    coarse(SatelliteKind.SALINITY)?.let { ColourChoice.SALINITY to String.format(Locale.US, "salinity %.1f", it) }
                )
                if (surface.isNotEmpty()) {
                    out += Value(null, surface.joinToString(" · ") { it.second }.replaceFirstChar { it.uppercase() }, "Water", parts = surface)
                }
            }

            out += skyValues(lat, lng, time)
            return out
        }

        /** The Wind line from [f] (the forecast, or the wind outlook past its end). */
        private fun windValue(f: ForecastGrid, lat: Double, lng: Double, time: Long, format: NavFormat, masked: Boolean): Value? {
            val wind = f.vector(ForecastField.WIND_U, ForecastField.WIND_V, lat, lng, time, masked) ?: return null
            val gust = f.sample(ForecastField.GUST, lat, lng, time, masked)
            return Value(
                wind.towardsDegrees,
                "Wind ${format.wind(wind.speed * KNOTS_PER_MS)} from ${compass(wind.fromDegrees)}" +
                    if (gust.isFinite() && gust > wind.speed * 1.15) ", gusts ${format.wind(gust * KNOTS_PER_MS)}" else ""
            )
        }

        /** The sun, moon and solunar lines: worked out here, not downloaded. */
        fun skyValues(lat: Double, lng: Double, time: Long): List<Value> {
            val out = mutableListOf<Value>()
            val sky = astroDay(lat, lng, time)
            // A small sun and the moon as it looks tonight start the lines, so the words can be few.
            out += if (sky.setsFirst) {
                // A zone far from here: the day starts in daylight, so the sun sets before it rises. In time order.
                Value(
                    null, "sets ${hhmm(sky.sunset)} · rises ${hhmm(sky.sunrise)} · first light ${hhmm(sky.firstLight)}", "Sun", SkyIcon.Sun,
                    spoken = "Sun down ${hhmm(sky.sunset)} · up ${hhmm(sky.sunrise)} · first light ${hhmm(sky.firstLight)}"
                )
            } else {
                Value(
                    null, "${hhmm(sky.sunrise)} – ${hhmm(sky.sunset)} · first light ${hhmm(sky.firstLight)}", "Sun", SkyIcon.Sun,
                    spoken = "Sun up ${hhmm(sky.sunrise)} · down ${hhmm(sky.sunset)} · first light ${hhmm(sky.firstLight)}"
                )
            }
            val bites = buildList {
                if (sky.majors.isNotEmpty()) add("major " + sky.majors.joinToString(", ") { hhmm(it) })
                if (sky.minors.isNotEmpty()) add("minor " + sky.minors.joinToString(", ") { hhmm(it) })
            }
            val lit = "${(sky.illumination * 100).roundToInt()}%"
            out += Value(
                null, (listOf(lit) + bites).joinToString(" · "), "Moon", SkyIcon.Moon(sky.illumination, sky.waxing, south = lat < 0),
                spoken = "Moon $lit ${sky.phaseName}" + if (bites.isEmpty()) "" else " · solunar ${bites.joinToString(" · ")}"
            )
            return out
        }

        private fun wave(
            f: ForecastGrid, name: String, height: ForecastField, period: ForecastField, u: ForecastField, v: ForecastField,
            lat: Double, lng: Double, time: Long, format: NavFormat, coastal: Boolean
        ): Value? {
            val h = f.sample(height, lat, lng, time, coastal)
            if (!h.isFinite()) return null
            val p = f.sample(period, lat, lng, time, coastal)
            val flow = f.vector(u, v, lat, lng, time, coastal)
            return Value(
                flow?.towardsDegrees,
                "$name ${format.waveHeight(h.toDouble())}" +
                    (if (p.isFinite()) String.format(Locale.US, ", %.0f s", p) else "") +
                    (flow?.let { " from ${compass(it.fromDegrees)}" } ?: "")
            )
        }
    }
}

/** When eddies are outlined on the map. */
enum class EddyMode(val label: String) {
    WITH_SEA_LEVEL("With the sea level map"),
    ALWAYS("On every sea map (when saved)"),
    OFF("Off")
}
