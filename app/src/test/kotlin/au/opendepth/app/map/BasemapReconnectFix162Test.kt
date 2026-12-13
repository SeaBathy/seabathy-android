package au.opendepth.app.map

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BasemapReconnectFix162Test {
    private val wait = BasemapReconnect.WAIT_AFTER_GIVING_UP_MS

    @Test
    fun internetComingBackReloads() {
        assertTrue(BasemapReconnect.shouldReload(cameBack = true, retryQueued = false, gaveUpAtMs = null, nowMs = 0L))
        // Even straight after giving up: the phone has just got its internet back, or a new network.
        assertTrue(BasemapReconnect.shouldReload(cameBack = true, retryQueued = false, gaveUpAtMs = 1_000L, nowMs = 1_001L))
        assertTrue(BasemapReconnect.shouldReload(cameBack = true, retryQueued = true, gaveUpAtMs = null, nowMs = 0L))
    }

    @Test
    fun aQueuedRetryKeepsItsWait() {
        assertFalse(BasemapReconnect.shouldReload(cameBack = false, retryQueued = true, gaveUpAtMs = null, nowMs = 0L))
    }

    @Test
    fun afterGivingUpConnectionReportsWait() {
        val gaveUp = 50_000L
        // Bandwidth and signal updates on a working connection come every few seconds at sea.
        assertFalse(BasemapReconnect.shouldReload(cameBack = false, retryQueued = false, gaveUpAtMs = gaveUp, nowMs = gaveUp))
        assertFalse(BasemapReconnect.shouldReload(cameBack = false, retryQueued = false, gaveUpAtMs = gaveUp, nowMs = gaveUp + 5_000L))
        assertFalse(BasemapReconnect.shouldReload(cameBack = false, retryQueued = false, gaveUpAtMs = gaveUp, nowMs = gaveUp + wait - 1))
        assertTrue(BasemapReconnect.shouldReload(cameBack = false, retryQueued = false, gaveUpAtMs = gaveUp, nowMs = gaveUp + wait))
    }

    @Test
    fun withNothingWaitingItReloadsAsBefore() {
        assertTrue(BasemapReconnect.shouldReload(cameBack = false, retryQueued = false, gaveUpAtMs = null, nowMs = 0L))
    }
}
