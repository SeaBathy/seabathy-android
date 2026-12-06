package au.opendepth.app

import au.opendepth.app.MobFix.Action
import au.opendepth.app.MobFix.Quality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MobFixTest {

    @Test
    fun aRecentAccurateFixIsUsable() {
        assertTrue(MobFix.usable(ageMs = 2_000L, hasAccuracy = true, accuracyM = 8f))
        assertTrue(MobFix.usable(ageMs = 30_000L, hasAccuracy = true, accuracyM = 50f))
        assertEquals(Quality.GOOD, MobFix.quality(0L, true, 5f))
    }

    @Test
    fun aFixTooOldIsNeverUsed() {
        // The phone's remembered position from 4 minutes ago: about 740 m back at 6 kn.
        assertFalse(MobFix.usable(ageMs = 4 * 60_000L, hasAccuracy = true, accuracyM = 5f))
        assertEquals(Quality.UNUSABLE, MobFix.quality(31_000L, true, 5f))
        assertEquals(Quality.UNUSABLE, MobFix.quality(4 * 60_000L, true, 300f))
    }

    @Test
    fun aFixDatedFarAheadOfTheClockIsNotUsed() {
        assertEquals(Quality.UNUSABLE, MobFix.quality(-60_000L, true, 5f))
        assertEquals(Quality.GOOD, MobFix.quality(-1_000L, true, 5f))
    }

    @Test
    fun aRoughFixOnlyGivesAnApproximateMark() {
        assertFalse(MobFix.usable(ageMs = 1_000L, hasAccuracy = true, accuracyM = 51f))
        assertEquals(Quality.ROUGH, MobFix.quality(1_000L, true, 150f))
        assertEquals(Quality.ROUGH, MobFix.quality(1_000L, true, 500f))
        // A phone-mast position kilometres out isn't even approximate.
        assertEquals(Quality.UNUSABLE, MobFix.quality(1_000L, true, 2_000f))
    }

    @Test
    fun aFixWithNoAccuracyIsNotUsed() {
        assertFalse(MobFix.usable(ageMs = 1_000L, hasAccuracy = false, accuracyM = 0f))
        assertEquals(Quality.UNUSABLE, MobFix.quality(1_000L, false, 0f))
        assertEquals(Quality.UNUSABLE, MobFix.quality(1_000L, true, Float.NaN))
    }

    @Test
    fun aGoodFixMarksOrCorrects() {
        assertEquals(Action.MARK, MobFix.onFix(5_000L, hasProvisional = false, quality = Quality.GOOD))
        assertEquals(Action.CORRECT, MobFix.onFix(5_000L, hasProvisional = true, quality = Quality.GOOD))
    }

    @Test
    fun aRoughFixPutsDownOneApproximateMark() {
        assertEquals(Action.PROVISIONAL, MobFix.onFix(1_000L, hasProvisional = false, quality = Quality.ROUGH))
        assertEquals(Action.WAIT, MobFix.onFix(3_000L, hasProvisional = true, quality = Quality.ROUGH))
    }

    @Test
    fun anUnusableFixWaits() {
        assertEquals(Action.WAIT, MobFix.onFix(0L, hasProvisional = false, quality = Quality.UNUSABLE))
        assertEquals(Action.WAIT, MobFix.onFix(0L, hasProvisional = true, quality = Quality.UNUSABLE))
        assertEquals(Action.WAIT, MobFix.onFix(MobFix.WAIT_MS + 1, hasProvisional = false, quality = Quality.UNUSABLE))
    }

    @Test
    fun aFixLongAfterThePressAsksInsteadOfMarking() {
        // MOB pressed with no GPS, the first fix comes much later somewhere else: never marked silently.
        assertEquals(Action.ASK, MobFix.onFix(MobFix.WAIT_MS + 1, hasProvisional = false, quality = Quality.GOOD))
        assertEquals(Action.ASK, MobFix.onFix(10 * 60_000L, hasProvisional = false, quality = Quality.ROUGH))
        assertEquals(Action.MARK, MobFix.onFix(MobFix.WAIT_MS, hasProvisional = false, quality = Quality.GOOD))
    }

    @Test
    fun anApproximateMarkStopsBeingCorrectedAfterTheWait() {
        assertEquals(Action.GIVE_UP, MobFix.onFix(MobFix.WAIT_MS + 1, hasProvisional = true, quality = Quality.GOOD))
        assertEquals(Action.GIVE_UP, MobFix.onFix(MobFix.WAIT_MS + 1, hasProvisional = true, quality = Quality.UNUSABLE))
    }
}
