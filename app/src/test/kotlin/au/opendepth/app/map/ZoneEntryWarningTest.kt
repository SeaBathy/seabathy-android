package au.opendepth.app.map

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoneEntryWarningTest {

    private fun fishingRow(zone: String): String =
        MarineZonesController.describeZone("nt", "Great Barrier Reef", zone, "COM", "GBRMPA")
            .rows.first { it.label == "Fishing" }.value

    @Test
    fun `a scientific research zone closed to the public says entry needs a permit`() {
        val text = fishingRow("Scientific Research (closed to public access) Zone")
        assertTrue(text, text.contains("Entry is not allowed without a permit."))
    }

    @Test
    fun `preservation and restricted access zones still say entry is restricted`() {
        assertTrue(fishingRow("Preservation Zone").contains("Entry is also restricted."))
        assertTrue(fishingRow("Restricted Access Zone (1 May to 31 October (inclusive))").contains("Entry is also restricted."))
    }

    @Test
    fun `an ordinary no-take zone has no entry line`() {
        assertFalse(fishingRow("Marine National Park Zone").contains("Entry"))
    }

    @Test
    fun `the zone card says how old the data is`() {
        val fine = MarineZonesController.describeZone("gen", "Great Barrier Reef", "General Use Zone", "COM", "GBRMPA").fine.orEmpty()
        assertTrue(fine, fine.contains(MarineZonesController.DATA_DATE))
        assertTrue(FishingInfo.CLOSURES_CREDIT.contains(FishingInfo.CLOSURES_DATE))
    }
}
