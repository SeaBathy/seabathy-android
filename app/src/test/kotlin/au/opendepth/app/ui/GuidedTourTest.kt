package au.opendepth.app.ui

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuidedTourTest {

    @Test
    fun `starts only on a fresh install and only if not seen`() {
        assertTrue(GuidedTour.shouldStart(termsBefore = 0, tourSeen = 0))
        // Agreeing again to new terms after an update: no tour.
        assertFalse(GuidedTour.shouldStart(termsBefore = 1, tourSeen = 0))
        assertFalse(GuidedTour.shouldStart(termsBefore = SafetyTerms.VERSION, tourSeen = 0))
        // Seen already (after a restore, say): no tour.
        assertFalse(GuidedTour.shouldStart(termsBefore = 0, tourSeen = GuidedTour.TOUR_VERSION))
        assertFalse(GuidedTour.shouldStart(termsBefore = 0, tourSeen = GuidedTour.TOUR_VERSION + 1))
    }

    @Test
    fun `the steps keep a stable order, one for each control`() {
        assertEquals(GuidedTour.Target.entries.toList(), GuidedTour.STEPS.map { it.target })
        for (s in GuidedTour.STEPS) assertTrue(s.title.isNotBlank() && s.text.isNotBlank())
        // Man overboard says to call for help first.
        assertTrue(GuidedTour.STEPS.first { it.target == GuidedTour.Target.MOB }.text.contains("call for help first"))
    }

    @Test
    fun `controls not on screen are left out, the rest stay in order`() {
        val gone = setOf(GuidedTour.Target.MOB, GuidedTour.Target.TIDE_CHIP, GuidedTour.Target.SEA_BOX)
        val steps = GuidedTour.steps { it !in gone }
        assertEquals(GuidedTour.STEPS.size - gone.size, steps.size)
        assertTrue(steps.none { it.target in gone })
        assertEquals(GuidedTour.STEPS.filter { it.target !in gone }, steps)
        assertTrue(GuidedTour.steps { false }.isEmpty())
    }

    @Test
    fun `the forward button counts the steps and ends with Done`() {
        assertEquals("Next (2 of 9)", GuidedTour.nextLabel(0, 9))
        assertEquals("Next (9 of 9)", GuidedTour.nextLabel(7, 9))
        assertEquals("Done", GuidedTour.nextLabel(8, 9))
        assertEquals("Step 3 of 9", GuidedTour.progress(2, 9))
    }

    @Test
    fun `a control gone since the tour started isn't counted, so the last step there is says Done`() {
        // The 8th of 9 shown; the 9th's control has gone: Done, step 8 of 8.
        val (position, count) = GuidedTour.numbering(shownBefore = 7, laterOnScreen = 0)
        assertEquals("Done", GuidedTour.nextLabel(position, count))
        assertEquals("Step 8 of 8", GuidedTour.progress(position, count))
        // With both later controls still there: as counted at the start.
        val (p2, c2) = GuidedTour.numbering(shownBefore = 1, laterOnScreen = 7)
        assertEquals("Next (3 of 9)", GuidedTour.nextLabel(p2, c2))
        assertEquals("Step 2 of 9", GuidedTour.progress(p2, c2))
    }

    @Test
    fun `a tour brought back carries on from its step`() {
        val from = GuidedTour.STEPS.indexOfFirst { it.target == GuidedTour.Target.MOB }
        val steps = GuidedTour.steps(from) { true }
        assertEquals(GuidedTour.Target.MOB, steps.first().target)
        assertEquals(GuidedTour.STEPS.size - from, steps.size)
    }

    @Test
    fun `skipping marks the tour seen, so it doesn't start again`() {
        val prefs = IntPrefs()
        assertEquals(0, GuidedTour.seen(prefs))
        GuidedTour.markSeen(prefs)
        assertEquals(GuidedTour.TOUR_VERSION, GuidedTour.seen(prefs))
        assertFalse(GuidedTour.shouldStart(0, GuidedTour.seen(prefs)))
    }

    /** In-memory settings holding ints (no Robolectric here). */
    private class IntPrefs : SharedPreferences {
        val values = mutableMapOf<String, Int>()
        override fun getInt(key: String?, defValue: Int): Int = values[key] ?: defValue
        override fun getString(key: String?, defValue: String?): String? = defValue
        override fun contains(key: String?): Boolean = values.containsKey(key)
        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getLong(key: String?, defValue: Long): Long = defValue
        override fun getFloat(key: String?, defValue: Float): Float = defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val puts = mutableMapOf<String, Int>()
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply { puts[key!!] = value }
            override fun apply() {
                values.putAll(puts)
            }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun putString(key: String?, value: String?): SharedPreferences.Editor = this
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = this
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = this
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = this
            override fun remove(key: String?): SharedPreferences.Editor = this
            override fun clear(): SharedPreferences.Editor = this
        }
    }
}
