package au.opendepth.app.conditions

/**
 * The last answer to a question asked of the map, kept so that steps which don't change it (the
 * time bar dragged, the forecast played) don't ask again. [forget] when the answer may have
 * changed (the camera moved, the marks or their layers changed, a new style); kept no longer
 * than [maxAgeMs] in any case, for a layer the map draws a moment after it was asked.
 */
internal class ReusedQuery<T>(private val maxAgeMs: Long, private val clock: () -> Long) {
    private var value: T? = null
    private var askedAt = 0L
    private var known = false

    /** The kept answer while it's still good, or a new one from [ask]. */
    fun get(ask: () -> T): T {
        val v = value
        @Suppress("UNCHECKED_CAST")
        if (known && clock() - askedAt in 0..maxAgeMs) return v as T
        return fresh(ask)
    }

    /** A new answer from [ask], kept for the next [get]. */
    fun fresh(ask: () -> T): T = ask().also {
        value = it
        askedAt = clock()
        known = true
    }

    fun forget() {
        known = false
        value = null
    }
}
