package au.opendepth.app

/**
 * Which GPS fixes a man overboard mark may use. Pure, unit-tested.
 *
 * The mark goes down only at a fix that is both recent and accurate. A recent but rough fix
 * (phone masts, Wi-Fi) only gives an approximate mark, moved to the first good fix. A
 * remembered position from minutes ago, or one that doesn't say how accurate it is, is never
 * used: steering back to it would go to the wrong place.
 */
object MobFix {
    /** A fix older than this (ms) is too stale to mark a man overboard at. */
    const val MAX_AGE_MS = 30_000L
    /** A fix this accurate (metres) is good enough for the mark itself (as LocationController.GOOD_M). */
    const val GOOD_M = 50f
    /** A fix up to this rough (metres) still gives an approximate mark, corrected later. */
    const val ROUGH_M = 500f
    /**
     * How long after MOB is pressed (ms) a good fix may still settle or correct the mark
     * without asking: after that the boat has likely moved on from where the person went in.
     */
    const val WAIT_MS = 120_000L

    enum class Quality { GOOD, ROUGH, UNUSABLE }

    /** What a fix of [ageMs] (negative: dated ahead of the phone's clock) and accuracy is good for. */
    fun quality(ageMs: Long, hasAccuracy: Boolean, accuracyM: Float): Quality = when {
        ageMs > MAX_AGE_MS || ageMs < -MAX_AGE_MS -> Quality.UNUSABLE
        !hasAccuracy || accuracyM.isNaN() || accuracyM < 0f -> Quality.UNUSABLE
        accuracyM <= GOOD_M -> Quality.GOOD
        accuracyM <= ROUGH_M -> Quality.ROUGH
        else -> Quality.UNUSABLE
    }

    /** True when a fix can be the man overboard mark itself. */
    fun usable(ageMs: Long, hasAccuracy: Boolean, accuracyM: Float): Boolean =
        quality(ageMs, hasAccuracy, accuracyM) == Quality.GOOD

    enum class Action {
        /** Nothing yet: keep waiting for a better fix. */
        WAIT,
        /** Put the mark down here. */
        MARK,
        /** Put down an approximate mark here, and keep waiting for a good fix to correct it. */
        PROVISIONAL,
        /** Move the approximate mark here. */
        CORRECT,
        /** Too long since MOB was pressed: ask before marking here. */
        ASK,
        /** Too long since MOB was pressed: stop correcting, the approximate mark stays. */
        GIVE_UP
    }

    /**
     * What to do with a fix of [quality] while a man overboard is waiting, [waitedMs] after it
     * was pressed, with or without an approximate mark already down.
     */
    fun onFix(waitedMs: Long, hasProvisional: Boolean, quality: Quality): Action = when {
        waitedMs > WAIT_MS -> when {
            hasProvisional -> Action.GIVE_UP
            quality != Quality.UNUSABLE -> Action.ASK
            else -> Action.WAIT
        }
        quality == Quality.GOOD -> if (hasProvisional) Action.CORRECT else Action.MARK
        quality == Quality.ROUGH -> if (hasProvisional) Action.WAIT else Action.PROVISIONAL
        else -> Action.WAIT
    }
}
