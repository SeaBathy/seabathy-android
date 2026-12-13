package au.opendepth.app.download

/** One fetch attempt: a permanent failure isn't retried; a passing one (network, 429, 5xx) is. */
sealed class FetchOutcome {
    class Success(val bytes: ByteArray) : FetchOutcome()
    /** Not fetched and not worth asking again straight away: refused, a bad link, a tile far too big. */
    object Permanent : FetchOutcome()
    /** The server says there is no tile here (404, 410, 204, an empty reply): blank, not a failure. */
    object NoTile : FetchOutcome()
    class Retryable(val error: Throwable? = null) : FetchOutcome()
}

/**
 * Retries [attempt] up to [maxAttempts] times while it reports
 * [FetchOutcome.Retryable], with a short backoff: big downloads hit passing
 * DNS errors, timeouts, 429s and 5xx. [shouldStop] is checked before each
 * try and wait, so a cancelled download stops at once. [attempt] and
 * [sleep] are passed in for tests.
 */
class RetryingFetcher(
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    private val backoffMillis: (attemptNumber: Int) -> Long = { attemptNumber -> DEFAULT_BACKOFF_MS * attemptNumber },
    private val sleep: (millis: Long) -> Unit = { millis -> Thread.sleep(millis) },
    private val shouldStop: () -> Boolean = { false },
    private val attempt: (url: String) -> FetchOutcome
) {
    fun fetch(url: String): ByteArray? = (fetchOutcome(url) as? FetchOutcome.Success)?.bytes

    /**
     * How the last try went: [FetchOutcome.Success], [FetchOutcome.NoTile], or a failure
     * ([FetchOutcome.Permanent], or [FetchOutcome.Retryable] once the tries ran out or it was told to stop).
     */
    fun fetchOutcome(url: String): FetchOutcome {
        var last: FetchOutcome = FetchOutcome.Retryable()
        for (attemptNumber in 1..maxAttempts) {
            if (shouldStop()) return last
            when (val outcome = attempt(url)) {
                is FetchOutcome.Success, is FetchOutcome.Permanent, is FetchOutcome.NoTile -> return outcome
                is FetchOutcome.Retryable -> {
                    last = outcome
                    if (attemptNumber < maxAttempts && !shouldStop()) sleep(backoffMillis(attemptNumber))
                }
            }
        }
        return last
    }

    companion object {
        const val DEFAULT_MAX_ATTEMPTS = 3
        const val DEFAULT_BACKOFF_MS = 300L
    }
}
