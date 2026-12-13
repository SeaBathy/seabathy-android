package au.opendepth.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** "No tile here" is passed on as such, not retried and not mixed up with a failure. */
class RetryingFetcherFix162Test {

    @Test
    fun `no tile is not retried`() {
        var attempts = 0
        val fetcher = RetryingFetcher(sleep = {}) {
            attempts++
            FetchOutcome.NoTile
        }

        assertSame(FetchOutcome.NoTile, fetcher.fetchOutcome("https://example.com/tile"))
        assertEquals(1, attempts)
    }

    @Test
    fun `plain fetch still gives null for no tile`() {
        val fetcher = RetryingFetcher(sleep = {}) { FetchOutcome.NoTile }

        assertNull(fetcher.fetch("https://example.com/tile"))
    }

    @Test
    fun `a failure after every try is told apart from no tile`() {
        var attempts = 0
        val fetcher = RetryingFetcher(maxAttempts = 3, sleep = {}) {
            attempts++
            FetchOutcome.Retryable()
        }

        assertTrue(fetcher.fetchOutcome("https://example.com/tile") is FetchOutcome.Retryable)
        assertEquals(3, attempts)
    }

    @Test
    fun `a permanent failure is passed on as one`() {
        val fetcher = RetryingFetcher(sleep = {}) { FetchOutcome.Permanent }

        assertSame(FetchOutcome.Permanent, fetcher.fetchOutcome("https://example.com/tile"))
    }

    @Test
    fun `a stopped fetch is a failure, not no tile`() {
        val fetcher = RetryingFetcher(sleep = {}, shouldStop = { true }) { FetchOutcome.NoTile }

        assertTrue(fetcher.fetchOutcome("https://example.com/tile") is FetchOutcome.Retryable)
    }

    @Test
    fun `a tile that comes after a passing failure is returned`() {
        var attempts = 0
        val fetcher = RetryingFetcher(sleep = {}) {
            attempts++
            if (attempts < 2) FetchOutcome.Retryable() else FetchOutcome.Success(ByteArray(3))
        }

        val outcome = fetcher.fetchOutcome("https://example.com/tile")
        assertTrue(outcome is FetchOutcome.Success)
        assertEquals(3, (outcome as FetchOutcome.Success).bytes.size)
    }
}
