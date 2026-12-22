package au.opendepth.app.ui

import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * The guided tour's steps: a spotlight on each main control with a line on what it does. Shown
 * once, right after "I agree" on a fresh install; replayed from Settings > About > Guided tour.
 * A step whose control isn't on screen (hidden, or GONE in this layout) is left out. Pure: the
 * view is [TourOverlay].
 */
object GuidedTour {

    /** Raise to show a changed tour once more to everyone who saw the old one. */
    const val TOUR_VERSION = 1

    /** The version of the tour last seen (kept in the app's settings, so it is backed up with them). */
    const val KEY = "tour_seen"

    /** What a step points at. */
    enum class Target { MENU, CROSSHAIR, GPS, WAYPOINT, ROUTE, MEASURE, MOB, TIDE_CHIP, SEA_BOX, OFFLINE }

    data class Step(val target: Target, val title: String, val text: String)

    /** Every step, in order. */
    val STEPS = listOf(
        Step(Target.MENU, "Layers and Settings",
            "Get seabed depths is in here, with your depth layers, map packs, waypoints, Settings and the Map key. MORE on a layer has the rest of its settings."),
        Step(Target.CROSSHAIR, "The crosshair",
            "Move the chart under it: the depth there is read from your depth layers, and new marks go where it points."),
        Step(Target.GPS, "Where you are",
            "Tap to show the boat, again to follow it, and again to turn the GPS off."),
        Step(Target.WAYPOINT, "Waypoints",
            "Tap it, then tap the chart to drop a waypoint at the crosshair. Tap a waypoint later to edit it or go to it."),
        Step(Target.ROUTE, "Routes",
            "Put the crosshair on each point and tap to add it. Legs shows the least depth on each leg against your draft: a guide only."),
        Step(Target.MEASURE, "Measure",
            "Distance, bearing, time and fuel between points, and the seabed profile under the line."),
        Step(Target.MOB, "Man overboard",
            "Marks where the boat is now and guides you back to it. In an emergency, call for help first: VHF 16, 000 or your EPIRB."),
        Step(Target.TIDE_CHIP, "Tides",
            "The tide now for where you are. Tap for the tide chart, highs and lows."),
        Step(Target.SEA_BOX, "Sea conditions",
            "Wind, waves and current at your spot. The dot says how fresh the forecast is; tap the box for sea conditions."),
        Step(Target.OFFLINE, "Before you lose signal",
            "Settings > Online and offline maps: save maps for your area, then turn on Offline test to see what works without signal.")
    )

    /**
     * Whether to start the tour as the terms are agreed: only on a fresh install ([termsBefore],
     * the terms version agreed before, is 0) and only if this tour hasn't been seen.
     */
    fun shouldStart(termsBefore: Int, tourSeen: Int): Boolean = termsBefore == 0 && tourSeen < TOUR_VERSION

    /** The steps from [from] (a place in [STEPS]) whose control is on screen now, in order. */
    fun steps(from: Int = 0, onScreen: (Target) -> Boolean): List<Step> = STEPS.drop(from).filter { onScreen(it.target) }

    /**
     * The step's place and the count, for [nextLabel] and [progress]: [shownBefore] steps shown
     * before it, and [laterOnScreen] still to come whose control is on screen. A step whose
     * control has gone isn't counted, so the last one there is reads Done.
     */
    fun numbering(shownBefore: Int, laterOnScreen: Int): Pair<Int, Int> = shownBefore to shownBefore + 1 + laterOnScreen

    /** The forward button's label: "Next (3 of 9)", and "Done" on the last step. */
    fun nextLabel(index: Int, count: Int): String = if (index >= count - 1) "Done" else "Next (${index + 2} of $count)"

    /** "Step 3 of 9", read out with each step. */
    fun progress(index: Int, count: Int): String = "Step ${index + 1} of $count"

    fun seen(prefs: SharedPreferences): Int = prefs.getInt(KEY, 0)

    /** Skipped, finished or closed with Back: not shown again by itself (not when only interrupted). */
    fun markSeen(prefs: SharedPreferences) {
        prefs.edit { putInt(KEY, TOUR_VERSION) }
    }
}
