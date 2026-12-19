package au.opendepth.app.tides

import android.app.DatePickerDialog
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import au.opendepth.app.R
import au.opendepth.app.nav.HeightUnit
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavGeo
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.ui.AppTheme
import au.opendepth.app.ui.PanelDialogs
import au.opendepth.app.ui.UiRadius
import au.opendepth.app.ui.applyPrimaryStyle
import au.opendepth.app.ui.applySecondaryStyle
import au.opendepth.app.ui.dp
import au.opendepth.app.ui.roundedBackground
import au.opendepth.app.util.DisplayTime
import java.time.Instant
import java.time.ZoneId
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the tide screen shows. */
data class TideView(
    val settings: TideSettings,
    /** The saved place's name, or null when following the boat. */
    val placeName: String?,
    val forecast: TideForecast?,
    val loading: Boolean,
    /** Long-range tides are being downloaded and analysed. */
    val saving: Boolean,
    val error: String?,
    /** When the place's saved tides end, even if that has passed; null when none are saved. */
    val savedUntilMillis: Long? = null,
    /** Following the boat with no GPS fix yet: the last known position is used. */
    val noFix: Boolean = false,
    /** Following the boat, and no position at all yet. */
    val noPosition: Boolean = false,
    /** The Queensland tide gauge whose official prediction applies here, if one does. */
    val officialStation: String? = null,
    /** Why its prediction couldn't be downloaded, the last time it was tried. */
    val officialError: String? = null,
    /** A manual tide on a mean-sea-level survey with no chart datum for here: not added to depths. */
    val manualNotAdded: Boolean = false
)

/**
 * The tide panels: the tide screen (now, a chart you can drag along, highs
 * and lows, offline storage), the "where" picker, place search and settings.
 */
class TideDialog(
    private val context: Context,
    private val panels: PanelDialogs,
    private val units: () -> NavUnits
) {
    private val palette = AppTheme.palette
    private var main: Dialog? = null

    /** The day the chart shows, kept while the screen is redrawn; 0 = today. */
    private var dayOffset = 0

    /** Days the chart shows: 1, 3, 5 or 7. */
    private var chartDays = 1

    /** Each day's sun and moon for the bite times, worked out once per place. */
    private val biteDays = BiteTimes.Days()

    interface MainActions {
        fun changeLocation()
        fun refresh()
        /** Keep how many days the chart shows. */
        fun setChartDays(days: Int)
        fun settings()
        fun saveOffline(period: SavePeriod)
        fun deleteSaved()
        /** Following the boat: save where it is as a place. */
        fun saveHereAsPlace()
    }

    val isShowing: Boolean get() = main?.isShowing == true

    fun closeMain() {
        main?.dismiss()
        main = null
    }

    fun showMain(view: TideView, actions: MainActions, resetDay: Boolean = false) {
        val format = NavFormat(units())
        if (resetDay) dayOffset = 0
        closeMain()
        val body = panels.body()
        val s = view.settings
        chartDays = TideChartSpan.validDays(s.chartDays)
        val now = System.currentTimeMillis()
        val forecast = view.forecast
        val offset = s.shownOffset(forecast)
        val curve = forecast?.curve?.takeIf { it.covers(now) }

        // Where ----------------------------------------------------------------
        val where = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = context.roundedBackground(palette.raised, palette.border, UiRadius.ROW)
            setPadding(context.dp(14), context.dp(10), context.dp(10), context.dp(10))
        }
        val whereText = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        whereText.addView(text(view.placeName ?: "Following you", 16f, bold = true).also {
            icon(it, if (view.placeName == null) R.drawable.ic_follow_me else R.drawable.ic_place_pin)
        })
        whereText.addView(text(whereLine(view, now), 12f, muted = true))
        where.addView(whereText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        where.addView(button("Change") { actions.changeLocation() })
        panels.addRow(body, where)
        if (s.mode == TideMode.MODEL) sourceLine(view)?.let { body.addView(panels.caption(it, topPaddingDp = 0)) }
        // Times in another zone than the phone's (Settings > Tides and sea conditions): say which.
        DisplayTime.header(now)?.let { body.addView(panels.caption(it, topPaddingDp = 0)) }

        when {
            s.mode == TideMode.OFF -> body.addView(panels.caption("Tides are off. Turn them on in Settings."))
            s.mode == TideMode.MANUAL -> {
                nowCard(body, format.tideHeight(s.manualHeightM), "Manual height", null)
                if (view.manualNotAdded) body.addView(panels.caption(MANUAL_NEEDS_DATUM))
            }
            (view.loading || view.saving) && curve == null ->
                body.addView(text("Getting tides…", 15f, bold = true).apply { setPadding(0, context.dp(16), 0, context.dp(16)) })
            curve == null -> {
                body.addView(text(view.error ?: "No tides downloaded for here yet.", 14f).apply { setPadding(0, context.dp(10), 0, context.dp(8)) })
                panels.addRow(body, button("Get tides", primary = true) { actions.refresh() })
            }
            else -> {
                val h = curve.heightAt(now)!! + offset
                val rate = curve.rateMPerHour(now) ?: 0.0
                val trend = when {
                    rate > 0.02 -> "▲ Rising ${format.tideRate(rate)}"
                    rate < -0.02 -> "▼ Falling ${format.tideRate(-rate)}"
                    else -> "■ Slack"
                }
                val next = curve.nextExtremes(now, 1).firstOrNull()?.let {
                    "${if (it.isHigh) "High" else "Low"} ${clock(it.timeMillis, now)} · " +
                        "${format.tideHeight(it.heightM + offset)} · in ${inHours(it.timeMillis - now)}"
                }
                nowCard(body, format.tideHeight(h), trend, next)
                // With tides saved offline, a failed forecast update (no signal at sea) doesn't matter.
                val savedAhead = (view.savedUntilMillis ?: 0L) > now
                if (view.error != null && !savedAhead && forecast.station == null && forecast.gauge == null) body.addView(panels.caption("Couldn't update: ${view.error}"))
                chartSection(body, forecast, offset, now, actions, bites = s.biteTimes)
            }
        }

        if (s.mode == TideMode.MODEL) offlineSection(body, view, actions)

        val buttons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        if (s.mode == TideMode.MODEL) {
            buttons.addView(button("Refresh") { actions.refresh() }, LinearLayout.LayoutParams(0, context.dp(46), 1f))
        }
        buttons.addView(button("Settings") { actions.settings() }, LinearLayout.LayoutParams(0, context.dp(46), 1f).apply {
            if (s.mode == TideMode.MODEL) marginStart = context.dp(8)
        })
        body.addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(14)
        })
        body.addView(
            panels.caption(
                if (s.mode == TideMode.MODEL && forecast?.station != null && forecast.tenMinute) {
                    "Heights above the lowest tide (chart datum, LAT), as published: Maritime Safety Queensland's official " +
                        "predictions every 10 minutes, and its highs and lows. Weather can make the real tide higher or lower. " +
                        "Tide predictions © State of Queensland (Department of Transport and Main Roads), CC BY 4.0."
                } else if (s.mode == TideMode.MODEL && forecast?.station != null) {
                    "Heights above the lowest tide (chart datum, LAT), as published. Highs and lows are Maritime Safety " +
                        "Queensland's official predictions; the curve between them is drawn from them. Weather can make the " +
                        "real tide higher or lower. Tide predictions © State of Queensland (Department of Transport and Main Roads), CC BY 4.0."
                } else if (s.mode == TideMode.MODEL && forecast?.gauge != null) {
                    (when {
                        !s.showsChartDatum(forecast) -> "Heights from the gauge's mean sea level. "
                        !s.chartDatumAuto -> "Heights above the chart datum typed in Settings. "
                        else -> "Heights above the lowest tide (LAT) worked out from the gauge's constants; a tide table's " +
                            "chart datum can be up to about 45 cm lower, or a few cm higher: type it in Settings to use it. "
                    }) +
                        "Worked out on this phone from the tide gauge's harmonic constants: ${GaugeIndex.CREDIT}, " +
                        "from GESLA-4 sea level records. Weather can make the real tide higher or lower. Not an official tide table."
                } else {
                    (if (s.showsChartDatum(forecast)) "Heights above the lowest tide (chart datum, LAT), like a tide table. "
                    else "Heights from mean sea level — lows read below zero until the lowest tide here is worked out (needs a connection, once). ") +
                        "Modelled tides, worked out from Open-Meteo data (CC BY 4.0, E.U. Copernicus Marine Service). " +
                        "Not an official tide table."
                }
            )
        )
        // The old panel's dismiss runs after this one is shown: only clear [main] if it is still this panel.
        var shown: Dialog? = null
        shown = panels.showPanel("Tides", body, onDismiss = { if (main === shown) main = null })
        main = shown
    }

    /**
     * Which tides these are: "Official prediction: Mackay (Maritime Safety Queensland)",
     * "Tide gauge: Fremantle (TICON-4), not an official prediction", or the model (and why, near a Queensland
     * gauge). Null before there are any.
     */
    private fun sourceLine(view: TideView): String? {
        val f = view.forecast
        f?.station?.let { return "Official prediction: ${it.name} (Maritime Safety Queensland)" }
        // How far away the gauge is, the line above says.
        val shown = f?.gauge?.let { "Tide gauge: ${it.name} (TICON-4), not an official prediction" }
            ?: "Modelled tides (Open-Meteo), not an official prediction"
        val station = view.officialStation ?: return shown.takeIf { f != null }
        return when {
            view.loading -> "Getting the official prediction for $station…"
            view.officialError != null -> "$shown. The official prediction for $station couldn't be downloaded: ${view.officialError}"
            else -> "$shown, until the official prediction for $station is downloaded."
        }
    }

    /**
     * "Tide point 10.8 km NE of Mackay · updated 21:41", or "Tide gauge 3.2 km E of Airlie Beach"
     * for official tides and a tide gauge's.
     */
    private fun whereLine(view: TideView, now: Long): String {
        val s = view.settings
        if (s.mode == TideMode.MANUAL) return "Manual tide from your tide table"
        if (s.mode == TideMode.OFF) return "Tides off"
        val f = view.forecast ?: return when {
            view.placeName != null -> "Saved place"
            view.noPosition -> "Waiting for the GPS"
            else -> "Tides where you are, as you travel"
        }
        val here = if (view.noFix) "your last position" else "you"
        val of = view.placeName ?: here
        val km = f.modelDistanceM / 1000
        if (f.station != null || f.gauge != null) {
            return if (km < 1) {
                "Tide gauge at ${view.placeName ?: if (view.noFix) "your last position" else "your position"}"
            } else {
                String.format(Locale.US, "Tide gauge %.1f km %s of %s", km, compass(NavGeo.bearing(f.requestLat, f.requestLng, f.modelLat, f.modelLng)), of)
            }
        }
        val point = if (km < 1) {
            "Tide point at ${view.placeName ?: if (view.noFix) "your last position" else "your position"}"
        } else {
            val dir = compass(NavGeo.bearing(f.requestLat, f.requestLng, f.modelLat, f.modelLng))
            String.format(Locale.US, "Tide point %.1f km %s of %s", km, dir, of)
        }
        return "$point · updated ${clock(f.fetchedMillis, now)}"
    }

    // Chart -----------------------------------------------------------------------

    private fun chartSection(body: LinearLayout, forecast: TideForecast, offset: Double, now: Long, actions: MainActions, bites: Boolean) {
        val curve = forecast.curve
        val section = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        body.addView(section, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(10)
        })
        val lastDay = TideChartSpan.lastDay(curve.endMillis, now, DisplayTime.zoneId)
        val firstDay = TideChartSpan.FIRST_DAY
        dayOffset = dayOffset.coerceIn(firstDay, lastDay)

        fun render() {
            section.removeAllViews()
            val days = chartDays
            val nav = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            // The arrows move by the days shown.
            val prev = iconButton(R.drawable.ic_chevron_left, if (days == 1) "Previous day" else "Previous $days days") {
                dayOffset = TideChartSpan.previous(dayOffset, days); render()
            }.apply {
                isEnabled = dayOffset > firstDay
                alpha = if (isEnabled) 1f else 0.3f
            }
            val next = iconButton(R.drawable.ic_chevron_right, if (days == 1) "Next day" else "Next $days days") {
                dayOffset = TideChartSpan.next(dayOffset, days, lastDay); render()
            }.apply {
                isEnabled = dayOffset < lastDay
                alpha = if (isEnabled) 1f else 0.3f
            }
            val zone = DisplayTime.zoneId
            val (start, end) = TideChartSpan.window(now, dayOffset, days, zone)
            // Bite times over the chart and the days listed under it, starred by the tides shown.
            val windows = if (!bites) emptyList() else {
                val from = minOf(start, startOfDay(now, dayOffset))
                val to = maxOf(end, startOfDay(now, dayOffset + days))
                biteDays.windows(
                    from, to, forecast.requestLat, forecast.requestLng, zone,
                    curve.extremes(from - BiteTimes.REACH_MS, to + BiteTimes.REACH_MS)
                )
            }
            val label = text(if (days == 1) dayLabel(dayOffset, now) else TideChartSpan.rangeLabel(start, end, now, zone), 15f, bold = true).apply {
                gravity = Gravity.CENTER
                setOnClickListener { pickDate(now, firstDay, lastDay) { picked -> dayOffset = picked; render() } }
                contentDescription = "Choose a date"
            }
            nav.addView(prev, LinearLayout.LayoutParams(context.dp(48), context.dp(44)))
            nav.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (dayOffset != 0) {
                nav.addView(button("Today") { dayOffset = 0; render() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, context.dp(40)).apply {
                    marginEnd = context.dp(6)
                })
            }
            nav.addView(next, LinearLayout.LayoutParams(context.dp(48), context.dp(44)))
            section.addView(nav)
            section.addView(spanRow(days) { picked ->
                chartDays = picked
                actions.setChartDays(picked)
                render()
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(6)
            })

            section.addView(TideGraphView(context).apply {
                this.curve = curve
                heightFormat = NavFormat(units())
                offsetM = offset
                nowMillis = now
                windowStartMillis = start
                spanMillis = end - start
                this.days = days
                nights = nights(forecast, start - DAY_MS, end + DAY_MS)
                biteWindows = windows
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(4)
            })
            var gapDp = 6
            // Tides that stop inside the chart: say when, and how to see further.
            TideChartSpan.endsInside(curve.endMillis, end)?.let {
                section.addView(panels.caption(TideChartSpan.endCaption(it, now, official = forecast.station != null, zone = zone, gauge = forecast.gauge != null), topPaddingDp = gapDp))
                gapDp = 2
            }
            // One day's sun and moon here; with more days each day's are in its heading below.
            if (days == 1) {
                section.addView(panels.caption(sunAndMoon(forecast, startOfDay(now, dayOffset), startOfDay(now, dayOffset + 1)), topPaddingDp = gapDp))
                gapDp = 2
                biteLine(windows, startOfDay(now, dayOffset), startOfDay(now, dayOffset + 1))?.let { (line, spoken) ->
                    section.addView(panels.caption(line, topPaddingDp = gapDp).apply { contentDescription = spoken })
                }
            }
            section.addView(panels.caption("Drag along the chart to see the tide at any time.", topPaddingDp = gapDp))

            section.addView(panels.sectionHeader("HIGHS AND LOWS"))
            // The days shown, at least three; calendar days (a daylight-saving day is 23 or 25 hours), not 24-hour steps.
            val listDays = maxOf(3, days)
            val from = startOfDay(now, dayOffset)
            val to = startOfDay(now, dayOffset + listDays)
            val extremes = curve.extremes(from, to).filter { it.timeMillis < to }
            for (k in 0 until listDays) {
                val dayStart = startOfDay(now, dayOffset + k)
                val dayEnd = startOfDay(now, dayOffset + k + 1)
                val items = extremes.filter { it.timeMillis >= dayStart && it.timeMillis < dayEnd }
                if (items.isEmpty()) continue
                val sun = if (days == 1) null else sunAndMoon(forecast, dayStart, dayEnd)
                val bite = if (days == 1) null else biteLine(windows, dayStart, dayEnd)
                dayRow(section, DisplayTime.format("EEEE d MMM", dayStart), items, offset, now, sun, bite)
            }
            if (windows.isNotEmpty()) section.addView(panels.caption(BiteTimes.CAPTION, topPaddingDp = 8))
        }
        render()
    }

    /** The 1, 3, 5 and 7 day buttons, [days] picked. */
    private fun spanRow(days: Int, onPick: (Int) -> Unit) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        TideChartSpan.DAYS.forEachIndexed { i, n ->
            val b = button(if (n == 1) "1 day" else "$n days", primary = n == days) { if (n != days) onPick(n) }.apply {
                textSize = 14f
                isSelected = n == days
                minWidth = 0
                minimumWidth = 0
                minHeight = context.dp(40)
                minimumHeight = context.dp(40)
                setPadding(context.dp(4), 0, context.dp(4), 0)
            }
            addView(b, LinearLayout.LayoutParams(0, context.dp(40), 1f).apply { if (i > 0) marginStart = context.dp(6) })
        }
    }

    /**
     * "Sunrise 05:41 · Sunset 18:22 · Full moon, spring tides" for the day [dayStart] to [dayEnd]:
     * the sunrise and sunset in that day, in time order (in a zone far from the place's the
     * sunset can come first).
     */
    private fun sunAndMoon(forecast: TideForecast, dayStart: Long, dayEnd: Long): String {
        val noon = (dayStart + dayEnd) / 2
        val sun = SunMoon.sunText(SunMoon.sunEvents(dayStart, dayEnd, forecast.requestLat, forecast.requestLng)) { DisplayTime.format("HH:mm", it) }
            .let { if (it.isEmpty()) "" else "$it · " }
        val moon = SunMoon.phaseName(noon)
        return sun + (SunMoon.springOrNeap(noon)?.let { "$moon, $it" } ?: moon)
    }

    /** "Bite times: ★ 05:10–07:10 major (sunrise) · …" and its words for a screen reader, for one local day; null if none. */
    private fun biteLine(windows: List<BiteTimes.Window>, dayStart: Long, dayEnd: Long): Pair<String, String>? {
        val day = BiteTimes.ofDay(windows, dayStart, dayEnd).takeIf { it.isNotEmpty() } ?: return null
        val clock = { t: Long -> DisplayTime.format("HH:mm", t) }
        return "Bite times: ${BiteTimes.text(day, clock)}" to "Bite times: ${BiteTimes.spoken(day, clock)}"
    }

    /** Sunset-to-sunrise spans between [from] and [to], for shading the chart. */
    private fun nights(forecast: TideForecast, from: Long, to: Long): List<Pair<Long, Long>> {
        val days = generateSequence(startOfDay(from, 0) + DAY_MS / 2) { it + DAY_MS }.takeWhile { it < to + DAY_MS }
        val suns = days.mapNotNull { SunMoon.sunTimes(it, forecast.requestLat, forecast.requestLng) }.toList()
        return suns.zipWithNext { today, tomorrow -> today.second to tomorrow.first }
    }

    private fun pickDate(now: Long, firstDay: Int, lastDay: Int, onDay: (Int) -> Unit) {
        // Dates in the zone times are shown in.
        val cal = Calendar.getInstance(DisplayTime.timeZone).apply { timeInMillis = startOfDay(now, dayOffset) }
        DatePickerDialog(
            context,
            android.R.style.Theme_DeviceDefault_Dialog_Alert,
            { _, y, m, d ->
                val chosen = Calendar.getInstance(DisplayTime.timeZone).apply { set(y, m, d, 12, 0, 0) }.timeInMillis
                // Rounded down: yesterday at noon is -12 h from today's midnight, day -1 (not 0).
                onDay(Math.floorDiv(chosen - startOfDay(now, 0), DAY_MS).toInt().coerceIn(firstDay, lastDay))
            },
            cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)
        ).apply {
            // The picker counts its dates on the phone's clock: the same dates, there.
            datePicker.minDate = pickerDay(now, firstDay)
            datePicker.maxDate = pickerDay(now, lastDay + 1) - 1
        }.show()
    }

    /** The phone-clock midnight of the date [offset] days from [now]'s in the zone shown. */
    private fun pickerDay(now: Long, offset: Int): Long =
        Instant.ofEpochMilli(now).atZone(DisplayTime.zoneId).toLocalDate().plusDays(offset.toLong())
            .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun dayLabel(offset: Int, now: Long): String = when (offset) {
        0 -> "Today"
        1 -> "Tomorrow"
        -1 -> "Yesterday"
        else -> DisplayTime.format("EEE d MMM yyyy", startOfDay(now, offset))
    }

    // Offline ---------------------------------------------------------------------

    private fun offlineSection(body: LinearLayout, view: TideView, actions: MainActions) {
        body.addView(panels.sectionHeader("OFFLINE"))
        val now = System.currentTimeMillis()
        val date = DateText("d MMM yyyy")
        val f = view.forecast
        if (f?.station != null) {
            // Official predictions come a year at a time and are all kept: nothing to choose.
            val end = f.curve.endMillis ?: now
            val nextYear = if (OfficialTides.yearAt(end) <= OfficialTides.yearAt(now)) " Next year's are added once they're out (around September)." else ""
            // Where the 10-minute predictions are used, say what they cost to download.
            val source = when {
                f.tenMinute -> " Drawn from MSQ's 10-minute predictions: about 1.9 MB a year to download, stored smaller."
                f.station.useInterval -> " The 10-minute predictions for here (about 1.9 MB a year) aren't downloaded yet, so the curve between highs and lows is estimated."
                else -> ""
            }
            body.addView(text("Official tides saved offline to ${date.format(end)} · ${size(f.storedBytes)}.$source$nextYear", 14f).apply {
                setPadding(context.dp(2), 0, 0, context.dp(6))
            })
            return
        }
        if (f?.gauge != null) {
            // Worked out from constants built into the app: nothing to save.
            body.addView(text("Worked out on this phone from the tide gauge's constants, a year ahead. Nothing to download: works offline.", 14f).apply {
                setPadding(context.dp(2), 0, 0, context.dp(6))
            })
            return
        }
        val until = view.savedUntilMillis
        val bytes = f?.storedBytes ?: 0L
        val forecastEnd = f?.curve?.endMillis?.takeIf { until == null || until < now }
        val line = when {
            view.saving -> "Saving tides… this takes a few seconds."
            view.placeName == null ->
                "Following you uses the live forecast${forecastEnd?.let { " (to ${dayMonth(it)})" }.orEmpty()}. " +
                    "Save offline to keep tides for this spot."
            until != null && until >= now -> "Saved offline until ${date.format(until)} · ${size(bytes)}"
            until != null -> "Saved tides ran out on ${date.format(until)}. Renew to keep them offline."
            forecastEnd != null -> "Live forecast to ${dayMonth(forecastEnd)} · ${size(bytes)}"
            else -> "Nothing saved yet."
        }
        body.addView(text(line, 14f).apply { setPadding(context.dp(2), 0, 0, context.dp(6)) })
        if (view.saving) return
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val label = when {
            until == null -> "Save offline"
            until < now -> "Renew"
            else -> "Save longer"
        }
        row.addView(button(label, primary = until == null || until < now) {
            // Each choice shows the day it runs to, and what's saved now, so a
            // shorter pick can't quietly cut saved tides back.
            val periods = SavePeriod.entries
            val today = java.time.ZonedDateTime.now()
            val ends = periods.map { it.endFrom(today).toInstant().toEpochMilli() }
            val current = until?.takeIf { it >= now }
            val title = if (current == null) "Keep tides offline for" else "Keep tides offline for (saved to ${date.format(current)} now)"
            panels.showChoicePanel(title, periods.mapIndexed { i, p -> "${p.label} · to ${date.format(ends[i])}" }, -1) { i ->
                if (current != null && ends[i] < current) {
                    panels.confirm(
                        "Keep fewer tides?",
                        "Tides here are saved to ${date.format(current)}. This keeps them only to ${date.format(ends[i])}.",
                        confirmLabel = "Keep fewer"
                    ) { actions.saveOffline(periods[i]) }
                } else {
                    actions.saveOffline(periods[i])
                }
            }
        }.also { icon(it, R.drawable.ic_save_offline) }, LinearLayout.LayoutParams(0, context.dp(46), 1f))
        if (bytes > 0 && view.placeName != null) {
            row.addView(button("Delete") {
                panels.confirm("Delete saved tides?", "They can be downloaded again any time.", confirmLabel = "Delete") {
                    actions.deleteSaved()
                }
            }.also { icon(it, R.drawable.ic_delete) }, LinearLayout.LayoutParams(0, context.dp(46), 1f).apply {
                marginStart = context.dp(8)
            })
        }
        body.addView(row)
    }

    private fun dayMonth(millis: Long) = DisplayTime.format("EEE d MMM", millis)

    /** [format] writes a time with [pattern] in the zone times are shown in. */
    private class DateText(private val pattern: String) {
        fun format(millis: Long): String = DisplayTime.format(pattern, millis)
    }

    // Where picker ------------------------------------------------------------------

    interface LocationActions {
        fun followMe()
        fun choose(place: TidePlace)
        fun pickOnMap()
        fun search()
        fun delete(place: TidePlace)
    }

    /**
     * Where tides come from: follow the boat, a saved place, or a new one. [gaugeName] is the
     * tide gauge whose tides a place uses, if it uses one.
     */
    fun showLocationPicker(
        places: List<TidePlace>,
        selectedId: String?,
        savedUntil: (TidePlace) -> Long?,
        gaugeName: (TidePlace) -> String?,
        actions: LocationActions
    ) {
        val body = panels.body()
        lateinit var dialog: Dialog
        body.addView(
            panels.caption(
                "Near a Queensland tide gauge, tides are its official prediction (Maritime Safety Queensland); " +
                    "near another tide gauge, they are worked out from its constants (TICON-4); " +
                    "elsewhere they come from the tide model's nearest ocean point.",
                topPaddingDp = 0
            )
        )

        panels.addRow(body, option(R.drawable.ic_follow_me, "Follow me", "Where the boat is, as you travel", selectedId == null) {
            dialog.dismiss(); actions.followMe()
        })
        panels.addRow(body, option(R.drawable.ic_map_pick, "Pick on the map", "A harbour, reef or ramp", false) {
            dialog.dismiss(); actions.pickOnMap()
        })
        panels.addRow(body, option(R.drawable.ic_search, "Search a place", "A town or harbour by name", false) {
            dialog.dismiss(); actions.search()
        })

        if (places.isNotEmpty()) {
            body.addView(panels.sectionHeader("SAVED PLACES"))
            val dateFormat = DateText("d MMM yyyy")
            places.forEach { place ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val now = System.currentTimeMillis()
                val gauge = gaugeName(place)
                val detail = if (gauge != null) "Tide gauge: $gauge, works offline" else when (val until = savedUntil(place)) {
                    null -> "Live forecast only"
                    in now..Long.MAX_VALUE -> "Offline until ${dateFormat.format(until)}"
                    else -> "Offline tides ran out ${dateFormat.format(until)}"
                }
                row.addView(option(R.drawable.ic_place_pin, place.name, detail, place.id == selectedId) {
                    dialog.dismiss(); actions.choose(place)
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(iconButton(R.drawable.ic_delete, "Remove ${place.name}") {
                    panels.confirm("Remove ${place.name}?", "Its saved tides are deleted too.", confirmLabel = "Remove") {
                        dialog.dismiss()
                        actions.delete(place)
                    }
                }, LinearLayout.LayoutParams(context.dp(48), context.dp(56)).apply { marginStart = context.dp(6) })
                panels.addRow(body, row)
            }
        }
        dialog = panels.showPanel("Tides for", body)
    }

    /** Place search: type a name, pick from the results. */
    fun showSearch(search: (String, (List<PlaceResult>?, String?) -> Unit) -> Unit, onChosen: (PlaceResult) -> Unit) {
        val body = panels.body()
        lateinit var dialog: Dialog
        val input = panels.input {
            hint = "Town, harbour or bay"
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }
        panels.addRow(body, input)
        val status = panels.caption("", topPaddingDp = 0)
        body.addView(status)
        val results = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        body.addView(results)

        fun run() {
            val query = input.text.toString().trim()
            if (query.length < 2) {
                status.text = "Type at least two letters."
                return
            }
            status.text = "Searching…"
            results.removeAllViews()
            search(query) { found, error ->
                results.removeAllViews()
                when {
                    error != null -> status.text = error
                    found.isNullOrEmpty() -> status.text = "Nothing found for \"$query\"."
                    else -> {
                        status.text = "Tap one to save it."
                        found.forEach { r ->
                            panels.addRow(results, option(R.drawable.ic_place_pin, r.name, r.detail.ifBlank { au.opendepth.app.util.CoordinateFormatter.format(r.lat, r.lng) }, false) {
                                dialog.dismiss(); onChosen(r)
                            })
                        }
                    }
                }
            }
        }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { run(); true } else false
        }
        panels.addRow(body, button("Search", primary = true) { run() })
        // Open-Meteo asks for a link next to its data.
        body.addView(panels.caption("Place search by Open-Meteo.com (location data: GeoNames, CC BY 4.0)", topPaddingDp = 2).apply {
            setOnClickListener { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://open-meteo.com/"))) } }
        })
        dialog = panels.showPanel("Search a place", body)
        input.requestFocus()
    }

    /** Asks for a name for a new place. */
    fun promptName(suggested: String, fromPlaceList: Boolean = false, onName: (String) -> Unit) {
        val body = panels.body()
        lateinit var dialog: Dialog
        val input = panels.input {
            setText(suggested)
            setSingleLine(true)
            selectAll()
        }
        panels.addRow(body, input)
        if (fromPlaceList) body.addView(panels.caption(PlaceNames.CREDIT, topPaddingDp = 2))
        dialog = panels.showPanel("Name this spot", body, actionLabel = "Save", onAction = {
            dialog.dismiss()
            onName(input.text.toString().trim().ifBlank { suggested })
        })
        input.requestFocus()
    }

    /**
     * Tide settings; [autoChartDatumM] is chart datum below mean sea level as worked out
     * here, if it is, [officialStation] the gauge whose official prediction is in use, and
     * [gauge] the tide gauge whose tides are, if one is.
     */
    fun showSettings(
        settings: TideSettings,
        autoChartDatumM: Double?,
        officialStation: String? = null,
        gauge: String? = null,
        onSave: (TideSettings) -> Unit
    ) {
        val body = panels.body()
        var mode = settings.mode
        var datum = settings.datum
        val modes = listOf(TideMode.MODEL, TideMode.MANUAL, TideMode.OFF)
        lateinit var modeRow: TextView
        modeRow = panels.row("Tides from", modeLabel(mode)) {
            panels.showChoicePanel("Tides from", modes.map(::modeLabel), modes.indexOf(mode)) { i ->
                mode = modes[i]
                modeRow.text = "Tides from\n${modeLabel(mode)}"
            }
        }
        panels.addRow(body, modeRow)
        lateinit var datumRow: TextView
        datumRow = panels.row("Survey depths are from", datumLabel(datum)) {
            panels.showChoicePanel(
                "Survey depths are from",
                listOf(datumLabel(TideDatum.MEAN_SEA_LEVEL), datumLabel(TideDatum.CHART_DATUM)),
                datum.ordinal
            ) { i ->
                datum = TideDatum.entries[i]
                datumRow.text = "Survey depths are from\n${datumLabel(datum)}"
            }
        }
        panels.addRow(body, datumRow)
        val height = units().tide
        body.addView(panels.caption("Lowest tide (chart datum) below mean sea level, ${height.label}", topPaddingDp = 2))
        val datumOffset = numberInput(height.of(settings.chartDatumBelowMslM)).apply {
            if (settings.chartDatumAuto) setText("")
            hint = autoChartDatumM?.let { String.format(Locale.US, "Auto: %.2f here", height.of(it)) } ?: "Auto"
        }
        val datumShown = datumOffset.text.toString()
        panels.addRow(body, datumOffset)
        body.addView(panels.caption("Leave empty to work it out from the tides here (a tide gauge's or the tide model's). Type your tide table's value (0–${if (height == HeightUnit.FEET) "32" else "10"} ${height.label}) to use that instead.", topPaddingDp = 0))
        officialStation?.let {
            body.addView(panels.caption("With Forecast, $it's official prediction is used here. It is already above chart datum (LAT), so a typed value counts only for modelled tides and for a manual height.", topPaddingDp = 0))
        }
        if (officialStation == null) gauge?.let {
            body.addView(panels.caption("With Forecast, the tide gauge at $it is used here. Its lowest tide, worked out from its constants, can differ from your tide table's chart datum by up to about 45 cm: type the table's value to use that instead.", topPaddingDp = 0))
        }
        body.addView(panels.caption("Manual tide height, from a tide table (${height.label})", topPaddingDp = 2))
        body.addView(panels.caption("With survey depths from mean sea level, a manual height is added to depths only once chart datum is typed above (or worked out near here).", topPaddingDp = 0))
        val manual = numberInput(height.of(settings.manualHeightM), signed = true)
        val manualShown = manual.text.toString()
        // Left as shown keeps the exact value: rounding through another unit would slowly change it.
        fun typedMetres(input: android.widget.EditText, shown: String, original: Double): Double? {
            val text = input.text.toString()
            return if (text == shown && text.isNotBlank()) original
            else text.replace(',', '.').toDoubleOrNull()?.let(height::toMetres)
        }
        panels.addRow(body, manual)
        val correct = check("Add the tide to depths and alarms", settings.correctDepths)
        panels.addRow(body, correct, bottomMarginDp = 2)
        val chip = check("Show the tide on the chart", settings.showChip)
        panels.addRow(body, chip, bottomMarginDp = 2)
        val bites = check("Bite times on the tide chart", settings.biteTimes)
        panels.addRow(body, bites, bottomMarginDp = 2)
        panels.showPanel("Tide settings", body, onDismiss = {
            // Anything empty or out of reason (a slip of the finger) means auto / unchanged.
            val typedDatum = typedMetres(datumOffset, datumShown, settings.chartDatumBelowMslM)?.takeIf(::validChartDatum)
            onSave(
                settings.copy(
                    mode = mode,
                    datum = datum,
                    chartDatumAuto = typedDatum == null,
                    chartDatumBelowMslM = typedDatum ?: settings.chartDatumBelowMslM,
                    manualHeightM = typedMetres(manual, manualShown, settings.manualHeightM)?.takeIf(::validTideHeight) ?: settings.manualHeightM,
                    showChip = chip.isChecked,
                    biteTimes = bites.isChecked,
                    correctDepths = correct.isChecked
                )
            )
        })
    }

    // Pieces --------------------------------------------------------------------------

    private fun nowCard(body: LinearLayout, big: String, line: String, next: String?) {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = context.roundedBackground(0xFF0F1A27.toInt(), palette.border, 14)
            setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(12))
        }
        card.addView(text("NOW", 11f, muted = true, bold = true))
        card.addView(text(big, 34f, bold = true).apply { setTextColor(0xFF38BDF8.toInt()) })
        card.addView(text(line, 14f, bold = true))
        next?.let { card.addView(text("Next: $it", 13f, muted = true).apply { setPadding(0, context.dp(4), 0, 0) }) }
        body.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(10)
        })
    }

    /**
     * A day's highs and lows under its name, and [sun] (that day's sun and moon) and [bite]
     * (its bite times, and their words for a screen reader) under the name if given.
     */
    private fun dayRow(
        body: LinearLayout,
        day: String,
        items: List<TideExtreme>,
        offset: Double,
        now: Long,
        sun: String? = null,
        bite: Pair<String, String>? = null
    ) {
        body.addView(text(day, 13f, bold = true).apply { setPadding(context.dp(2), context.dp(6), 0, context.dp(if (sun == null && bite == null) 4 else 0)) })
        sun?.let { body.addView(text(it, 12f, muted = true).apply { setPadding(context.dp(2), 0, 0, context.dp(if (bite == null) 4 else 0)) }) }
        bite?.let { (line, spoken) ->
            body.addView(text(line, 12f, muted = true).apply {
                setPadding(context.dp(2), 0, 0, context.dp(4))
                contentDescription = spoken
            })
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        items.take(4).forEachIndexed { i, e ->
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = context.roundedBackground(palette.raised, if (e.isHigh) 0xFF38BDF8.toInt() else palette.border, UiRadius.CONTROL)
                setPadding(context.dp(4), context.dp(6), context.dp(4), context.dp(6))
                alpha = if (e.timeMillis < now) 0.45f else 1f
            }
            cell.addView(text(if (e.isHigh) "▲ High" else "▼ Low", 11f, muted = true).apply { gravity = Gravity.CENTER })
            cell.addView(text(clock(e.timeMillis, null), 15f, bold = true).apply { gravity = Gravity.CENTER })
            cell.addView(text(NavFormat(units()).tideHeight(e.heightM + offset), 12f).apply { gravity = Gravity.CENTER })
            row.addView(cell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) marginStart = context.dp(6)
            })
        }
        // Same cell width on days with fewer than four tides.
        repeat(4 - items.size.coerceAtMost(4)) {
            row.addView(LinearLayout(context), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = context.dp(6) })
        }
        body.addView(row)
    }

    private fun option(iconRes: Int, title: String, detail: String, selected: Boolean, onClick: () -> Unit): TextView =
        panels.row(title, detail, onClick = onClick).apply {
            icon(this, iconRes)
            if (selected) background = context.roundedBackground(palette.raised, palette.accent, UiRadius.ROW, strokeWidthDp = 2)
        }

    /** A tinted icon at the start of [view]: accent on rows, the text's colour on buttons. */
    private fun icon(view: TextView, res: Int) {
        val drawable = ContextCompat.getDrawable(context, res)?.mutate() ?: return
        drawable.setTint(if (view is Button) view.currentTextColor else palette.accent)
        val size = context.dp(22)
        drawable.setBounds(0, 0, size, size)
        view.setCompoundDrawablesRelative(drawable, null, null, null)
        view.compoundDrawablePadding = context.dp(10)
    }

    private fun iconButton(res: Int, description: String, onClick: () -> Unit) = ImageButton(context).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(palette.primaryText)
        background = context.roundedBackground(palette.raised, palette.border, UiRadius.CONTROL)
        contentDescription = description
        setOnClickListener { onClick() }
    }

    private fun text(value: String, size: Float, bold: Boolean = false, muted: Boolean = false) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(if (muted) palette.secondaryText else palette.primaryText)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun button(label: String, primary: Boolean = false, onClick: () -> Unit) = Button(context).apply {
        text = label
        isAllCaps = false
        if (primary) applyPrimaryStyle(palette) else applySecondaryStyle(palette)
        setOnClickListener { onClick() }
    }

    private fun modeLabel(mode: TideMode) = when (mode) {
        TideMode.MODEL -> "Forecast (free, works offline once saved)"
        TideMode.MANUAL -> "Manual height"
        TideMode.OFF -> "Off"
    }

    private fun datumLabel(datum: TideDatum) = when (datum) {
        TideDatum.MEAN_SEA_LEVEL -> "Mean sea level"
        TideDatum.CHART_DATUM -> "Chart datum (lowest tide, LAT)"
    }

    private fun numberInput(value: Double, signed: Boolean = false) = panels.input {
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or
            (if (signed) InputType.TYPE_NUMBER_FLAG_SIGNED else 0)
        setSingleLine(true)
        setText(String.format(Locale.US, "%.2f", value))
    }

    private fun check(label: String, checked: Boolean) = CheckBox(context).apply {
        text = label
        isChecked = checked
        textSize = 14f
        setTextColor(palette.primaryText)
        buttonTintList = ColorStateList.valueOf(palette.accent)
    }

    private fun clock(millis: Long, now: Long?): String {
        val sameDay = now == null || DisplayTime.format("yyyyMMdd", millis) == DisplayTime.format("yyyyMMdd", now)
        return DisplayTime.format(if (sameDay) "HH:mm" else "EEE HH:mm", millis)
    }

    private fun inHours(ms: Long): String {
        val minutes = (abs(ms) / 60_000.0).roundToInt()
        return if (minutes >= 60) "${minutes / 60}h ${String.format(Locale.US, "%02d", minutes % 60)}m" else "${minutes}m"
    }

    private fun size(bytes: Long) = if (bytes < 1024 * 1024) "${(bytes + 1023) / 1024} KB" else String.format(Locale.US, "%.1f MB", bytes / 1048576.0)

    private fun compass(degrees: Double): String =
        listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[((degrees + 22.5) / 45).toInt() % 8]

    /** Midnight [offset] days from [now]'s day, in the zone times are shown in. */
    private fun startOfDay(now: Long, offset: Int): Long = TideChartSpan.startOfDay(now, offset, DisplayTime.zoneId)

    private companion object {
        const val DAY_MS = TideChartSpan.DAY_MS
        const val MANUAL_NEEDS_DATUM = "Not added to depths: survey depths are from mean sea level and chart datum isn't known here. " +
            "Type your tide table's chart datum (LAT below mean sea level) in Settings. Until then depths are not tide-corrected."
    }
}
