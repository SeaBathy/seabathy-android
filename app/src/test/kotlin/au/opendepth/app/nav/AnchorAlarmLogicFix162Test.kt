package au.opendepth.app.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Silence on the in-app alert only silences the alarm that alert was about. */
class AnchorAlarmLogicFix162Test {

    private val anchor = Anchor(-19.0, 147.0, radiusM = 40.0, setMillis = 0L)

    /** A point [metres] north of the anchor. */
    private fun north(metres: Double) = -19.0 + metres / 111_195.0

    private fun watching(): AnchorAlarmLogic =
        AnchorAlarmLogic(0L).also { it.setWatch(AnchorWatch(anchor), keepStats = false, nowMs = 0L) }

    /** No GPS for over a minute, then GPS comes back with the boat outside the circle. */
    private fun noGpsThenDragging(): AnchorAlarmLogic {
        val logic = watching()
        logic.tick(61_000L)
        assertEquals(AnchorAlarm.NO_GPS, logic.alarm)
        logic.onFix(north(300.0), 147.0, 5.0, key = 62_000L, nowMs = 62_000L)
        logic.onFix(north(305.0), 147.0, 5.0, key = 63_000L, nowMs = 63_000L)
        assertEquals(AnchorAlarm.DRAGGING, logic.alarm)
        assertTrue(logic.ringing)
        return logic
    }

    @Test
    fun `Silence on an old No GPS alert doesn't silence the anchor dragging`() {
        val logic = noGpsThenDragging()
        assertFalse(logic.silence(AnchorAlarm.NO_GPS))
        assertTrue(logic.ringing)
        assertEquals(AnchorAlarm.DRAGGING, logic.alarm)
    }

    @Test
    fun `Silence on the dragging alert silences it`() {
        val logic = noGpsThenDragging()
        assertTrue(logic.silence(AnchorAlarm.DRAGGING))
        assertFalse(logic.ringing)
    }

    @Test
    fun `Silence from the notification silences whatever is ringing`() {
        val logic = noGpsThenDragging()
        assertTrue(logic.silence())
        assertFalse(logic.ringing)
    }

    @Test
    fun `lost and rough GPS are one alarm for Silence`() {
        val logic = watching()
        logic.tick(61_000L)
        assertEquals(AnchorAlarm.NO_GPS, logic.alarm)
        // Rough fixes only: GPS is back but too rough to judge by.
        logic.onFix(north(10.0), 147.0, 80.0, key = 62_000L, nowMs = 62_000L)
        logic.tick(65_000L)
        assertEquals(AnchorAlarm.GPS_ROUGH, logic.alarm)
        assertTrue(logic.ringing)
        assertTrue(logic.silence(AnchorAlarm.NO_GPS))
        assertFalse(logic.ringing)
    }

    @Test
    fun `Silence does nothing when nothing is ringing`() {
        val logic = watching()
        assertFalse(logic.silence(AnchorAlarm.DRAGGING))
        assertFalse(logic.silence())
        assertFalse(logic.silenced)
    }
}
