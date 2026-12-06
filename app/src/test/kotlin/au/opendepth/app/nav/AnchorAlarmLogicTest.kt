package au.opendepth.app.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnchorAlarmLogicTest {

    private val anchor = Anchor(-19.0, 147.0, radiusM = 40.0, setMillis = 0L)

    /** A point [metres] north of the anchor. */
    private fun north(metres: Double) = -19.0 + metres / 111_195.0

    private fun watching(): AnchorAlarmLogic =
        AnchorAlarmLogic(0L).also { it.setWatch(AnchorWatch(anchor), keepStats = false, nowMs = 0L) }

    @Test
    fun `ticks don't count the last fix again`() {
        val logic = watching()
        // One stray fix outside, then GPS pauses for half a minute.
        logic.onFix(north(55.0), 147.0, 5.0, key = 1_000L, nowMs = 1_000L)
        for (t in 5_000L..30_000L step 5_000L) logic.tick(t)
        assertNull(logic.alarm)
        assertFalse(logic.status!!.dragging)
    }

    @Test
    fun `the same fix delivered twice counts once`() {
        val logic = watching()
        logic.onFix(north(55.0), 147.0, 5.0, key = 1_000L, nowMs = 1_000L)
        logic.onFix(north(55.0), 147.0, 5.0, key = 1_000L, nowMs = 1_500L)
        assertNull(logic.alarm)
        logic.onFix(north(56.0), 147.0, 5.0, key = 2_000L, nowMs = 2_000L)
        assertEquals(AnchorAlarm.DRAGGING, logic.alarm)
        assertTrue(logic.ringing)
    }

    @Test
    fun `dragging is heard even when every fix is rough`() {
        val logic = watching()
        logic.onFix(north(300.0), 147.0, 45.0, key = 1L, nowMs = 1_000L)
        logic.onFix(north(310.0), 147.0, 45.0, key = 2L, nowMs = 2_000L)
        assertEquals(AnchorAlarm.DRAGGING, logic.alarm)
    }

    @Test
    fun `fixes too rough to judge for a minute sound the alarm`() {
        val logic = watching()
        var t = 0L
        while (t <= 60_000L) {
            t += 1_000L
            logic.onFix(north(10.0), 147.0, 80.0, key = t, nowMs = t)
            if (t % 5_000L == 0L) logic.tick(t)
        }
        logic.tick(t + 1_000L)
        assertEquals(AnchorAlarm.GPS_ROUGH, logic.alarm)
        assertTrue(logic.ringing)
        // More rough fixes don't clear it.
        logic.onFix(north(10.0), 147.0, 80.0, key = t + 2_000L, nowMs = t + 2_000L)
        assertEquals(AnchorAlarm.GPS_ROUGH, logic.alarm)
        // Not silenced yet: a good fix keeps it ringing; once silenced, a good fix clears it.
        logic.onFix(north(10.0), 147.0, 5.0, key = t + 3_000L, nowMs = t + 3_000L)
        assertTrue(logic.ringing)
        assertTrue(logic.silence())
        logic.onFix(north(10.0), 147.0, 5.0, key = t + 4_000L, nowMs = t + 4_000L)
        assertNull(logic.alarm)
    }

    @Test
    fun `good fixes keep the rough GPS alarm away`() {
        val logic = watching()
        var t = 0L
        while (t <= 120_000L) {
            t += 1_000L
            // Mostly rough, with a good fix every 30 s.
            val accuracy = if (t % 30_000L == 0L) 5.0 else 80.0
            logic.onFix(north(10.0), 147.0, accuracy, key = t, nowMs = t)
            if (t % 5_000L == 0L) logic.tick(t)
        }
        assertNull(logic.alarm)
    }

    @Test
    fun `lost GPS then rough GPS stays silenced`() {
        val logic = watching()
        logic.tick(61_000L)
        assertEquals(AnchorAlarm.NO_GPS, logic.alarm)
        logic.silence()
        logic.onFix(north(10.0), 147.0, 80.0, key = 62_000L, nowMs = 62_000L)
        logic.tick(65_000L)
        assertEquals(AnchorAlarm.GPS_ROUGH, logic.alarm)
        assertFalse(logic.ringing)
        // A drag is a new alarm, silenced or not.
        logic.onFix(north(300.0), 147.0, 45.0, key = 66_000L, nowMs = 66_000L)
        logic.onFix(north(300.0), 147.0, 45.0, key = 67_000L, nowMs = 67_000L)
        assertEquals(AnchorAlarm.DRAGGING, logic.alarm)
        assertTrue(logic.ringing)
    }

    @Test
    fun `a new anchor starts afresh`() {
        val logic = watching()
        logic.onFix(north(55.0), 147.0, 5.0, key = 1L, nowMs = 1_000L)
        logic.onFix(north(56.0), 147.0, 5.0, key = 2L, nowMs = 2_000L)
        assertEquals(AnchorAlarm.DRAGGING, logic.alarm)
        logic.setWatch(AnchorWatch(anchor.copy(lat = north(55.0))), keepStats = false, nowMs = 3_000L)
        assertNull(logic.alarm)
        assertNull(logic.status)
        // The last fix may be checked against the new anchor once (its key is forgotten).
        logic.onFix(north(56.0), 147.0, 5.0, key = 2L, nowMs = 3_000L)
        assertFalse(logic.status!!.dragging)
        logic.tick(8_000L)
        assertNull(logic.alarm)
    }
}
