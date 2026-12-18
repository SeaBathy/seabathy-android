package au.opendepth.app.conditions

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.edit
import androidx.core.net.toUri
import au.opendepth.app.conditions.PointSeries.Series
import au.opendepth.app.conditions.PointSeries.Track
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.nav.RouteTides
import au.opendepth.app.tides.SunMoon
import au.opendepth.app.ui.AppTheme
import au.opendepth.app.ui.PanelDialogs
import au.opendepth.app.ui.SeriesGraphView
import au.opendepth.app.ui.UiRadius
import au.opendepth.app.ui.applyPrimaryStyle
import au.opendepth.app.ui.applySecondaryStyle
import au.opendepth.app.ui.dp
import au.opendepth.app.ui.roundedBackground
import au.opendepth.app.util.DisplayTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Sea and tide at <name>": a graph of up to two of wind, current, waves, the forecast's sea
 * temperature and the tide at one place, past and forecast, over 1, 3 or 7 days. Reads only what
 * is saved (the sea conditions area covering the place and the tides there): nothing is
 * downloaded, so it works offline and spends none of the free forecast's calls.
 */
class PointForecastPanel(
    private val context: Context,
    private val panels: PanelDialogs,
    private val preferences: SharedPreferences,
    private val units: () -> NavUnits,
    private val scope: CoroutineScope,
    private val source: Source
) {
    /** Where the panel reads from. */
    interface Source {
        /** The saved area covering a place, or null. Main thread. */
        fun areaAt(lat: Double, lng: Double): ConditionsArea?
        /** Whether a place is sea by the coastline the colours are cut at; null when that can't tell. Off the main thread. */
        fun seaAt(lat: Double, lng: Double): Boolean?
        /** The tides at a place as the tide screen shows them, or why there are none. Off the main thread. */
        suspend fun tidesAt(lat: Double, lng: Double): RouteTides
        /** Opens the Sea conditions panel. */
        fun openConditions()
    }

    private val palette = AppTheme.palette

    /** The days shown, kept while the app runs. */
    private var spanDays = 3

    /** What was read for the place, once. */
    private class Loaded(
        val area: ConditionsArea?,
        val tracks: Map<Series, Track>,
        val tides: RouteTides?,
        val onLand: Boolean
    )

    /** Opens the graph for [lat]/[lng], titled with [name]. */
    fun show(lat: Double, lng: Double, name: String) {
        // Kept while the panel is open: a download in the background replaces the saved area, not this one.
        val area = source.areaAt(lat, lng)
        val body = panels.body()
        body.addView(panels.caption("Reading what is saved here…", topPaddingDp = 0))
        var job: Job? = null
        val dialog = panels.showPanel("Sea and tide at $name", body, onDismiss = { job?.cancel() })
        job = scope.launch {
            val now = System.currentTimeMillis()
            val tides = try {
                // Off the main thread: the tide station and gauge lists are read from the app on first use.
                withContext(Dispatchers.Default) { source.tidesAt(lat, lng) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                RouteTides.Missing("The tides here couldn't be read.")
            }
            val known = tides as? RouteTides.Known
            val loaded = withContext(Dispatchers.IO) {
                val sea = runCatching { source.seaAt(lat, lng) }.getOrNull()
                val tideAt = known?.let { k -> { t: Long -> k.aboveDatum(t)?.plus(k.shownOffsetM) } }
                val tracks = PointSeries.build(area, tideAt, lat, lng, now - MAX_SPAN_MS / 4, now + MAX_SPAN_MS, sea = sea)
                val onLand = area?.forecast != null && area.contains(lat, lng) && SeaReadings.forecastAt(area, lat, lng, sea) == null
                Loaded(area, tracks, tides, onLand)
            }
            if (!dialog.isShowing) return@launch
            fill(body, dialog, loaded, lat, lng, now)
        }
    }

    private fun fill(body: LinearLayout, dialog: Dialog, loaded: Loaded, lat: Double, lng: Double, now: Long) {
        body.removeAllViews()
        // Times in another zone than the phone's: say which.
        DisplayTime.header(now)?.let { body.addView(panels.caption(it, topPaddingDp = 0)) }
        val area = loaded.area
        if (area == null) {
            body.addView(text("No sea conditions saved here", 15f, bold = true).apply { setPadding(context.dp(2), context.dp(4), 0, context.dp(4)) })
            body.addView(panels.caption("Save the sea conditions for this area to see its wind, current, waves and sea temperature. Nothing is downloaded from here.", topPaddingDp = 0))
            panels.addRow(body, button("Sea conditions") {
                dialog.dismiss()
                source.openConditions()
            })
        } else if (loaded.onLand) {
            body.addView(panels.caption("This place is on land by the coastline: no sea readings here.", topPaddingDp = 0))
        }
        val section = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        body.addView(section)
        render(section, loaded, lat, lng, now)
    }

    private fun render(section: LinearLayout, loaded: Loaded, lat: Double, lng: Double, now: Long) {
        section.removeAllViews()
        val tracks = loaded.tracks
        if (tracks.isEmpty()) {
            val tideReason = (loaded.tides as? RouteTides.Missing)?.reason
            if (loaded.area != null || tideReason != null) {
                section.addView(panels.caption("Nothing saved here to draw." + (tideReason?.let { " Tide: $it" } ?: ""), topPaddingDp = 4))
            }
            return
        }
        val format = NavFormat(units())
        val chosen1 = readChoice(KEY_LINE_1) ?: PointSeries.DEFAULT_LINE_1
        val chosen2 = if (preferences.getString(KEY_LINE_2, null) == NONE) null else readChoice(KEY_LINE_2) ?: PointSeries.DEFAULT_LINE_2
        // What can be drawn: the choice, else (for line 1) the first series there is.
        val have = tracks.keys
        val series1 = chosen1.takeIf { it in have } ?: PointSeries.ORDER.firstOrNull { it in have && it != chosen2 } ?: PointSeries.ORDER.first { it in have }
        val series2 = chosen2?.takeIf { it in have && it != series1 }
        val tideReason = (loaded.tides as? RouteTides.Missing)?.reason
        fun reason(s: Series) = PointSeries.missingReason(s, loaded.area, loaded.onLand, tideReason)
        /** Why the series chosen isn't drawn, for after its name: the tide's reasons name stations and menus, so keep their capitals. */
        fun why(s: Series) = reason(s).removeSuffix(".").let { if (s == Series.TIDE) it else it.replaceFirstChar(Char::lowercaseChar) }

        // Line 1 and line 2 ------------------------------------------------------------
        val value1 = if (chosen1 == series1) series1.label else "${series1.label} (${chosen1.label}: ${why(chosen1)})"
        panels.addRow(section, panels.row("Line 1", value1) {
            choose("Line 1", withNone = false, selected = series1, tracks = have, reason = ::reason) { picked ->
                // Picking line 2's series swaps the two.
                if (picked != null && picked == series2) save(KEY_LINE_2, series1)
                save(KEY_LINE_1, picked)
                render(section, loaded, lat, lng, now)
            }
        })
        val value2 = when {
            series2 != null -> series2.label
            chosen2 != null && chosen2 != series1 -> "None (${chosen2.label}: ${why(chosen2)})"
            else -> "None"
        }
        panels.addRow(section, panels.row("Line 2", value2) {
            choose("Line 2", withNone = true, selected = series2, tracks = have, reason = ::reason) { picked ->
                // Picking line 1's series swaps the two (or moves line 1 on to another).
                if (picked != null && picked == series1) {
                    (series2 ?: PointSeries.ORDER.firstOrNull { it in have && it != picked })?.let { save(KEY_LINE_1, it) }
                }
                save(KEY_LINE_2, picked)
                render(section, loaded, lat, lng, now)
            }
        })

        // Span -------------------------------------------------------------------------
        section.addView(spanRow(spanDays) { days ->
            spanDays = days
            render(section, loaded, lat, lng, now)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(2)
        })

        // The graph --------------------------------------------------------------------
        val shown = listOfNotNull(tracks[series1], series2?.let { tracks[it] })
        val window = PointSeries.window(shown, now, spanDays * DAY_MS)
        if (window == null) {
            section.addView(panels.caption("Nothing saved for these days here. The forecast may have run out: update it in Sea conditions.", topPaddingDp = 8))
        } else {
            val (from, to) = window
            val readout = text(PointSeries.readout(now.coerceIn(from, to), shown, format), 14f, bold = true).apply {
                setPadding(context.dp(2), context.dp(8), 0, context.dp(2))
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            val shading = nightsAt(lat, lng, from, to)
            val names = listOfNotNull(series1, series2).joinToString(" and ") { it.label.lowercase() }
            val graph = SeriesGraphView(context)
            graph.line1 = lineOf(tracks.getValue(series1))
            graph.line2 = series2?.let { tracks[it] }?.let(::lineOf)
            graph.nowMillis = now
            graph.windowStartMillis = from
            graph.windowEndMillis = to
            graph.days = spanDays
            graph.nights = shading
            graph.contentDescription = "Graph of $names, solid up to now and dashed ahead. Drag along it to read any time."
            graph.onScrub = { t -> readout.text = PointSeries.readout(t, shown, format) }
            section.addView(graph, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(8)
            })
            section.addView(readout)
            section.addView(panels.caption("Solid up to now, dashed for the forecast. Drag along the graph to read any time.", topPaddingDp = 2))
        }

        // Where it comes from --------------------------------------------------------------
        val area = loaded.area
        val forecastShown = shown.any { it.series != Series.TIDE }
        if (area != null && forecastShown) {
            val f = area.forecast
            val updated = "Sea conditions updated ${clock(area.fetchedMillis, now)}" + (f?.let { " · forecast to ${clock(it.endMillis, now)}" } ?: "")
            section.addView(panels.caption(updated, topPaddingDp = 6))
            // What the backup leaves out, as saved: under the backup the main wind (with gusts) may have come.
            val lacking = listOfNotNull(
                "currents".takeIf { f?.has(ForecastField.CURRENT_U) != true },
                "gusts".takeIf { f?.has(ForecastField.GUST) != true },
                "sea temperature".takeIf { f?.has(ForecastField.SEA_TEMP) != true }
            )
            val none = when (lacking.size) {
                0 -> null
                1 -> lacking[0]
                else -> lacking.dropLast(1).joinToString(", ") + " or " + lacking.last()
            }
            when {
                area.isBackup -> section.addView(panels.caption("Backup forecast" + (none?.let { ": no $it until the main one can be had." } ?: "."), topPaddingDp = 0))
                area.windFromBackup -> section.addView(panels.caption("The wind is the backup forecast's: no gusts until the main one can be had.", topPaddingDp = 0))
            }
            PointSeries.forecastCredit(area)?.let { section.addView(credit(it)) }
        }
        val known = loaded.tides as? RouteTides.Known
        if (known != null && shown.any { it.series == Series.TIDE }) {
            section.addView(panels.caption("Tide: ${known.source}. Heights as on the tide screen.", topPaddingDp = if (forecastShown) 2 else 6))
            if (known.credit.isNotEmpty()) section.addView(credit(known.credit))
        }
        section.addView(panels.caption("A guide only, not for navigation.", topPaddingDp = 2))
    }

    /** A credit under the graph; Open-Meteo's opens its site (it asks for a link next to its data). */
    private fun credit(text: String): TextView = panels.caption(text, topPaddingDp = 0).apply {
        if (text.contains("Open-Meteo")) setOnClickListener {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, "https://open-meteo.com/".toUri())) }
        }
    }

    private fun lineOf(track: Track): SeriesGraphView.Line {
        val u = units()
        val shown = DoubleArray(track.values.size) { PointSeries.shown(track.series, track.values[it], u) }
        val faint = track.faint?.let { f -> DoubleArray(f.size) { PointSeries.shown(track.series, f[it], u) } }
        // The arrows point where it goes, as in the values box: the wind's and the waves' come from the other way.
        val arrows = when (track.series) {
            Series.CURRENT -> track.directions
            Series.WIND -> track.directions?.let { d -> DoubleArray(d.size) { (d[it] + 180) % 360 } }
            else -> null
        }
        return SeriesGraphView.Line("${track.series.label}, ${PointSeries.unitLabel(track.series, u)}", track.times, shown, faint, arrows)
    }

    /**
     * The series to pick from: those not here greyed, with why; "None" first for line 2.
     * Tapping one reports it ([onPick] null for None).
     */
    private fun choose(
        title: String, withNone: Boolean, selected: Series?, tracks: Set<Series>,
        reason: (Series) -> String, onPick: (Series?) -> Unit
    ) {
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(4), context.dp(16), context.dp(10))
        }
        lateinit var dialog: Dialog
        val options: List<Series?> = (if (withNone) listOf<Series?>(null) else emptyList()) + PointSeries.ORDER
        for (option in options) {
            val missing = option?.takeIf { it !in tracks }?.let(reason)
            val isSelected = option == selected
            list.addView(TextView(context).apply {
                text = if (missing == null) option?.label ?: "None" else "${option?.label}\n$missing"
                textSize = 15f
                setTextColor(if (isSelected) palette.onAccent else palette.primaryText)
                background = context.roundedBackground(if (isSelected) palette.accent else palette.raised, palette.border, UiRadius.CONTROL)
                setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
                if (missing != null) {
                    alpha = 0.45f
                    isEnabled = false
                } else {
                    setOnClickListener {
                        dialog.dismiss()
                        if (option != selected) onPick(option)
                    }
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(9)
            })
        }
        dialog = panels.showPanel(title, list)
    }

    /** The 1, 3 and 7 day buttons, as on the tide screen, [days] picked. */
    private fun spanRow(days: Int, onPick: (Int) -> Unit) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        SPANS.forEachIndexed { i, n ->
            val b = Button(context).apply {
                text = if (n == 1) "1 day" else "$n days"
                isAllCaps = false
                if (n == days) applyPrimaryStyle(palette) else applySecondaryStyle(palette)
                textSize = 14f
                isSelected = n == days
                minWidth = 0
                minimumWidth = 0
                minHeight = context.dp(40)
                minimumHeight = context.dp(40)
                setPadding(context.dp(4), 0, context.dp(4), 0)
                setOnClickListener { if (n != days) onPick(n) }
            }
            addView(b, LinearLayout.LayoutParams(0, context.dp(40), 1f).apply { if (i > 0) marginStart = context.dp(6) })
        }
    }

    /** Sunset-to-sunrise spans between [from] and [to] at the place, for shading the graph. */
    private fun nightsAt(lat: Double, lng: Double, from: Long, to: Long): List<Pair<Long, Long>> {
        val days = generateSequence(DisplayTime.startOfDay(from - DAY_MS) + DAY_MS / 2) { it + DAY_MS }.takeWhile { it < to + DAY_MS }
        val suns = days.mapNotNull { SunMoon.sunTimes(it, lat, lng) }.toList()
        return suns.zipWithNext { today, tomorrow -> today.second to tomorrow.first }
    }

    private fun readChoice(key: String): Series? =
        preferences.getString(key, null)?.let { name -> Series.entries.firstOrNull { it.name == name } }

    private fun save(key: String, series: Series?) {
        preferences.edit { putString(key, series?.name ?: NONE) }
    }

    /** "14:05" today, else "Thu 14:05". */
    private fun clock(millis: Long, now: Long): String {
        val sameDay = DisplayTime.format("yyyyMMdd", millis) == DisplayTime.format("yyyyMMdd", now)
        return DisplayTime.format(if (sameDay) "HH:mm" else "EEE d MMM HH:mm", millis)
    }

    private fun text(value: String, size: Float, bold: Boolean = false) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(palette.primaryText)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun button(label: String, onClick: () -> Unit) = Button(context).apply {
        text = label
        isAllCaps = false
        applySecondaryStyle(palette)
        setOnClickListener { onClick() }
    }

    companion object {
        /** The series chosen for each line (a [Series] name, or [NONE] for line 2); main preferences, so backed up. */
        const val KEY_LINE_1 = "point_series_1"
        const val KEY_LINE_2 = "point_series_2"
        const val NONE = "NONE"
        val SPANS = listOf(1, 3, 7)
        private const val DAY_MS = 24 * 3_600_000L
        /** Read once for the longest span: a quarter of it back, all of it ahead. */
        private const val MAX_SPAN_MS = 7 * DAY_MS
    }
}
