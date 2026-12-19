package au.opendepth.app.util

import android.content.SharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone

/** The zone times are shown in: the phone's by default, UTC, or a chosen zone. */
class DisplayTimeTest {
    private val hour = 3_600_000L
    private lateinit var phoneZone: TimeZone

    @Before
    fun keepPhoneZone() {
        phoneZone = TimeZone.getDefault()
        DisplayTime.chosen = DisplayTime.PHONE
    }

    @After
    fun restore() {
        TimeZone.setDefault(phoneZone)
        DisplayTime.chosen = DisplayTime.PHONE
    }

    private fun at(text: String, zone: String): Long = LocalDateTime.parse(text).atZone(ZoneId.of(zone)).toInstant().toEpochMilli()

    @Test
    fun `following the phone picks up a change of the phone's zone`() {
        TimeZone.setDefault(TimeZone.getTimeZone("Australia/Sydney"))
        assertEquals(ZoneId.of("Australia/Sydney"), DisplayTime.zoneId)
        val t = at("2026-12-18T09:30", "Australia/Sydney")
        assertEquals("09:30", DisplayTime.format("HH:mm", t))
        // Travelling: the phone moves to Perth, and so do the times, with no restart.
        TimeZone.setDefault(TimeZone.getTimeZone("Australia/Perth"))
        assertEquals(ZoneId.of("Australia/Perth"), DisplayTime.zoneId)
        assertEquals("06:30", DisplayTime.format("HH:mm", t))
        assertEquals("Australia/Perth", DisplayTime.timeZone.id)
        assertTrue(DisplayTime.followsPhone)
        assertNull(DisplayTime.tag(t))
        assertNull(DisplayTime.header(t))
    }

    @Test
    fun `a bad zone falls back to the phone's`() {
        TimeZone.setDefault(TimeZone.getTimeZone("Australia/Sydney"))
        DisplayTime.chosen = "Not/AZone"
        assertEquals(ZoneId.of("Australia/Sydney"), DisplayTime.zoneId)
        assertEquals("Australia/Sydney", DisplayTime.timeZone.id)
        assertTrue(DisplayTime.followsPhone)
        assertNull(DisplayTime.tag())
        assertFalse(DisplayTime.isZone("Not/AZone"))
        assertTrue(DisplayTime.choiceLabel().startsWith("This phone's (Australia/Sydney, UTC+1"))
    }

    @Test
    fun `times in Sydney, Lord Howe, Kolkata, Chatham and UTC`() {
        TimeZone.setDefault(TimeZone.getTimeZone("Australia/Perth"))
        // 18 Dec 2026, 02:00 UTC: summer time in Sydney (+11), Lord Howe (+11) and Chatham (+13:45).
        val t = at("2026-12-18T02:00", "UTC")
        fun shown(zone: String): String {
            DisplayTime.chosen = zone
            return DisplayTime.format("EEE d MMM HH:mm", t)
        }
        assertEquals("Fri 18 Dec 13:00", shown("Australia/Sydney"))
        assertEquals("Fri 18 Dec 13:00", shown("Australia/Lord_Howe"))
        assertEquals("Fri 18 Dec 07:30", shown("Asia/Kolkata"))
        assertEquals("Fri 18 Dec 15:45", shown("Pacific/Chatham"))
        assertEquals("Fri 18 Dec 02:00", shown("UTC"))
        // Winter: Lord Howe moves only half an hour (+10:30), Sydney a whole hour (+10).
        val june = at("2026-06-18T02:00", "UTC")
        DisplayTime.chosen = "Australia/Lord_Howe"
        assertEquals("12:30", DisplayTime.format("HH:mm", june))
        assertEquals("UTC+10:30", DisplayTime.tag(june))
        assertEquals("UTC+11", DisplayTime.tag(t))
        DisplayTime.chosen = "Australia/Sydney"
        assertEquals("12:00", DisplayTime.format("HH:mm", june))
        // The language given is used.
        val french = DisplayTime.format("EEE d MMM HH:mm", t, Locale.FRANCE)
        assertTrue(french, french.startsWith("ven") && french.contains("déc") && french.endsWith("13:00"))
    }

    @Test
    fun `a change of zone shows at once, formatters are not mixed up`() {
        TimeZone.setDefault(TimeZone.getTimeZone("Australia/Sydney"))
        val t = at("2026-12-18T02:00", "UTC")
        DisplayTime.chosen = "Australia/Perth"
        assertEquals("10:00", DisplayTime.format("HH:mm", t))
        DisplayTime.chosen = "UTC"
        assertEquals("02:00", DisplayTime.format("HH:mm", t))
        DisplayTime.chosen = "Australia/Perth"
        assertEquals("10:00", DisplayTime.format("HH:mm", t))
    }

    @Test
    fun `days are 23 and 25 hours when Sydney's clocks change`() {
        DisplayTime.chosen = "Australia/Sydney"
        val sydney = ZoneId.of("Australia/Sydney")
        // Clocks go back on 5 April 2026: a 25-hour day.
        val april = at("2026-04-05T15:00", "Australia/Sydney")
        val aprilStart = DisplayTime.startOfDay(april)
        assertEquals(LocalDate.of(2026, 4, 5).atStartOfDay(sydney).toInstant().toEpochMilli(), aprilStart)
        assertEquals(25 * hour, DisplayTime.startOfDay(april, 1) - aprilStart)
        // Clocks go forward on 4 October 2026: a 23-hour day.
        val october = at("2026-10-04T15:00", "Australia/Sydney")
        val octoberStart = DisplayTime.startOfDay(october)
        assertEquals(LocalDate.of(2026, 10, 4).atStartOfDay(sydney).toInstant().toEpochMilli(), octoberStart)
        assertEquals(23 * hour, DisplayTime.startOfDay(october, 1) - octoberStart)
        // Days before, too.
        assertEquals(LocalDate.of(2026, 10, 2).atStartOfDay(sydney).toInstant().toEpochMilli(), DisplayTime.startOfDay(october, -2))
    }

    @Test
    fun `the day starts at the chosen zone's midnight, not the phone's`() {
        TimeZone.setDefault(TimeZone.getTimeZone("Australia/Sydney"))
        val t = at("2026-12-18T09:00", "Australia/Sydney")
        assertEquals(at("2026-12-18T00:00", "Australia/Sydney"), DisplayTime.startOfDay(t))
        DisplayTime.chosen = "UTC"
        // 09:00 in Sydney is 22:00 the day before in UTC.
        assertEquals(at("2026-12-17T00:00", "UTC"), DisplayTime.startOfDay(t))
        DisplayTime.chosen = "Australia/Perth"
        assertEquals(at("2026-12-18T00:00", "Australia/Perth"), DisplayTime.startOfDay(t))
    }

    @Test
    fun `the tag says the offset only when times aren't the phone's`() {
        TimeZone.setDefault(TimeZone.getTimeZone("Australia/Sydney"))
        val t = at("2026-12-18T02:00", "UTC")
        assertNull(DisplayTime.tag(t))
        DisplayTime.chosen = "UTC"
        assertEquals("UTC", DisplayTime.tag(t))
        assertEquals("Times in UTC", DisplayTime.header(t))
        DisplayTime.chosen = "Australia/Brisbane"
        assertEquals("UTC+10", DisplayTime.tag(t))
        assertEquals("Times in UTC+10 (Australia/Brisbane)", DisplayTime.header(t))
        DisplayTime.chosen = "America/St_Johns"
        assertEquals("UTC-3:30", DisplayTime.tag(t))
        assertEquals("Times in UTC-3:30 (America/St Johns)", DisplayTime.header(t))
        // The phone's own zone picked by name reads the same as following it.
        DisplayTime.chosen = "Australia/Sydney"
        assertNull(DisplayTime.tag(t))
        assertNull(DisplayTime.header(t))
    }

    @Test
    fun `Settings names the choice`() {
        TimeZone.setDefault(TimeZone.getTimeZone("Australia/Sydney"))
        val summer = at("2026-12-18T02:00", "UTC")
        assertEquals("This phone's (Australia/Sydney, UTC+11)", DisplayTime.choiceLabel(DisplayTime.PHONE, summer))
        assertEquals("UTC", DisplayTime.choiceLabel(DisplayTime.UTC, summer))
        assertEquals("Australia/Perth (UTC+8)", DisplayTime.choiceLabel("Australia/Perth", summer))
        assertEquals("Australia/Lord Howe (UTC+11)", DisplayTime.choiceLabel("Australia/Lord_Howe", summer))
    }

    @Test
    fun `zones are offered by region, with their offsets`() {
        val summer = at("2026-12-18T02:00", "UTC")
        val australia = DisplayTime.zonesIn("Australia", summer)
        val perth = australia.single { it.id == "Australia/Perth" }
        assertEquals("Perth · UTC+8", perth.label)
        assertEquals("Lord Howe · UTC+11", australia.single { it.id == "Australia/Lord_Howe" }.label)
        // Old capital-letter aliases are left out; the cities are there.
        assertTrue(australia.none { it.id == "Australia/NSW" || it.id == "Australia/ACT" })
        assertTrue(australia.all { it.id.startsWith("Australia/") })
        // So are the old long names kept as links (North, Queensland, Canberra, Yancowinna).
        val links = listOf("Australia/North", "Australia/Queensland", "Australia/Canberra", "Australia/Yancowinna", "Australia/West")
        assertTrue(australia.map { it.id }.toString(), australia.none { it.id in links })
        assertTrue(australia.any { it.id == "Australia/Brisbane" } && australia.any { it.id == "Australia/Broken_Hill" })
        assertTrue(DisplayTime.zonesIn("Asia", summer).none { it.id == "Asia/Calcutta" || it.id == "Asia/Saigon" })
        // An old name stays when the phone doesn't have the zone it stands for.
        assertEquals(listOf("Australia/Queensland"), DisplayTime.zonesIn("Australia", summer, setOf("Australia/Queensland")).map { it.id })
        assertEquals(australia.map { it.label }.sorted(), australia.map { it.label })
        val kolkata = DisplayTime.zonesIn("Asia", summer).single { it.id == "Asia/Kolkata" }
        assertEquals("Kolkata · UTC+5:30", kolkata.label)
        val buenosAires = DisplayTime.zonesIn("America", summer).single { it.id == "America/Argentina/Buenos_Aires" }
        assertEquals("Buenos Aires (Argentina) · UTC-3", buenosAires.label)
        // Every region offered has zones; Etc and SystemV are never offered.
        DisplayTime.REGIONS.forEach { (region, _) -> assertTrue(region, DisplayTime.zonesIn(region, summer).isNotEmpty()) }
        assertTrue(DisplayTime.REGIONS.none { it.first == "Etc" || it.first == "SystemV" })
        // An id the phone doesn't know is not offered.
        assertTrue(DisplayTime.zonesIn("Australia", summer, setOf("Australia/Perth", "Australia/Nowhere")).map { it.id } == listOf("Australia/Perth"))
    }

    @Test
    fun `the choice is saved and read back`() {
        val prefs = MemoryPrefs()
        DisplayTime.set(prefs, "Australia/Perth")
        assertEquals("Australia/Perth", prefs.getString(DisplayTime.KEY, null))
        DisplayTime.chosen = DisplayTime.PHONE
        DisplayTime.load(prefs)
        assertEquals("Australia/Perth", DisplayTime.chosen)
        // Back to the phone's: nothing kept.
        DisplayTime.set(prefs, DisplayTime.PHONE)
        assertFalse(prefs.contains(DisplayTime.KEY))
        DisplayTime.chosen = "UTC"
        DisplayTime.load(prefs)
        assertEquals(DisplayTime.PHONE, DisplayTime.chosen)
    }

    /** In-memory [SharedPreferences] for strings. */
    private class MemoryPrefs : SharedPreferences {
        val map = LinkedHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
        override fun getString(key: String, defValue: String?) = map[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String, defValue: Int) = defValue
        override fun getLong(key: String, defValue: Long) = defValue
        override fun getFloat(key: String, defValue: Float) = defValue
        override fun getBoolean(key: String, defValue: Boolean) = defValue
        override fun contains(key: String) = key in map
        override fun edit(): SharedPreferences.Editor = Editor()
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        inner class Editor : SharedPreferences.Editor {
            private val puts = LinkedHashMap<String, Any?>()
            private val removes = mutableSetOf<String>()
            override fun putString(k: String, v: String?) = apply { puts[k] = v }
            override fun putStringSet(k: String, v: MutableSet<String>?) = apply { puts[k] = v }
            override fun putInt(k: String, v: Int) = apply { puts[k] = v }
            override fun putLong(k: String, v: Long) = apply { puts[k] = v }
            override fun putFloat(k: String, v: Float) = apply { puts[k] = v }
            override fun putBoolean(k: String, v: Boolean) = apply { puts[k] = v }
            override fun remove(k: String) = apply { removes += k }
            override fun clear() = apply { map.clear() }
            override fun commit(): Boolean {
                removes.forEach { map.remove(it) }
                map.putAll(puts)
                return true
            }
            override fun apply() { commit() }
        }
    }
}
