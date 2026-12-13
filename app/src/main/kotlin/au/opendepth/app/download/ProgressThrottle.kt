package au.opendepth.app.download

/**
 * Lets a progress update through at most once per [intervalMs]. Android quietly drops updates to
 * a notification posted faster than about 5 a second, and once that starts the download's final
 * "complete" or "failed" notice can be dropped too. [clock] is passed in for tests.
 */
internal class ProgressThrottle(
    private val intervalMs: Long,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private var lastPassedAt: Long? = null

    /** True (and the interval starts again) when an update may go out now; the first always may. */
    @Synchronized
    fun tryPass(): Boolean {
        val now = clock()
        val last = lastPassedAt
        if (last != null && now - last in 0 until intervalMs) return false
        lastPassedAt = now
        return true
    }
}
