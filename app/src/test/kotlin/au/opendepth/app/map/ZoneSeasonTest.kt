package au.opendepth.app.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoneSeasonTest {

    @Test
    fun `a summer season over the new year applies only in summer, both ends included`() {
        assertTrue(ZoneSeason.inForce("11-01", "04-30", "11-01"))
        assertTrue(ZoneSeason.inForce("11-01", "04-30", "12-25"))
        assertTrue(ZoneSeason.inForce("11-01", "04-30", "01-01"))
        assertTrue(ZoneSeason.inForce("11-01", "04-30", "04-30"))
        assertFalse(ZoneSeason.inForce("11-01", "04-30", "05-01"))
        assertFalse(ZoneSeason.inForce("11-01", "04-30", "10-31"))
    }

    @Test
    fun `a winter season inside the year applies only in winter`() {
        assertTrue(ZoneSeason.inForce("05-01", "10-31", "05-01"))
        assertTrue(ZoneSeason.inForce("05-01", "10-31", "07-15"))
        assertTrue(ZoneSeason.inForce("05-01", "10-31", "10-31"))
        assertFalse(ZoneSeason.inForce("05-01", "10-31", "04-30"))
        assertFalse(ZoneSeason.inForce("05-01", "10-31", "11-01"))
    }

    @Test
    fun `no season or one that can't be read counts as all year`() {
        assertTrue(ZoneSeason.inForce(null, null, "07-15"))
        assertTrue(ZoneSeason.inForce("11-01", null, "07-15"))
        assertTrue(ZoneSeason.inForce("", "04-30", "07-15"))
        assertTrue(ZoneSeason.inForce("1 Nov", "30 Apr", "07-15"))
        assertTrue(ZoneSeason.inForce("13-01", "04-30", "07-15"))
        assertTrue(ZoneSeason.inForce("11-1", "04-30", "07-15"))
    }

    @Test
    fun `the season reads as days and months`() {
        assertEquals("1 Nov to 30 Apr", ZoneSeason.label("11-01", "04-30"))
        assertEquals("1 May to 31 Oct", ZoneSeason.label("05-01", "10-31"))
        assertNull(ZoneSeason.label(null, "04-30"))
        assertNull(ZoneSeason.label("Nov", "Apr"))
    }

    @Test
    fun `today is taken in Adelaide`() {
        // 2026-12-31 14:00 UTC is already 1 January (00:30) in Adelaide, summer time UTC+10:30.
        assertEquals("01-01", ZoneSeason.today(1798725600000L))
        // 2026-07-01 12:00 UTC is 21:30 the same day in Adelaide (UTC+9:30).
        assertEquals("07-01", ZoneSeason.today(1782907200000L))
    }

    @Test
    fun `an in-season seasonal zone says when it applies`() {
        val info = MarineZonesController.describeZone("nt", "Far West Coast Marine Park", "Sanctuary Zone", "SA", "SA DEW", "11-01", "04-30")
        assertEquals("Applies 1 Nov to 30 Apr", info.rows.first { it.label == "Seasonal" }.value)
        val allYear = MarineZonesController.describeZone("nt", "Far West Coast Marine Park", "Sanctuary Zone", "SA", "SA DEW")
        assertTrue(allYear.rows.none { it.label == "Seasonal" })
    }

    @Test
    fun `a CAPAD park outline in WA, NT, VIC or TAS says its zoning isn't shown`() {
        fun fishing(state: String, source: String) =
            MarineZonesController.describeZone("gen", "A park", null, state, source).rows.first { it.label == "Fishing" }.value
        for (state in listOf("WA", "NT", "VIC", "TAS")) {
            assertTrue(state, fishing(state, "CAPAD").startsWith("Park outline: zoning isn't shown here"))
        }
        assertTrue(fishing("NSW", "NSW DPI").startsWith("Fishing may be allowed"))
        assertTrue(fishing("COM", "DCCEEW").startsWith("Fishing may be allowed"))
    }
}
