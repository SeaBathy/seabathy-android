package au.opendepth.app.nav

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.location.Location
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import au.opendepth.app.R
import au.opendepth.app.map.GeoJson
import au.opendepth.app.map.MapHolder
import au.opendepth.app.map.MapLayerIds
import au.opendepth.app.ui.AppTheme
import au.opendepth.app.ui.PanelDialogs
import au.opendepth.app.ui.applyPrimaryStyle
import au.opendepth.app.ui.applySecondaryStyle
import au.opendepth.app.ui.dp
import au.opendepth.app.ui.roundedBackground
import org.maplibre.android.style.sources.GeoJsonSource
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/**
 * The anchor alarm on screen: drop the anchor at the boat (or the centre
 * dot), pick a swing circle, see it on the chart with a chip showing how far
 * the boat is from the anchor. The watching itself is [AnchorMonitor], run by
 * [AnchorWatchService], so it carries on with the screen off.
 */
class AnchorFeature(
    private val activity: AppCompatActivity,
    private val panels: PanelDialogs,
    private val mapHolder: MapHolder,
    private val settings: () -> NavSettings,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun mapCentre(): Pair<Double, Double>?
        fun startGps()
        fun requestNotifications()
        fun isNavigating(): Boolean
        fun toast(message: String)
    }

    private val palette = AppTheme.palette
    private val monitor = AnchorMonitor

    /** The app's own latest fix, for dropping the anchor at the boat. */
    private var lastFix: Location? = null
    /** "Drop anchor at the boat" waiting for a good enough fix: the circle size, and the waiting dialog. */
    private var pendingDropRadiusM: Double? = null
    private var waiting: android.app.Dialog? = null
    /** Notifications are asked for once location is allowed (Android drops a second request while the first shows). */
    private var askNotificationsOnFix = false
    /**
     * Set before precise location was allowed. The watch can't run without it, so the alarm
     * couldn't sound: it is turned on only once location is allowed (see [armPendingAnchor]).
     */
    private var pendingAnchor: Anchor? = null
    private var alert: android.app.Dialog? = null
    /** The alarm [alert] was built for: its title, message and Silence are about that one. */
    private var alertFor: AnchorAlarm? = null
    private var panel: android.app.Dialog? = null
    private val listener = AnchorMonitor.Listener { refresh() }
    /**
     * Registered from [bind] to [release], not just while resumed: an alarm that starts with the
     * screen off must still let the chart open over the lock screen.
     */
    private val lockScreenListener = AnchorMonitor.Listener { showOverLockScreen(monitor.alarm != null && !monitor.silenced) }
    /** What the window was last set to (null: not yet), so it isn't set again on every tick. */
    private var overLockScreen: Boolean? = null

    val isWatching: Boolean get() = monitor.isWatching(activity)

    private val chipText = TextView(activity).apply {
        textSize = 13f
        setTextColor(palette.primaryText)
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
    }
    private val chip = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(activity.dp(10), activity.dp(6), activity.dp(12), activity.dp(6))
        elevation = activity.dp(4).toFloat()
        visibility = View.GONE
        contentDescription = "Anchor alarm — open"
        addView(ImageView(activity).apply {
            setImageResource(R.drawable.ic_anchor_line)
            imageTintList = ColorStateList.valueOf(palette.primaryText)
        }, LinearLayout.LayoutParams(activity.dp(18), activity.dp(18)).apply { marginEnd = activity.dp(6) })
        addView(chipText)
        setOnClickListener { show() }
    }

    /** Adds the chip to the column of status chips under the top bar. */
    fun bind(chips: LinearLayout) {
        chips.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(6)
        })
        // Still anchored from last time: GPS on for the chart (the watch has its own).
        if (isWatching) callbacks.startGps()
        monitor.addListener(lockScreenListener)
        refresh()
    }

    fun onResume() {
        monitor.addListener(listener)
        monitor.ensureService(activity)
        armPendingAnchor()
        refresh()
    }

    fun onPause() = monitor.removeListener(listener)

    fun release() {
        onPause()
        monitor.removeListener(lockScreenListener)
        dismissAlert()
        pendingAnchor = null
        pendingDropRadiusM = null
        val dialog = waiting
        waiting = null
        dialog?.takeIf { it.isShowing }?.dismiss()
    }

    fun onLocation(location: Location) {
        lastFix = location
        pendingDropRadiusM?.let { radius ->
            if (goodForAnchor(location, radius)) {
                pendingDropRadiusM = null
                val dialog = waiting
                waiting = null
                dialog?.takeIf { it.isShowing }?.dismiss()
                setAnchor(Anchor(location.latitude, location.longitude, radius, System.currentTimeMillis()))
            }
        }
        // Normally done in onResume once the location request is answered; this catches it otherwise.
        if (pendingAnchor != null && hasLocationPermission()) armPendingAnchor()
        // Location may only now be allowed (anchored at the centre dot before GPS was on).
        if (askNotificationsOnFix && isWatching) {
            askNotificationsOnFix = false
            callbacks.requestNotifications()
        }
        monitor.ensureService(activity)
    }

    /** Recent and accurate enough to put the anchor at. */
    private fun goodForAnchor(fix: Location, radiusM: Double): Boolean =
        AnchorWatch.usableForAnchor(monitor.fixAgeMs(fix), if (fix.hasAccuracy()) fix.accuracy else null, radiusM)

    /** No good fix yet: GPS on, and the anchor goes in at the first fix good enough. */
    private fun waitForFix(radiusM: Double) {
        callbacks.startGps()
        val f = format()
        val previous = waiting
        // The boat, not an earlier centre dot still waiting for location.
        pendingAnchor = null
        pendingDropRadiusM = radiusM
        val dialog = panels.confirm(
            "Waiting for GPS",
            "The anchor goes in at the boat once GPS is within ${f.offset(AnchorWatch.dropAccuracyM(radiusM))}.",
            confirmLabel = "Use it anyway",
            destructive = false
        ) {
            val fix = lastFix?.takeIf { monitor.fixAgeMs(it) in 0..AnchorWatch.DROP_MAX_AGE_MS }
            if (fix == null) callbacks.toast("No GPS fix yet — try again in a moment")
            else setAnchor(Anchor(fix.latitude, fix.longitude, radiusM, System.currentTimeMillis()))
        }
        dialog.setOnDismissListener {
            if (waiting === dialog) {
                waiting = null
                pendingDropRadiusM = null
            }
        }
        waiting = dialog
        previous?.takeIf { it.isShowing }?.dismiss()
    }

    fun refreshMap() {
        val source = mapHolder.style?.getSourceAs<GeoJsonSource>(MapLayerIds.ANCHOR_SOURCE) ?: return
        val a = monitor.anchor(activity)
        source.setGeoJson(if (a == null) MapLayerIds.EMPTY_GEOJSON else GeoJson.featureCollection(listOf(circle(a), GeoJson.point(a.lat, a.lng))))
    }

    // Panel -------------------------------------------------------------------

    fun show() {
        panel?.dismiss()
        val body = panels.body()
        val w = monitor.watch.takeIf { isWatching }
        var radius = w?.anchor?.radiusM ?: monitor.lastRadiusM(activity)
        val f = format()
        if (w == null) {
            body.addView(panels.caption(
                "Sounds an alarm if the boat swings outside the circle, or GPS stops or stays too rough. Keeps watching with the screen off or another app open. " +
                    "An aid only: it can't sound if the phone is off or flat, or if a battery saver stops SeaBathy. Keep an anchor watch.",
                topPaddingDp = 0
            ))
        } else {
            val s = monitor.status
            val located = hasLocationPermission()
            val line = when {
                // Set, but nothing can watch it (precise location taken away since, say).
                !located -> "NOT running: SeaBathy needs precise location to watch the anchor"
                monitor.alarm == AnchorAlarm.NO_GPS -> "No GPS for over a minute"
                monitor.alarm == AnchorAlarm.GPS_ROUGH -> "GPS too rough for over a minute"
                s == null -> "Waiting for GPS…"
                s.gpsPoor -> "GPS is rough right now (${f.offset(s.distanceM)} from anchor)"
                else -> "Boat ${f.offset(s.distanceM)} from anchor · furthest ${f.offset(w.maxDistanceM)}"
            }
            body.addView(TextView(activity).apply {
                text = line
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (monitor.alarm != null || !located) DRAG_RED else palette.primaryText)
                setPadding(activity.dp(2), 0, 0, activity.dp(2))
            })
            body.addView(panels.caption("Anchored at ${SimpleDateFormat("HH:mm", Locale.US).format(Date(w.anchor.setMillis))}", topPaddingDp = 0))
        }

        lateinit var radiusRow: TextView
        radiusRow = panels.row("Alarm circle", f.offset(radius)) {
            val choices = AnchorWatch.RADII_M
            panels.showChoicePanel("Alarm circle", choices.map { f.offset(it) }, choices.indexOf(radius)) { i ->
                radius = choices[i]
                monitor.setLastRadiusM(activity, radius)
                radiusRow.text = "Alarm circle\n${f.offset(radius)}"
                monitor.anchor(activity)?.let { setAnchor(it.copy(radiusM = radius), keepStats = true) }
            }
        }
        panels.addRow(body, radiusRow)
        body.addView(panels.caption("Allow for your anchor line plus a boat length.", topPaddingDp = 0))

        val buttons = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        buttons.addView(button(if (w == null) "Drop anchor at the boat" else "Move anchor to the boat", primary = w == null) {
            // Only a fresh, accurate fix: a cached or phone-mast position can be far from the boat.
            val fix = lastFix?.takeIf { goodForAnchor(it, radius) }
            panel?.dismiss()
            if (fix == null) waitForFix(radius)
            else setAnchor(Anchor(fix.latitude, fix.longitude, radius, System.currentTimeMillis()))
        })
        buttons.addView(button("Use the centre dot") {
            val (lat, lng) = callbacks.mapCentre() ?: return@button
            callbacks.startGps()
            setAnchor(Anchor(lat, lng, radius, System.currentTimeMillis()))
            panel?.dismiss()
        }, buttonParams())
        if (w != null) {
            buttons.addView(button("Stop anchor alarm") {
                panels.confirm("Stop the anchor alarm?", null, confirmLabel = "Stop") {
                    setAnchor(null)
                    panel?.dismiss()
                }
            }, buttonParams())
        }
        body.addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(10)
        })
        val shown = panels.showPanel("Anchor alarm", body, onDismiss = { if (panel?.isShowing != true) panel = null })
        panel = shown
    }

    // Watching ------------------------------------------------------------------

    private fun setAnchor(anchor: Anchor?, keepStats: Boolean = false) {
        val wasWatching = isWatching
        pendingAnchor = null
        if (anchor != null) {
            callbacks.startGps()
            // Without location allowed, startGps() has just asked for it, and Android cancels a
            // second permission request while that one shows: ask for notifications at the first fix.
            val located = hasLocationPermission()
            if (!located && !wasWatching) {
                // The watch needs precise location, so without it the alarm couldn't sound: it
                // isn't turned on (or said to be) until the request is answered (onResume).
                pendingAnchor = anchor
                callbacks.toast("Allow precise location to turn the anchor alarm on")
                return
            }
            askNotificationsOnFix = !located
            if (located) callbacks.requestNotifications()
        }
        monitor.set(activity, anchor, keepStats)
        if (anchor != null && !wasWatching) {
            callbacks.toast("Anchor alarm on — ${format().offset(anchor.radiusM)} circle")
            offerFullScreenSetting { offerBatterySetting() }
        }
        if (anchor == null) callbacks.toast("Anchor alarm off")
        refreshMap()
        refresh()
    }

    /**
     * An anchor set before precise location was allowed. By onResume the location request has
     * been answered: allowed, the alarm goes on now; refused (or only approximate), it is
     * dropped and that is said plainly, so it never looks on when it can't sound.
     */
    private fun armPendingAnchor() {
        val anchor = pendingAnchor ?: return
        pendingAnchor = null
        if (hasLocationPermission()) setAnchor(anchor.copy(setMillis = System.currentTimeMillis()))
        else callbacks.toast("Anchor alarm NOT on: it needs precise location. Allow it, then set the anchor again.")
    }

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(activity, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /**
     * Android 14 and later let an app open over the lock screen only when the person allows
     * "full-screen notifications" for it. Without that the alarm still sounds and shows as a
     * notification; this offers the setting so it can also wake the screen. [then] runs once
     * this is done with (straight away when there is nothing to offer), so the next offer
     * doesn't open on top of this one.
     */
    private fun offerFullScreenSetting(then: () -> Unit) {
        val manager = activity.getSystemService(android.app.NotificationManager::class.java)
        val blocked = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            manager != null && !manager.canUseFullScreenIntent()
        if (!blocked) {
            then()
            return
        }
        val dialog = panels.confirm(
            "Let the alarm wake the screen?",
            "To show the anchor alarm over the lock screen, allow SeaBathy to use full-screen notifications. " +
                "Without it the alarm still sounds and shows as a notification.",
            confirmLabel = "Open setting",
            destructive = false
        ) {
            val intent = Intent(
                android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                android.net.Uri.parse("package:${activity.packageName}")
            )
            runCatching { activity.startActivity(intent) }
                .onFailure { callbacks.toast("Open Android Settings → Apps → SeaBathy → Full-screen notifications") }
        }
        dialog.setOnDismissListener { then() }
    }

    /**
     * Some phones' battery savers stop apps overnight, and then the alarm can't sound. When
     * SeaBathy isn't exempt, this opens SeaBathy's own App info page, where the battery setting
     * is (not Android's optimisation list, which opens filtered so SeaBathy isn't in it; asking
     * for the exemption directly needs a permission Google Play restricts).
     */
    private fun offerBatterySetting() {
        if (activity.isFinishing || activity.isDestroyed) return
        val power = activity.getSystemService(android.os.PowerManager::class.java) ?: return
        if (power.isIgnoringBatteryOptimizations(activity.packageName)) return
        panels.confirm(
            "Keep the alarm running overnight?",
            "Some phones' battery savers stop apps overnight, and then the anchor alarm can't sound. " +
                "In SeaBathy's app settings, tap Battery (or App battery usage) and choose Unrestricted. " +
                "On older phones: Battery optimisation → All apps → SeaBathy → Don't optimise.",
            confirmLabel = "Open app settings",
            destructive = false
        ) {
            val intent = Intent(
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.fromParts("package", activity.packageName, null)
            )
            runCatching { activity.startActivity(intent) }
                .onFailure { callbacks.toast("Open Android Settings → Apps → SeaBathy → Battery → Unrestricted") }
        }
    }

    /** The chip, and the in-app alert while the alarm sounds. */
    private fun refresh() {
        val w = monitor.watch.takeIf { isWatching }
        val alarm = monitor.alarm
        val ringing = alarm != null && !monitor.silenced
        if (ringing) showAlert(alarm!!) else dismissAlert()
        showOverLockScreen(ringing)
        if (w == null || callbacks.isNavigating()) {
            chip.visibility = View.GONE
            return
        }
        val s = monitor.status
        val f = format()
        // Set, but nothing can watch it: the watch needs precise location (taken away since, say).
        val notRunning = !hasLocationPermission()
        chipText.text = when {
            notRunning -> "Anchor alarm NOT running: allow location"
            alarm == AnchorAlarm.NO_GPS -> "Anchor · no GPS"
            alarm == AnchorAlarm.GPS_ROUGH -> "Anchor · GPS too rough"
            s == null -> "Anchor · waiting for GPS"
            s.gpsPoor -> "Anchor · GPS rough"
            else -> "Anchor ${f.offset(s.distanceM)} / ${f.offset(w.anchor.radiusM)}"
        }
        val red = alarm != null || notRunning
        chip.background = activity.roundedBackground(if (red) DRAG_RED else 0xE6111827.toInt(), if (red) DRAG_RED else palette.border, 16)
        chip.visibility = View.VISIBLE
    }

    /**
     * While it rings, the chart shows over the lock screen so Silence is one tap away. Also run
     * with the activity stopped ([lockScreenListener]), so the alarm's full-screen notification
     * can bring the chart up over the lock screen.
     */
    private fun showOverLockScreen(ringing: Boolean) {
        if (overLockScreen == ringing || activity.isDestroyed) return
        overLockScreen = ringing
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
            activity.setShowWhenLocked(ringing)
            activity.setTurnScreenOn(ringing)
        }
    }

    private fun showAlert(alarm: AnchorAlarm) {
        if (alert?.isShowing == true) {
            if (alertFor == alarm) return
            // The reason changed (GPS lost, then the boat dragging, say): the alert on screen
            // would say the old one, and its Silence would hush the new one.
            dismissAlert()
        }
        val f = format()
        val (title, message) = when (alarm) {
            AnchorAlarm.DRAGGING -> "Anchor dragging" to monitor.draggingText(activity, f)
            AnchorAlarm.NO_GPS -> "No GPS" to
                "SeaBathy lost GPS for over a minute, so it couldn't watch the anchor. Check GPS is on."
            AnchorAlarm.GPS_ROUGH -> "GPS too rough" to
                "GPS has been too rough for over a minute for SeaBathy to watch the anchor. Move the phone where it can see more sky."
        }
        alertFor = alarm
        // Only this alarm: if another took its place before the alert was redrawn, it keeps
        // ringing, and refresh() puts up the alert for it straight away.
        alert = panels.confirm(title, message, confirmLabel = "Silence") {
            monitor.silence(alarm)
            refresh()
        }
    }

    private fun dismissAlert() {
        alert?.takeIf { it.isShowing }?.dismiss()
        alert = null
        alertFor = null
    }

    /** Navigation started or stopped: the chip gives way to the navigation display. */
    fun navigationChanged() = refresh()

    // Pieces --------------------------------------------------------------------

    private fun format() = NavFormat(settings().units)

    /** The swing circle as a GeoJSON polygon. */
    private fun circle(a: Anchor): String {
        val metresPerDegLat = 111_320.0
        val metresPerDegLng = metresPerDegLat * cos(Math.toRadians(a.lat))
        val ring = (0..CIRCLE_POINTS).joinToString(",") { i ->
            val angle = 2 * Math.PI * i / CIRCLE_POINTS
            val lat = a.lat + a.radiusM * cos(angle) / metresPerDegLat
            val lng = a.lng + a.radiusM * sin(angle) / metresPerDegLng
            "[$lng,$lat]"
        }
        return """{"type":"Feature","geometry":{"type":"Polygon","coordinates":[[$ring]]},"properties":{}}"""
    }

    private fun button(label: String, primary: Boolean = false, onClick: () -> Unit) = Button(activity).apply {
        text = label
        isAllCaps = false
        if (primary) applyPrimaryStyle(palette) else applySecondaryStyle(palette)
        setOnClickListener { onClick() }
    }

    private fun buttonParams() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = activity.dp(8)
    }

    private companion object {
        const val CIRCLE_POINTS = 72
        const val DRAG_RED = 0xFFDC2626.toInt()
    }
}
