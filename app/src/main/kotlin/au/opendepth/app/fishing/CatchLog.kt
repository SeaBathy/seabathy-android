package au.opendepth.app.fishing

import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import au.opendepth.app.R
import au.opendepth.app.conditions.ConditionsArea
import au.opendepth.app.conditions.ForecastField
import au.opendepth.app.conditions.SeaReading
import au.opendepth.app.data.CatchRepository
import au.opendepth.app.data.CatchStore
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.map.CatchOverlayController
import au.opendepth.app.map.DepthProfile
import au.opendepth.app.map.MapHolder
import au.opendepth.app.model.Catch
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavGeo
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.nav.RouteTides
import au.opendepth.app.storage.GpxExportService
import au.opendepth.app.tides.BiteTimes
import au.opendepth.app.ui.AppTheme
import au.opendepth.app.ui.CatchEditDialog
import au.opendepth.app.ui.CoordinateEditorDialog
import au.opendepth.app.ui.InfoCard
import au.opendepth.app.ui.PanelDialogs
import au.opendepth.app.ui.dp
import au.opendepth.app.ui.roundedBackground
import au.opendepth.app.ui.waypointPhotoFile
import au.opendepth.app.util.DisplayTime
import au.opendepth.app.util.GpxExporter
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.geometry.LatLng
import java.io.File
import java.util.Locale

/**
 * The catch log: a Catch chip under the top bar logs a catch at the boat (press and hold: at the
 * crosshair), saved at once; then what the sea, tide, moon, bite time and charted depth were
 * there is read from what is on the phone (nothing is downloaded) and kept with it. Catches show
 * on the chart, in a list (Settings > Boat and navigation > Catch log), in backups (they are a
 * setting) and as GPX. MainActivity builds this, passes on style rebuilds, map taps and photos,
 * and supplies [Callbacks].
 */
class CatchLog(
    private val activity: AppCompatActivity,
    private val panels: PanelDialogs,
    private val scope: CoroutineScope,
    private val preferences: SharedPreferences,
    gson: Gson,
    mapHolder: MapHolder,
    coordinateEditor: CoordinateEditorDialog,
    private val gpxExport: GpxExportService,
    private val photosDir: File,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun units(): NavUnits
        /** The GPS's last position and how old it is, ms; null without one. */
        fun boatFix(): Pair<Pair<Double, Double>, Long>?
        fun crosshair(): Pair<Double, Double>?
        fun isNavigating(): Boolean
        /** The saved sea conditions area covering a place, or null. Main thread. */
        fun seaArea(lat: Double, lng: Double): ConditionsArea?
        /** The sea at a place and time, from what is saved. Off the main thread. */
        fun seaAt(lat: Double, lng: Double, time: Long): SeaReading?
        /** The tides at a place, or why there are none. Off the main thread. */
        suspend fun tidesAt(lat: Double, lng: Double): RouteTides
        /** The tide screen's own tide line at a time, for when the tides there can't be read. */
        fun tideLine(time: Long): String?
        /** Where [tideLine]'s tide comes from, worded as [RouteTides.Known.source], for its credit; null when typed in. */
        fun tideLineSource(): String?
        /** The depth layers shown, top first. Main thread; read off it. */
        fun depthLayers(): List<DepthProfile.Layer>
        fun takePhoto(c: Catch)
        fun showSeaAndTide(lat: Double, lng: Double, name: String)
        fun jumpTo(lat: Double, lng: Double)
        fun closeSidePanel()
        fun toast(message: String)
    }

    private val palette = AppTheme.palette
    val store = CatchStore(CatchRepository(preferences, gson), au.opendepth.app.data.SyncTombstones(preferences))
    private val overlay = CatchOverlayController(activity, mapHolder, store.all)
    private val editor = CatchEditDialog(activity, panels, coordinateEditor, photosDir)
    private val biteDays = BiteTimes.Days()

    /** The records being read, by catch id. */
    private val reading = HashMap<String, Job>()
    private var editing: CatchEditDialog.Handle? = null
    /** Draws the Catches panel again while it is open. */
    private var listRefresh: (() -> Unit)? = null

    /** Draw catches on the chart. */
    var shownOnChart: Boolean
        get() = preferences.getBoolean(KEY_SHOWN, true)
        private set(value) = preferences.edit { putBoolean(KEY_SHOWN, value) }

    /** Show the Catch chip. */
    var buttonOnChart: Boolean
        get() = preferences.getBoolean(KEY_BUTTON, true)
        private set(value) = preferences.edit { putBoolean(KEY_BUTTON, value) }

    /** The Catch chip, for the column of status chips under the top bar. */
    val chip: View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(activity.dp(10), activity.dp(6), activity.dp(12), activity.dp(6))
        elevation = activity.dp(4).toFloat()
        background = activity.roundedBackground(CHIP_FILL, palette.border, 16)
        contentDescription = "Log a catch at the boat. Press and hold to log it at the crosshair"
        addView(ImageView(activity).apply {
            setImageResource(R.drawable.ic_wpt_fish)
            imageTintList = ColorStateList.valueOf(palette.primaryText)
        }, LinearLayout.LayoutParams(activity.dp(18), activity.dp(18)).apply { marginEnd = activity.dp(6) })
        addView(TextView(activity).apply {
            text = "Catch"
            textSize = 13f
            setTextColor(palette.primaryText)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
        })
        setOnClickListener { log(atCrosshair = false) }
        setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            log(atCrosshair = true)
            true
        }
    }

    fun load() {
        store.load()
        overlay.setVisible(shownOnChart)
        refreshChip()
    }

    /**
     * The style was rebuilt: the catches go back on it. The first time, the depth layers and sea
     * areas are known, so a catch logged lately whose record was never read (the app was closed
     * before it finished) is read now.
     */
    fun install() {
        overlay.install()
        if (missingRead) return
        missingRead = true
        CatchRecords.needingRead(store.all, System.currentTimeMillis()).forEach { if (!reading.containsKey(it.id)) read(it) }
    }

    /** [install] has looked for catches whose record was never read. */
    private var missingRead = false

    /** Shown when the setting is on, and out of the navigation display's way while it shows. */
    fun refreshChip() {
        chip.visibility = if (buttonOnChart && !callbacks.isNavigating()) View.VISIBLE else View.GONE
    }

    // Logging ---------------------------------------------------------------------------

    /** Logs a catch now: at the boat with a fresh GPS fix, else (or when asked) at the crosshair. */
    private fun log(atCrosshair: Boolean) {
        val fix = callbacks.boatFix()
        val place = CatchPlacement.choose(fix?.first, fix?.second ?: Long.MAX_VALUE, callbacks.crosshair(), atCrosshair)
        if (place == null) {
            callbacks.toast("The chart isn't ready yet: try again in a moment")
            return
        }
        if (!atCrosshair && place.at == Catch.AT_CROSSHAIR) callbacks.toast("No recent GPS position: the catch is at the crosshair")
        val c = store.add(place.lat, place.lng, place.at, System.currentTimeMillis())
        // Saved straight away: a busy moment never loses it, even before the form is filled in.
        store.save()
        changed(c)
        read(c)
        edit(c)
    }

    /**
     * Reads what the sea, tide, moon, bite time and charted depth were at [c]'s place and time,
     * from what is on the phone, off the main thread, and keeps it with the catch. Nothing is
     * downloaded, so no forecast calls are spent.
     */
    private fun read(c: Catch, keep: CatchRecords.Read? = null) {
        val id = c.id
        val time = c.takenMillis
        val lat = c.lat
        val lng = c.lng
        val area = callbacks.seaArea(lat, lng)
        val seaFrom = area?.forecast?.let { f -> CatchRecords.seaSources(area.isBackup, f.has(ForecastField.GUST), area.windFromBackup) }
        val layers = callbacks.depthLayers()
        val zone = DisplayTime.zoneId
        reading.remove(id)?.cancel()
        reading[id] = scope.launch {
            val me = coroutineContext[Job]
            try {
                fill(id, time, lat, lng, seaFrom, layers, zone, keep)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DiagnosticLog.logError(TAG, "catch record FAILED", e)
            } finally {
                // Not a newer read's entry: this one may have been replaced by it.
                if (reading[id] === me) reading.remove(id)
            }
            store.byId(id)?.let(::changed)
        }
    }

    /**
     * [read]'s work: the record for the catch [id] at [time], [lat]/[lng], kept unless it was moved
     * meanwhile; [keep]'s sea and tide fill in what can't be read now (see [CatchRecords.carryOver]).
     */
    private suspend fun fill(
        id: String, time: Long, lat: Double, lng: Double, seaFrom: String?, layers: List<DepthProfile.Layer>, zone: java.time.ZoneId,
        keep: CatchRecords.Read?
    ) {
        val tides = try {
            withContext(Dispatchers.Default) { callbacks.tidesAt(lat, lng) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            RouteTides.Missing("The tides here couldn't be read.")
        }
        val known = tides as? RouteTides.Known
        val record = withContext(Dispatchers.IO) {
            val sea = runCatching { callbacks.seaAt(lat, lng, time) }
                .onFailure { DiagnosticLog.logError(TAG, "catch sea reading FAILED", it) }
                .getOrNull()
            var depth: Double? = null
            var layer: DepthProfile.Layer? = null
            for (l in layers) {
                val d = l.sample(lat, lng)
                if (d != null && d.isFinite()) {
                    depth = d
                    layer = l
                    break
                }
            }
            val heightAt: ((Long) -> Double?)? = known?.let { k -> { t: Long -> k.aboveDatum(t)?.plus(k.shownOffsetM) } }
            val tideM = heightAt?.invoke(time)
            val trend = heightAt?.let { CatchRecords.tideTrend(it, time) }
            val from = time - BITES_BEFORE_MS
            val to = time + BITES_AFTER_MS
            val extremes = heightAt?.let { CatchRecords.tideExtremes(it, from - BiteTimes.REACH_MS, to + BiteTimes.REACH_MS) }.orEmpty()
            val window = BiteTimes.at(biteDays.windows(from, to, lat, lng, zone, extremes), time)
            val sky = biteDays.astro(DisplayTime.startOfDay(time, 0, zone), DisplayTime.startOfDay(time, 1, zone), lat, lng)
            val clock = { t: Long -> DisplayTime.format("HH:mm", t, zone, Locale.US) }
            CatchRecords.build(
                reading = sea, seaFrom = seaFrom,
                tideM = tideM, tideTrend = trend, tideSource = known?.source,
                sky = sky, bite = window, time = time, clock = clock,
                depthM = depth, depthLayer = layer?.name, depthCredit = layer?.credit
            )
        }
        val now = store.byId(id) ?: return
        // Moved meanwhile: the read for the new time or place has the say.
        if (now.takenMillis != time || now.lat != lat || now.lng != lng) return
        // No tide here: the tide screen's line, with its source so its credit shows with it.
        val line = if (record.tideM == null) callbacks.tideLine(time) else null
        val fresh = CatchRecords.Read(if (line != null) record.copy(tideSource = callbacks.tideLineSource()) else record, listOfNotNull(line))
        val read = CatchRecords.carryOver(keep, fresh)
        now.record = read.record
        now.conditions = read.conditions
        store.save()
    }

    /** A catch's editor is open: a sync waits until it closes, so it never edits a catch replaced under it. */
    val isEditing: Boolean get() = editing?.isShowing == true

    /** A sync replaced the catches: drawn and listed again. */
    fun syncChanged() = changed(null)

    /** Draws, lists and shows [c] again after a change. */
    private fun changed(c: Catch?) {
        overlay.render()
        if (c != null) editing?.takeIf { it.isShowing && it.catchId == c.id }?.recordChanged()
        listRefresh?.invoke()
    }

    // Editing ---------------------------------------------------------------------------

    fun edit(c: Catch) {
        editing?.takeIf { it.isShowing }?.dismiss()
        editing = editor.show(c, CatchEditDialog.Actions(
            units = callbacks::units,
            recentSpecies = { store.recentSpecies() },
            isReading = { reading.containsKey(it.id) },
            onChanged = {
                store.save()
                changed(it)
            },
            onMoved = { moved, fromLat, fromLng, fromMillis ->
                store.save()
                // Nudged at the same time: what was kept when caught stays where the phone no longer has it.
                val nudged = fromMillis == moved.takenMillis &&
                    NavGeo.distanceM(fromLat, fromLng, moved.lat, moved.lng) <= CatchRecords.CARRY_MAX_M
                read(moved, keep = moved.record?.takeIf { nudged }?.let { CatchRecords.Read(it, moved.conditions) })
                changed(moved)
            },
            onJumpTo = {
                callbacks.closeSidePanel()
                panels.dismissAll()
                callbacks.jumpTo(it.lat, it.lng)
            },
            onDelete = ::delete,
            onAddPhoto = callbacks::takePhoto,
            onSeaAndTide = { callbacks.showSeaAndTide(it.lat, it.lng, it.title) }
        ))
    }

    private fun delete(c: Catch) {
        reading.remove(c.id)?.cancel()
        store.remove(c)
        store.save()
        changed(null)
        // Only a plain name in the photos folder: a restored backup's list isn't trusted.
        val file = c.photo?.let { waypointPhotoFile(photosDir, it) }
        if (file != null) scope.launch(Dispatchers.IO) { file.delete() }
    }

    private fun confirmDelete(c: Catch) {
        panels.confirm("Delete this catch?", if (c.photo != null) "Its photo goes too." else null, confirmLabel = "Delete") { delete(c) }
    }

    /**
     * The camera came back for catch [id]: the photo is made upright and smaller ([shrink], off
     * the main thread) and kept in place of any it had, then the catch opens again.
     */
    fun photoTaken(id: String, file: File, saved: Boolean, shrink: (File) -> Unit) {
        scope.launch {
            val ok = saved && withContext(Dispatchers.IO) {
                runCatching {
                    check(file.exists() && file.length() > 0L)
                    shrink(file)
                }.isSuccess
            }
            val c = store.byId(id)
            if (!ok || c == null) {
                withContext(Dispatchers.IO) { file.delete() }
                if (saved && c != null) callbacks.toast("Couldn't save the photo")
                return@launch
            }
            val old = c.photo?.takeIf { it != file.name }?.let { waypointPhotoFile(photosDir, it) }
            c.photo = file.name
            c.updated = System.currentTimeMillis()
            store.save()
            changed(c)
            if (old != null) withContext(Dispatchers.IO) { old.delete() }
            edit(c)
        }
    }

    // On the chart ----------------------------------------------------------------------

    /** A tap on the chart: the catch there opens as a card; false when there is none. */
    fun showAt(lat: Double, lng: Double): Boolean {
        val id = overlay.catchIdAt(LatLng(lat, lng)) ?: return false
        val c = store.byId(id) ?: return false
        if (activity.isFinishing || activity.isDestroyed) return true
        val format = NavFormat(callbacks.units())
        InfoCard(activity).apply {
            badge = "Catch"
            badgeColour = Color.parseColor(BADGE_COLOUR)
            title = c.title
            subtitle = (listOf(stamp(c.takenMillis)) + CatchRecords.aboutWords(c)).joinToString(" · ")
            val lines = c.conditions + CatchRecords.lines(c.record, format)
            if (lines.isNotEmpty()) paragraphs += lines.joinToString("\n")
            if (reading.containsKey(c.id)) paragraphs += "Reading the sea, tide and depth saved on the phone…"
            val credits = CatchRecords.credits(c.record)
            if (credits.isNotEmpty()) fine = credits.joinToString("\n") + "\nA guide only, not for navigation."
            actions += InfoCard.Action("Delete", destructive = true) { confirmDelete(c) }
            actions += InfoCard.Action("Sea and tide here") { callbacks.showSeaAndTide(c.lat, c.lng, c.title) }
            actions += InfoCard.Action("Edit", primary = true) { edit(c) }
        }.show()
        return true
    }

    // The list --------------------------------------------------------------------------

    /** The species shown in the list, or null for all; kept while the app runs. */
    private var speciesFilter: String? = null

    /** Settings > Boat and navigation > Catch log: the switches, a species filter and the catches, newest first. */
    fun showList() {
        val body = panels.body()
        var limit = PAGE
        fun render() {
            body.removeAllViews()
            panels.addRow(body, panels.row("Show catches on the chart", if (shownOnChart) "On" else "Off") {
                shownOnChart = !shownOnChart
                overlay.setVisible(shownOnChart)
                render()
            })
            panels.addRow(body, panels.row(
                "Catch button on the chart",
                if (buttonOnChart) "On: tap to log a catch at the boat, press and hold for the crosshair" else "Off"
            ) {
                buttonOnChart = !buttonOnChart
                refreshChip()
                render()
            })
            val counts = store.speciesCounts()
            val filter = speciesFilter?.takeIf { f -> counts.any { it.first.equals(f, ignoreCase = true) } }
            speciesFilter = filter
            if (counts.isNotEmpty()) {
                val shownCount = CatchStore.listed(store.all, filter).size
                panels.addRow(body, panels.row("Species", "${filter ?: "All"} ($shownCount)") {
                    val labels = listOf("All species (${store.all.size})") + counts.map { (name, n) -> "$name ($n)" }
                    val selected = if (filter == null) 0 else 1 + counts.indexOfFirst { it.first.equals(filter, ignoreCase = true) }
                    panels.showChoicePanel("Species", labels, selected) { i ->
                        speciesFilter = if (i == 0) null else counts[i - 1].first
                        limit = PAGE
                        render()
                    }
                })
            }
            val listed = CatchStore.listed(store.all, filter)
            if (listed.isEmpty()) {
                body.addView(panels.caption(
                    "No catches yet. Tap Catch on the chart to log one at the boat, or press and hold it to log one at the crosshair. " +
                        "The sea, tide, moon, bite time and depth then are kept with it.",
                    topPaddingDp = 8
                ))
            } else {
                body.addView(panels.sectionHeader(if (listed.size == 1) "1 CATCH" else "${listed.size} CATCHES"))
                val format = NavFormat(callbacks.units())
                for (c in listed.take(limit)) {
                    panels.addRow(body, panels.row(CatchRecords.listTitle(c), CatchRecords.listDetail(c, format, ::stamp)) { edit(c) }.apply {
                        contentDescription = CatchRecords.listLine(c, format, ::stamp)
                    })
                }
                if (listed.size > limit) {
                    panels.addRow(body, panels.row("Show more", "${listed.size - limit} more") {
                        limit += PAGE
                        render()
                    })
                }
            }
            body.addView(panels.caption(
                "Catches stay on this phone and go into backups. Share as GPX sends the ones listed, with the sea and tide " +
                    "when caught and the credits of that data. Not shown in 3D.",
                topPaddingDp = 8
            ))
        }
        render()
        listRefresh = { render() }
        panels.showPanel("Catches", body, actionLabel = "Share as GPX", onAction = { share(CatchStore.listed(store.all, speciesFilter)) },
            onDismiss = { listRefresh = null })
    }

    /** "Catch log" above the waypoint list in the Layers drawer. */
    fun addDrawerLink(list: View) {
        val parent = list.parent as? LinearLayout ?: return
        val link = TextView(activity).apply {
            text = "Catch log"
            textSize = 13f
            setTextColor(Color.parseColor(LINK_COLOUR))
            contentDescription = "Catch log: your catches with the sea and tide when caught"
            setPadding(activity.dp(16), activity.dp(2), activity.dp(16), activity.dp(10))
            setOnClickListener {
                callbacks.closeSidePanel()
                showList()
            }
        }
        parent.addView(link, parent.indexOfChild(list))
    }

    /** Shares [catches] (oldest first) as a GPX file. */
    private fun share(catches: List<Catch>) {
        if (catches.isEmpty()) {
            callbacks.toast("No catches to share")
            return
        }
        // Written now, on this thread: the catches can change while the file is saved.
        val gpx = GpxExporter.buildCatches(catches.sortedBy { it.takenMillis }, NavFormat(callbacks.units()))
        scope.launch {
            val intent = withContext(Dispatchers.IO) {
                runCatching { gpxExport.buildCatchesShareIntent(gpx) }
                    .onFailure { DiagnosticLog.logError(TAG, "catch GPX FAILED", it) }
                    .getOrNull()
            }
            if (intent == null) {
                callbacks.toast("Couldn't create the GPX file")
                return@launch
            }
            runCatching { activity.startActivity(intent) }.onFailure { callbacks.toast("No app available to receive the GPX file") }
        }
    }

    fun release() {
        reading.values.forEach { it.cancel() }
        reading.clear()
        editing?.takeIf { it.isShowing }?.dismiss()
        editing = null
        listRefresh = null
    }

    private fun stamp(millis: Long): String = DisplayTime.format("EEE d MMM HH:mm", millis) + (DisplayTime.tag(millis)?.let { " $it" }.orEmpty())

    companion object {
        private const val TAG = "CatchLog"
        const val KEY_SHOWN = "catch_shown"
        const val KEY_BUTTON = "catch_button"
        private const val PAGE = 50
        private const val CHIP_FILL = 0xE6111827.toInt()
        private const val BADGE_COLOUR = "#0E3A52"
        private const val LINK_COLOUR = "#2DD4BF"
        /** The bite times read round a catch: the one it is in, else the next. */
        private const val BITES_BEFORE_MS = 3 * 3_600_000L
        private const val BITES_AFTER_MS = 24 * 3_600_000L
    }
}
