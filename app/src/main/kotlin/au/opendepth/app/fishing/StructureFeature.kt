package au.opendepth.app.fishing

import android.app.Dialog
import android.graphics.Color
import android.graphics.PointF
import android.graphics.RectF
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.coordinatorlayout.widget.CoordinatorLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.geotiff.DepthSource
import au.opendepth.app.map.GeoJson
import au.opendepth.app.map.MapHolder
import au.opendepth.app.model.GeoBounds
import au.opendepth.app.model.OverlayLayer
import au.opendepth.app.nav.DepthUnit
import au.opendepth.app.ui.AppTheme
import au.opendepth.app.ui.InfoCard
import au.opendepth.app.ui.PanelDialogs
import au.opendepth.app.ui.UiRadius
import au.opendepth.app.ui.applyReadableText
import au.opendepth.app.ui.applySecondaryStyle
import au.opendepth.app.ui.dp
import au.opendepth.app.ui.roundedBackground
import au.opendepth.app.util.CoordinateFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import java.util.Locale

/**
 * "Find structure" on a depth layer (its STRUCTURE button in the layers
 * panel): looks through the depths on screen, or the whole layer when it is
 * small, for pinnacles, ledges and holes ([StructureFinder]), marks them on
 * the chart and lists them best first, cut to a range of depths. A row goes
 * to its mark; SAVE keeps it as a waypoint. Once the list is closed, a tap on
 * a mark on the chart says what it is, with the same Save. Old channels and
 * gullies ([ChannelFinder]) can be traced too, as violet lines under the
 * marks (Off by default, set in the list). Works offline, off the main thread.
 */
class StructureFeature(
    private val activity: AppCompatActivity,
    private val panels: PanelDialogs,
    private val mapHolder: MapHolder,
    private val scope: CoroutineScope,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun depthUnit(): DepthUnit
        /** The layer's depths, or null when it has none (or its file is closed). */
        fun depthSource(layerId: String): DepthSource?
        /**
         * Runs [then] once the layer's file is open (a layer just turned on is still opening), and
         * keeps it open until [then] calls the `done` it is given. False when a search of it is already waiting.
         */
        fun whenOpen(layer: OverlayLayer, then: (layer: OverlayLayer, done: () -> Unit) -> Unit): Boolean
        /** The finest zoom a large survey's tiles are drawn at. */
        fun tileZoom(layerId: String): Int
        fun closeSidePanel()
        /** Lets go of the boat when the chart is following it, so the chart can move to a mark. */
        fun stopFollowing()
        /** Saves a waypoint, under a free name close to [name]; returns the name used, or null. */
        fun saveWaypoint(name: String, lat: Double, lng: Double, description: String): String?
        fun toast(message: String)
        /** A length in the distance unit chosen: "1.4 km". */
        fun distanceText(metres: Double): String =
            if (metres < 1000) "${Math.round(metres)} m" else String.format(Locale.US, "%.1f km", metres / 1000)
    }

    private val palette = AppTheme.palette
    private val layer = ToolMarksLayer(mapHolder, "structure-marks")
    /** The channel lines: installed first, so the numbered dots stay on top of them. */
    private val channelLayer = ToolMarksLayer(mapHolder, "channel-lines")
    private val prefs by lazy { activity.getSharedPreferences(au.opendepth.app.MainActivity.PREFERENCES_NAME, android.content.Context.MODE_PRIVATE) }

    private var marks: List<StructureFinder.Mark> = emptyList()
    private var cellMetres = 0.0
    private var channelCell = 0.0
    private var whole = false
    private var layerName = ""
    /** What the marks were found in: the layer and the part of the chart, so the same search isn't run twice. */
    private var searchKey: String? = null
    private var band = 0
    private val saved = HashSet<Int>()
    private var job: Job? = null
    private var panel: Dialog? = null

    /** The channels traced, and the depths they were traced from (averaged, under 1 MB) to trace again at another detail. */
    private var channels: List<ChannelFinder.Line> = emptyList()
    private var channelGrid: ChannelFinder.Prepared? = null
    private var channelJob: Job? = null
    /** Lets go of the layer being read (does nothing the second time). */
    private var letGo: (() -> Unit)? = null
    /** The layer searched and the part of the chart, to trace again or clear when the layer goes. */
    private var searched: OverlayLayer? = null
    /** The layer the search under way is reading. */
    private var searching: String? = null
    private var searchedArea: GeoBounds? = null
    private var channelCaption: TextView? = null

    /** Puts the lines and marks back on a new style: from the activity's style-installed hook. */
    fun install() {
        channelLayer.install()
        layer.install()
    }

    /** How many channel lines are traced: null for none. */
    private var channelDetail: ChannelFinder.Detail?
        get() = when (prefs.getString(PREF_CHANNELS, null)) {
            "fewer" -> ChannelFinder.Detail.FEWER
            "more" -> ChannelFinder.Detail.MORE
            else -> null
        }
        set(value) {
            prefs.edit().putString(PREF_CHANNELS, when (value) {
                ChannelFinder.Detail.FEWER -> "fewer"
                ChannelFinder.Detail.MORE -> "more"
                else -> "off"
            }).apply()
        }

    /** A layer was removed: the marks and lines found in it go with it. */
    fun layerRemoved(layerId: String) {
        if (searched?.id == layerId || (searching == layerId && job?.isActive == true)) clear()
    }

    /** Memory is short: the depths kept for tracing again are let go (read again when needed). */
    @Suppress("DEPRECATION")
    fun trimMemory(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && level != android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            if (channelJob?.isActive != true) channelGrid = null
        }
    }

    /** "Clear structure" over the chart while marks show and the list is closed, so they go without a new search. */
    private var clearChip: TextView? = null
    private var chipBelow: () -> List<View> = { emptyList() }

    /**
     * Adds the Clear button to [root], top left: under [below] (the top bar, what hangs from
     * it and the column of anchor, track and catch chips), skipping those off to the right.
     */
    fun bind(root: ViewGroup, below: () -> List<View>) {
        chipBelow = below
        val chip = TextView(activity).apply {
            text = "✕  Clear structure"
            textSize = 12f
            setTextColor(palette.primaryText)
            background = activity.roundedBackground(0xE6111827.toInt(), palette.border, 16)
            setPadding(activity.dp(10), activity.dp(6), activity.dp(10), activity.dp(6))
            elevation = activity.dp(4).toFloat()
            maxLines = 1
            visibility = View.GONE
            contentDescription = "Clear the structure marks from the chart"
            setOnClickListener {
                clear()
                callbacks.toast("Structure marks cleared")
            }
        }
        root.addView(chip, CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.START
            marginStart = activity.dp(10)
        })
        // Beside a side rail (phone on its side) it moves in past the rail.
        au.opendepth.app.ui.ChartFrame.of(root)?.clearSides(chip, activity.dp(10), 0)
        root.viewTreeObserver.addOnGlobalLayoutListener { placeChip() }
        clearChip = chip
    }

    private fun placeChip() {
        val chip = clearChip ?: return
        if (chip.visibility != View.VISIBLE) return
        val right = if (chip.width > 0) chip.left + chip.width else chip.left + activity.dp(CHIP_WIDTH_DP)
        val frame = au.opendepth.app.ui.ChartFrame.of(chip)
        val top = frame?.below(chip.left, right, chipBelow(), activity.dp(8))
            ?: ((chipBelow().filter { it.visibility == View.VISIBLE && it.left < right }.maxOfOrNull { it.bottom } ?: 0) + activity.dp(8))
        if (chip.translationY != top.toFloat()) chip.translationY = top.toFloat()
    }

    /** Shows the Clear button while there are marks and the list isn't open. */
    private fun updateChip() {
        val chip = clearChip ?: return
        val wanted = (marks.isNotEmpty() || channels.isNotEmpty()) && panel == null
        if (wanted && chip.visibility != View.VISIBLE) {
            chip.visibility = View.VISIBLE
            placeChip()
        } else if (!wanted) {
            chip.visibility = View.GONE
        }
    }

    /** The marks on the chart now (cut to the depth range picked), for the plotter export: names and descriptions. */
    fun shownMarks(): List<Triple<StructureFinder.Mark, String, String>> {
        if (layer.isEmpty) return emptyList()
        val unit = callbacks.depthUnit()
        val range = StructureFinder.bands(unit).getOrNull(band) ?: return emptyList()
        return marks.filter { range.holds(it) }.map { Triple(it, StructureFinder.name(it, unit), StructureFinder.describe(it, unit)) }
    }

    /** The channel lines on the chart now, for the plotter export: name, description and (lat, lng) points. */
    fun shownChannels(): List<Triple<String, String, List<Pair<Double, Double>>>> {
        if (channelLayer.isEmpty) return emptyList()
        val unit = callbacks.depthUnit()
        return channels.withIndex().map { (index, line) ->
            Triple(ChannelFinder.name(index + 1, line, unit), channelText(line, unit), line.points)
        }
    }

    /** Looks for structure in [overlay]'s depths. */
    fun find(overlay: OverlayLayer) {
        if (!overlay.visible) {
            callbacks.toast("Turn ${overlay.name} on to look for structure in it")
            return
        }
        // A new search stops the one under way, which then lets go of its layer.
        if (searching == overlay.id) job?.cancel()
        letGo?.invoke()
        callbacks.whenOpen(overlay) { opened, done -> findIn(opened, done) }
    }

    /** Looks in [overlay], whose file is open; [done] lets go of it. */
    private fun findIn(overlay: OverlayLayer, done: () -> Unit) {
        letGo = done
        val reading = startSearch(overlay)
        if (reading == null) done() else reading.invokeOnCompletion { activity.runOnUiThread(done) }
    }

    /** Starts the search and returns it; null when there is nothing to search (said) or the list is just shown again. */
    private fun startSearch(overlay: OverlayLayer): Job? {
        val source = callbacks.depthSource(overlay.id)
        if (source == null) {
            callbacks.toast("${overlay.name} has no depths to look in")
            return null
        }
        val map = mapHolder.map ?: return null
        val view = ScreenDepths.viewOf(map)
        if (view == null) {
            callbacks.toast("Move the chart off the date line to look for structure")
            return null
        }
        val small = ScreenDepths.isSmall(source)
        val area: GeoBounds? = if (small) source.bounds else ScreenDepths.partOf(view.bounds, source.bounds)
        if (area == null) {
            callbacks.toast("${overlay.name} isn't on screen: go to it first")
            return null
        }
        callbacks.closeSidePanel()
        val key = "${overlay.id}/" + if (small) "whole" else String.format(Locale.US, "%.5f/%.5f/%.5f/%.5f/%.1f", area.west, area.south, area.east, area.north, view.zoom)
        // The same layer and the same part of the chart: the list again, without looking again.
        if (key == searchKey && job?.isActive != true) {
            if (layer.isEmpty) drawMarks()
            showList()
            return null
        }
        job?.cancel()
        channelJob?.cancel()
        callbacks.toast("Looking for structure in ${overlay.name}…")
        val tileZoom = callbacks.tileZoom(overlay.id)
        val detail = channelDetail
        searching = overlay.id
        var traced: Pair<ChannelFinder.Prepared?, ChannelFinder.Result?> = null to null
        job = scope.launch {
            val result = try {
                withContext(Dispatchers.Default) {
                    val grid = withContext(Dispatchers.IO) { ScreenDepths.grid(source, area, view.zoom, tileZoom) { !isActive } }
                        ?: return@withContext null
                    val (cx, cy) = ScreenDepths.cellMetres(grid)
                    val found = StructureFinder.find(
                        grid.values, grid.cols, grid.rows, cx, cy, grid.placement,
                        within = { lat, lng -> area.contains(lat, lng) },
                        cancelled = { !isActive }
                    )
                    // The channels from the same depths, averaged down and kept to trace again at another detail.
                    // A failure here leaves the marks found: only the lines are missing.
                    traced = try {
                        val prepared = ChannelFinder.prepare(grid.values, grid.cols, grid.rows, cx, cy, grid.placement)
                        prepared to if (prepared != null && detail != null) {
                            ChannelFinder.find(prepared, detail, within = { lat, lng -> area.contains(lat, lng) }, cancelled = { !isActive })
                        } else {
                            null
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        DiagnosticLog.logError(TAG, "channel tracing FAILED", error)
                        null to null
                    }
                    found
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                DiagnosticLog.logError(TAG, "structure search FAILED: layer=${overlay.name}", error)
                null
            }
            if (result == null) {
                callbacks.toast("Couldn't read the depths of ${overlay.name} just now: try again")
                return@launch
            }
            DiagnosticLog.log(TAG, "structure: ${result.marks.size} marks on a ${result.cellMetres.toInt()} m grid of ${result.cellsWorked} cells" +
                (traced.second?.let { ", ${it.lines.size} channel lines on a ${it.cellMetres.toInt()} m grid" } ?: ""))
            marks = result.marks
            cellMetres = result.cellMetres
            whole = small
            layerName = overlay.name
            searchKey = key
            searched = overlay
            searchedArea = area
            channelGrid = traced.first
            channels = traced.second?.lines ?: emptyList()
            channelCell = traced.second?.cellMetres ?: 0.0
            band = 0
            saved.clear()
            drawChannels()
            drawMarks()
            showList()
        }
        return job
    }

    /**
     * A tap on the chart at [lat], [lng]: when it lands on a structure mark (the nearest, if
     * several), shows what the mark is and returns true; false leaves the tap to the rest of the map.
     */
    fun showMarkAt(lat: Double, lng: Double): Boolean {
        if ((marks.isEmpty() || layer.isEmpty) && (channels.isEmpty() || channelLayer.isEmpty)) return false
        val map = mapHolder.map ?: return false
        val at = runCatching { map.projection.toScreenLocation(LatLng(lat, lng)) }.getOrNull() ?: return false
        val r = activity.dp(HIT_RADIUS_DP).toFloat()
        val box = RectF(at.x - r, at.y - r, at.x + r, at.y + r)
        val index = if (marks.isEmpty() || layer.isEmpty) null else layer.indicesIn(box)
            .filter { it in marks.indices }
            .minByOrNull { i ->
                runCatching {
                    val p = map.projection.toScreenLocation(LatLng(marks[i].lat, marks[i].lng))
                    (p.x - at.x) * (p.x - at.x) + (p.y - at.y) * (p.y - at.y)
                }.getOrDefault(Float.MAX_VALUE)
            }
        if (index != null) {
            showMark(index)
            return true
        }
        // Then the channel lines under the marks.
        if (channels.isEmpty() || channelLayer.isEmpty) return false
        val line = channelLayer.lineIndicesIn(box).filter { it in channels.indices }.minOrNull() ?: return false
        showChannel(line)
        return true
    }

    /** One channel line's card: its depths, length and whether it ends in a hole. */
    private fun showChannel(index: Int) {
        val line = channels.getOrNull(index) ?: return
        val unit = callbacks.depthUnit()
        InfoCard(activity).apply {
            badge = "Structure"
            badgeColour = Color.parseColor(CHANNEL_COLOUR)
            title = "Old channel or gully"
            paragraphs += channelText(line, unit)
            ChannelFinder.holeText(line, unit)?.let { paragraphs += it }
            fine = "An automatic guess from the chart depths, not a survey: check it on your sounder."
            actions += InfoCard.Action("Close")
            actions += InfoCard.Action("All marks") { showList() }
        }.show()
    }

    /** "12 m deepening to 25 m, 1.4 km". */
    private fun channelText(line: ChannelFinder.Line, unit: DepthUnit) =
        "${ChannelFinder.depths(line, unit)}, ${callbacks.distanceText(line.lengthM)}"

    /** One mark's card: what it is and where, with Save as a waypoint and the whole list. */
    private fun showMark(index: Int) {
        val mark = marks.getOrNull(index) ?: return
        val unit = callbacks.depthUnit()
        val name = StructureFinder.name(mark, unit)
        val description = StructureFinder.describe(mark, unit)
        val done = index in saved
        InfoCard(activity).apply {
            badge = "Structure"
            badgeColour = Color.parseColor(colourOf(mark.kind))
            title = "${index + 1}. $name"
            paragraphs += description
            rows += InfoCard.Row("Position", CoordinateFormatter.format(mark.lat, mark.lng))
            if (mark.kind == StructureFinder.Kind.LEDGE) {
                rows += InfoCard.Row("Length", "${Math.round(mark.lengthM * unit.perMetre)} ${unit.label}")
            }
            if (done) paragraphs += "Saved as a waypoint: tap the waypoint to change it."
            fine = "An automatic guess from the chart depths, not a survey: check it on your sounder."
            actions += InfoCard.Action("Close")
            actions += InfoCard.Action("All marks") { showList() }
            if (!done) {
                actions += InfoCard.Action("Save waypoint", primary = true) { saveMark(index, mark, unit) }
            }
        }.show()
    }

    /** Keeps [mark] as a waypoint (a fish icon, under a free name); remembered so it isn't saved twice. */
    private fun saveMark(index: Int, mark: StructureFinder.Mark, unit: DepthUnit): String? {
        val description = StructureFinder.describe(mark, unit)
        val name = callbacks.saveWaypoint(
            StructureFinder.name(mark, unit), mark.lat, mark.lng,
            "$description. An automatic guess from the chart depths (SeaBathy structure finder): check it on the sounder."
        ) ?: return null
        saved += index
        callbacks.toast("Saved $name")
        return name
    }

    /** Takes the marks and channel lines off the chart. */
    fun clear() {
        job?.cancel()
        channelJob?.cancel()
        layer.clear()
        channelLayer.clear()
        marks = emptyList()
        channels = emptyList()
        channelGrid = null
        searched = null
        searchedArea = null
        searchKey = null
        saved.clear()
        updateChip()
    }

    // List -------------------------------------------------------------------------

    private fun showList() {
        panel?.dismiss()
        val unit = callbacks.depthUnit()
        val bands = StructureFinder.bands(unit)
        if (band !in bands.indices) band = 0
        val body = panels.body()
        val grid = if (cellMetres >= 1000) String.format(Locale.US, "%.1f km", cellMetres / 1000) else "${Math.round(cellMetres)} m"
        body.addView(panels.caption(
            "An automatic guess from the chart depths, not a survey: check each mark on your sounder. " +
                (if (whole) "Looked through all of $layerName" else "Looked through the depths of $layerName on screen") +
                " on a $grid grid: zoom in to find smaller structure.",
            topPaddingDp = 0
        ))
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        lateinit var bandRow: TextView
        bandRow = panels.row("Depths", bands[band].label) {
            panels.showChoicePanel("Depths", bands.map { it.label }, band) { i ->
                band = i
                bandRow.text = "Depths\n${bands[i].label}"
                fillList(list, unit)
                drawMarks()
            }
        }
        panels.addRow(body, bandRow)
        val details = listOf<ChannelFinder.Detail?>(null, ChannelFinder.Detail.FEWER, ChannelFinder.Detail.MORE)
        val detailNames = listOf("Off", "Fewer", "More")
        lateinit var channelRow: TextView
        channelRow = panels.row(CHANNELS_TITLE, detailNames[details.indexOf(channelDetail).coerceAtLeast(0)]) {
            panels.showChoicePanel(CHANNELS_TITLE, detailNames, details.indexOf(channelDetail).coerceAtLeast(0)) { i ->
                channelDetail = details[i]
                channelRow.text = "$CHANNELS_TITLE\n${detailNames[i]}"
                traceChannels()
            }
        }
        panels.addRow(body, channelRow)
        val caption = panels.caption("", topPaddingDp = 0)
        channelCaption = caption
        showChannelCaption()
        body.addView(caption)
        body.addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        fillList(list, unit)
        // A plain button, like the drift planner's "Clear the drift": the app shows "Clear" in red.
        body.addView(android.widget.Button(activity).apply {
            text = "Clear marks"
            isAllCaps = false
            applySecondaryStyle(palette)
            setOnClickListener {
                clear()
                panel?.dismiss()
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(8)
        })
        lateinit var shown: Dialog
        // A dialog says it was dismissed a moment later: by then a new list may have replaced it.
        shown = panels.showPanel("Structure", body, overMap = true, onDismiss = {
            if (panel === shown) {
                panel = null
                channelCaption = null
            }
            updateChip()
        })
        panel = shown
        updateChip()
    }

    private fun fillList(list: LinearLayout, unit: DepthUnit) {
        list.removeAllViews()
        val range = StructureFinder.bands(unit)[band]
        val shown = marks.withIndex().filter { range.holds(it.value) }
        when {
            marks.isEmpty() -> list.addView(panels.caption("No clear structure in these depths. Zoom in for smaller features, or look over rougher ground."))
            shown.isEmpty() -> list.addView(panels.caption("None in this depth range."))
        }
        for ((index, mark) in shown) panels.addRow(list, markRow(index, mark, unit))
        applyReadableText(list, palette)
    }

    /** One mark: tap to go to it, SAVE to keep it as a waypoint. */
    private fun markRow(index: Int, mark: StructureFinder.Mark, unit: DepthUnit): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = activity.roundedBackground(palette.raised, palette.border, UiRadius.ROW)
        setPadding(activity.dp(14), activity.dp(10), activity.dp(10), activity.dp(10))
        minimumHeight = activity.dp(56)
        val description = StructureFinder.describe(mark, unit)
        val detail = CoordinateFormatter.format(mark.lat, mark.lng) +
            if (mark.kind == StructureFinder.Kind.LEDGE) " · ${Math.round(mark.lengthM * unit.perMetre)} ${unit.label} long" else ""
        addView(TextView(activity).apply {
            text = "${index + 1}. $description\n$detail"
            textSize = 13f
            setLineSpacing(activity.dp(2).toFloat(), 1f)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val save = TextView(activity).apply {
            textSize = 10f
            gravity = Gravity.CENTER
            minWidth = activity.dp(52)
            minHeight = activity.dp(30)
            background = activity.roundedBackground(palette.surface, palette.border, 8)
            setPadding(activity.dp(8), activity.dp(6), activity.dp(8), activity.dp(6))
            fun showSaved(done: Boolean) {
                text = if (done) "SAVED" else "SAVE"
                isEnabled = !done
                alpha = if (done) 0.5f else 1f
                contentDescription = if (done) "Saved as a waypoint" else "Save as a waypoint"
            }
            showSaved(index in saved)
            setOnClickListener {
                if (saveMark(index, mark, unit) != null) showSaved(true)
            }
        }
        addView(save, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = activity.dp(8)
        })
        isClickable = true
        isFocusable = true
        contentDescription = "Go to mark ${index + 1}: $description"
        setOnClickListener { goTo(mark) }
    }

    /**
     * Moves the chart to [mark], putting it in the part of the screen the
     * list leaves clear (the top), at the same zoom.
     */
    private fun goTo(mark: StructureFinder.Mark) {
        val map = mapHolder.map ?: return
        callbacks.stopFollowing()
        val target = LatLng(mark.lat, mark.lng)
        val height = activity.resources.displayMetrics.heightPixels
        val centre = runCatching {
            val at = map.projection.toScreenLocation(target)
            map.projection.fromScreenLocation(PointF(at.x, at.y + height * LIST_CLEAR_SHIFT))
        }.getOrNull() ?: target
        map.animateCamera(CameraUpdateFactory.newLatLng(centre))
    }

    // Chart ------------------------------------------------------------------------

    private fun drawMarks() {
        val unit = callbacks.depthUnit()
        val range = StructureFinder.bands(unit).getOrNull(band) ?: return
        val features = marks.withIndex().filter { range.holds(it.value) }.map { (index, mark) ->
            ToolMarksLayer.point(mark.lat, mark.lng, colourOf(mark.kind), "${index + 1}", index)
        }
        if (marks.isEmpty()) layer.clear() else layer.show(GeoJson.featureCollection(features))
        updateChip()
    }

    /** Puts the channel lines on the chart, wider for the main channels. */
    private fun drawChannels() {
        val features = channels.withIndex().map { (index, line) ->
            val width = when {
                line.order >= 3 -> 3.2
                line.order == 2 -> 2.4
                else -> 1.6
            }
            ToolMarksLayer.line(line.points, CHANNEL_COLOUR, width = width, index = index)
        }
        if (features.isEmpty()) channelLayer.clear() else channelLayer.show(GeoJson.featureCollection(features))
        updateChip()
    }

    /** The caption under the channels row: what the lines are, or nothing while they're off. */
    private fun showChannelCaption() {
        val caption = channelCaption ?: return
        val detail = channelDetail
        caption.visibility = if (detail == null) View.GONE else View.VISIBLE
        if (detail == null) return
        caption.text = when {
            channelJob?.isActive == true -> "Tracing old channels and gullies…"
            channelGrid == null && channels.isEmpty() -> "Find structure again to trace old channels and gullies."
            else -> {
                val grid = if (channelCell >= 1000) String.format(Locale.US, "%.1f km", channelCell / 1000) else "${Math.round(channelCell)} m"
                "Lines: where the seabed's shape suggests old river channels and gullies. An automatic guess from the chart depths. " +
                    (if (channels.isEmpty()) "None found here" else "${channels.size} found") + " on a $grid grid."
            }
        }
    }

    /** Traces the channels again at the detail now chosen, from the depths kept (or the layer read again). */
    private fun traceChannels() {
        channelJob?.cancel()
        val detail = channelDetail
        if (detail == null) {
            channels = emptyList()
            drawChannels()
            showChannelCaption()
            return
        }
        val area = searchedArea ?: return
        val grid = channelGrid
        if (grid == null) {
            // Let go of under a memory squeeze: the search again, which keeps them anew.
            val overlay = searched ?: return
            searchKey = null
            find(overlay)
            return
        }
        channelJob = scope.launch {
            val result = try {
                withContext(Dispatchers.Default) {
                    ChannelFinder.find(grid, detail, within = { lat, lng -> area.contains(lat, lng) }, cancelled = { !isActive })
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                DiagnosticLog.logError(TAG, "channel tracing FAILED", error)
                null
            }
            channelJob = null
            if (result != null) {
                channels = result.lines
                channelCell = result.cellMetres
                drawChannels()
            } else {
                callbacks.toast("Couldn't trace the channels just now: try again")
            }
            showChannelCaption()
        }
        showChannelCaption()
    }

    private fun colourOf(kind: StructureFinder.Kind) = when (kind) {
        StructureFinder.Kind.PINNACLE -> "#FBBF24"
        StructureFinder.Kind.LEDGE -> "#F472B6"
        StructureFinder.Kind.HOLE -> "#60A5FA"
    }

    private companion object {
        const val TAG = "StructureFinder"

        /** The list covers the lower part of the screen: a mark gone to sits this share of the screen above the middle. */
        const val LIST_CLEAR_SHIFT = 0.29f

        /** How near a mark a tap counts as on it, for a finger on a 6 dp dot. */
        const val HIT_RADIUS_DP = 20

        /** About how wide the Clear button is, before it has been laid out. */
        const val CHIP_WIDTH_DP = 140

        /** Off, fewer or more channel lines (off by default). */
        const val PREF_CHANNELS = "structure_channels"
        const val CHANNELS_TITLE = "Old channels and gullies"
        const val CHANNEL_COLOUR = "#A78BFA"
    }
}
