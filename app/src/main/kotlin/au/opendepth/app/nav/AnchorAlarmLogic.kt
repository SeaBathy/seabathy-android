package au.opendepth.app.nav

/** Why the anchor alarm is sounding. */
enum class AnchorAlarm {
    DRAGGING,
    /** No fix at all for [AnchorAlarmLogic.GPS_QUIET_MS]. */
    NO_GPS,
    /** Fixes keep coming but none good enough to judge by for [AnchorAlarmLogic.GPS_QUIET_MS]. */
    GPS_ROUGH
}

/**
 * When the anchor alarm sounds, apart from the phone: [AnchorMonitor] feeds it the fixes,
 * the few-second tick and the time, and rings or stops the siren from [ringing].
 * Pure Kotlin, unit-tested.
 */
class AnchorAlarmLogic(nowMs: Long) {

    var watch: AnchorWatch? = null
        private set
    var status: AnchorStatus? = null
        private set
    var alarm: AnchorAlarm? = null
        private set
    /**
     * Silenced for this alarm; it can sound again once the boat is back
     * inside (or GPS is back). Until then the alarm keeps sounding, even if
     * the boat swings back inside: dragging once is worth waking up for.
     */
    var silenced = false
        private set

    /** Any fix at all, rough or not. */
    private var lastFixAt = nowMs
    /** A fix good enough to judge the anchor by. */
    private var lastUsableAt = nowMs
    /** The fix last checked (its timestamp), so the same fix is never counted twice. */
    private var lastFixKey: Long? = null

    val ringing: Boolean get() = alarm != null && !silenced

    /** A new anchor, a new circle size or (null) none. With [keepStats] the furthest swing so far carries over. */
    fun setWatch(next: AnchorWatch?, keepStats: Boolean, nowMs: Long) {
        val previous = watch
        if (next != null && keepStats && previous != null) next.carryOver(previous)
        watch = next
        if (next == null || !keepStats || previous == null) status = null
        calm()
        lastFixAt = nowMs
        lastUsableAt = nowMs
        lastFixKey = null
    }

    /** A fix; [key] identifies it (its timestamp, 0 if unknown) so the same fix twice is ignored. */
    fun onFix(lat: Double, lng: Double, accuracyM: Double?, key: Long, nowMs: Long) {
        val w = watch ?: return
        if (key != 0L && key == lastFixKey) return
        lastFixKey = key
        lastFixAt = nowMs
        val s = w.update(lat, lng, accuracyM)
        status = s
        if (s.usable) lastUsableAt = nowMs
        when {
            s.dragging -> raise(AnchorAlarm.DRAGGING)
            // Not acknowledged yet: keeps ringing although the boat is back inside (or GPS is back).
            ringing -> Unit
            s.usable -> calm()
            // Too rough to tell: nothing changes; tick() sounds GPS_ROUGH if this goes on.
        }
    }

    /**
     * Run every few seconds. It never re-counts the last fix (that would let one stray fix
     * count twice): it only checks GPS hasn't gone quiet, or too rough to judge, for a minute.
     */
    fun tick(nowMs: Long) {
        if (watch == null) return
        when {
            nowMs - lastFixAt > GPS_QUIET_MS -> raise(AnchorAlarm.NO_GPS)
            nowMs - lastUsableAt > GPS_QUIET_MS -> raise(AnchorAlarm.GPS_ROUGH)
        }
    }

    /**
     * Stops the sound until the alarm clears and comes back. False when nothing was sounding, or
     * when [shown] (the alarm the person was told about) has since given way to a different one:
     * Silence on an old "No GPS" must not silence the anchor dragging. Lost and rough GPS count
     * as the same alarm here, as they do in [raise].
     */
    fun silence(shown: AnchorAlarm? = null): Boolean {
        val current = alarm ?: return false
        if (shown != null && shown != current && !(shown in GPS_TROUBLE && current in GPS_TROUBLE)) return false
        silenced = true
        return true
    }

    private fun raise(why: AnchorAlarm) {
        val current = alarm
        if (current == why) return
        // Lost GPS and rough GPS are the same trouble: silenced once, it stays silenced between them.
        val sameTrouble = current != null && current in GPS_TROUBLE && why in GPS_TROUBLE
        alarm = why
        if (!sameTrouble) silenced = false
    }

    private fun calm() {
        alarm = null
        silenced = false
    }

    companion object {
        /** GPS silent, or too rough to judge by, this long is an alarm. */
        const val GPS_QUIET_MS = 60_000L
        private val GPS_TROUBLE = setOf(AnchorAlarm.NO_GPS, AnchorAlarm.GPS_ROUGH)
    }
}
