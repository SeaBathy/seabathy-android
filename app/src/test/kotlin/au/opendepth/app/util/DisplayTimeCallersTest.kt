package au.opendepth.app.util

import au.opendepth.app.conditions.ConditionsFeature
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavUnits
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone

/** Times on screen follow the zone chosen for them: the sea conditions notes and route ETAs. */
class DisplayTimeCallersTest {
    private lateinit var phoneZone: TimeZone
    private val hour = 3_600_000L
    private val fetched = LocalDateTime.parse("2026-12-18T02:00").atZone(ZoneId.of("UTC")).toInstant().toEpochMilli()

    @Before
    fun phoneInSydney() {
        phoneZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Australia/Sydney"))
        DisplayTime.chosen = DisplayTime.PHONE
    }

    @After
    fun restore() {
        TimeZone.setDefault(phoneZone)
        DisplayTime.chosen = DisplayTime.PHONE
    }

    @Test
    fun `the offline note says when, in the zone times are shown in`() {
        val now = fetched + 3 * hour
        val sydney = DisplayTime.format("EEE d MMM HH:mm", fetched, ZoneId.of("Australia/Sydney"), Locale.getDefault())
        val note = ConditionsFeature.staleNote(fetched, now, online = false)!!
        assertTrue(note, note.endsWith("($sydney)"))
        DisplayTime.chosen = DisplayTime.UTC
        val utc = DisplayTime.format("EEE d MMM HH:mm", fetched, ZoneId.of("UTC"), Locale.getDefault())
        assertNotEquals(sydney, utc)
        val inUtc = ConditionsFeature.staleNote(fetched, now, online = false)!!
        assertTrue(inUtc, inUtc.endsWith("($utc)"))
    }

    @Test
    fun `ETAs follow the zone times are shown in`() {
        // 02:00 UTC is 13:00 in Sydney (summer time) and 10:00 in Perth.
        assertEquals("13:00", NavFormat(NavUnits()).clock(fetched, nowMillis = fetched))
        DisplayTime.chosen = "Australia/Perth"
        assertEquals("10:00", NavFormat(NavUnits()).clock(fetched, nowMillis = fetched))
        // "Today" is Perth's day: 21:30 in Perth on Friday is already Saturday in Sydney.
        val evening = fetched + 11 * hour + 30 * 60_000L
        assertEquals("21:30", NavFormat(NavUnits()).clock(evening, nowMillis = fetched))
        DisplayTime.chosen = DisplayTime.PHONE
        assertEquals("Sat 00:30", NavFormat(NavUnits()).clock(evening, nowMillis = fetched))
    }

    @Test
    fun `an ETA on its own says its zone when it isn't the phone's`() {
        // The phone's zone: no tag, as before.
        assertEquals("13:00", NavFormat(NavUnits()).clockZoned(fetched, nowMillis = fetched))
        DisplayTime.chosen = DisplayTime.UTC
        assertEquals("02:00 UTC", NavFormat(NavUnits()).clockZoned(fetched, nowMillis = fetched))
        DisplayTime.chosen = "Australia/Perth"
        assertEquals("10:00 UTC+8", NavFormat(NavUnits()).clockZoned(fetched, nowMillis = fetched))
        // A zone that keeps the phone's time is the phone's.
        DisplayTime.chosen = "Australia/Sydney"
        assertEquals("13:00", NavFormat(NavUnits()).clockZoned(fetched, nowMillis = fetched))
        assertEquals("—", NavFormat(NavUnits()).clockZoned(null))
    }

    @Test
    fun `a time shown on its own (anchored at, a photo's) says its zone when it isn't the phone's`() {
        assertEquals("13:00", DisplayTime.formatTagged("HH:mm", fetched))
        DisplayTime.chosen = DisplayTime.UTC
        assertEquals("02:00 UTC", DisplayTime.formatTagged("HH:mm", fetched))
        assertEquals("Fri 18 Dec 2026, 02:00 UTC", DisplayTime.formatTagged("EEE d MMM yyyy, HH:mm", fetched))
    }
}
