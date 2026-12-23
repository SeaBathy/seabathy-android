package au.opendepth.app.storage

import com.seabathy.bathypicker.core.Catalog
import com.seabathy.bathypicker.core.Surveys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Which saved areas have newer depths, from the file's name and its sources file. */
class DepthUpdatesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val name = "High detail 33.900S 121.900E (0.100° x 0.200°).tif"

    private fun saved(sources: String?, name: String = this.name): File = folder.newFile(name).apply {
        writeText("depths")
        if (sources != null) File(path + AppOwnedArtifacts.SOURCES_SUFFIX).writeText(sources)
    }

    private fun sources(day: String, listDay: String? = null, more: String = "") =
        "Sources for x\nMade with SeaBathy 1.6.5 on $day. Not for navigation.\nOn the chart: x\n\nBase layer:\n  ${Catalog.CITATION}\n$more" +
            if (listDay != null) "\n${HighDetailDepths.LIST_LINE}$listDay\n" else ""

    private val list = Surveys.parse(
        """{"schema":"bathypicker-surveys/v1","built":"2026-12-23","surveys":[{"id":"wa","name":"Esperance seabed LiDAR 2024","kind":"wcs",
        "coverage":"ausseabed__Test_2m_2024_OV","added":"2026-12-23","year":2024,"res_m":5.0,"files":[{"bbox":[121.7,-34.0,122.1,-33.8]}],
        "bbox":[121.7,-34.0,122.1,-33.8],"licence":"CC BY 4.0"}]}""", "test")!!

    @Test
    fun theAreaIsReadBackFromTheName() {
        val a = DepthUpdates.areaOf(name)!!
        assertEquals(-33.95, a.south, 1e-9)
        assertEquals(122.0, a.east, 1e-9)
        assertEquals(name, HighDetailDepths.fileName(a))
        assertNotNull(DepthUpdates.areaOf("High detail 33.900S 121.900E (0.100° x 0.200°) 2026-12-24 2.tif"))
        assertNull(DepthUpdates.areaOf("Seabed 33.90S 121.90E (0.20°).tif"))
        assertNull(DepthUpdates.areaOf("My survey.tif"))
    }

    @Test
    fun aFileFromBeforeTheListIsBehindAndOneMadeFromItIsNot() {
        val old = DepthUpdates.made(saved(sources("2026-12-20")))!!
        assertEquals("Newer depths: Esperance seabed LiDAR 2024", DepthUpdates.newer(old, list, null)!!.line)
        val updated = DepthUpdates.made(saved(sources("2026-12-23", "2026-12-23"), "High detail 33.900S 121.900E (0.100° x 0.200°) 2026-12-23.tif"))!!
        assertEquals("2026-12-23", updated.listDay)
        assertNull(DepthUpdates.newer(updated, list, null))
        assertNull(DepthUpdates.newer(old, null, null))
    }

    @Test
    fun imasChangingItsDepthsCountsOnlyForFilesMadeFromThemBefore() {
        val made = DepthUpdates.made(saved(sources("2026-12-23", "2026-12-23")))!!
        assertNull(DepthUpdates.newer(made, list, "2024-10-07"))
        assertEquals("2027-02-01", DepthUpdates.newer(made, list, "2027-02-01")!!.imasDay)
        assertNull(DepthUpdates.newer(made.copy(sources = "put together from AusSeabed"), list, "2027-02-01"))
    }

    @Test
    fun anUpdatedFileGetsItsOwnNameAndIsTheOneReused() {
        val old = saved(null)
        val first = HighDetailDepths.updatedName(old, "2026-12-24")
        assertEquals("High detail 33.900S 121.900E (0.100° x 0.200°) 2026-12-24.tif", first.name)
        first.writeText("newer")
        first.setLastModified(old.lastModified() + 60_000)
        assertEquals("High detail 33.900S 121.900E (0.100° x 0.200°) 2026-12-24 2.tif", HighDetailDepths.updatedName(first, "2026-12-24").name)
        assertEquals(first, HighDetailDepths.newest(old))
        val other = File(folder.root, "High detail 33.900S 121.900E (0.300° x 0.200°).tif")
        assertEquals(other, HighDetailDepths.newest(other))
    }

    @Test
    fun filesOutsideAustraliaAreLeftAlone() {
        assertNull(DepthUpdates.made(saved(sources("2026-12-20"), "High detail 40.000N 70.000W (0.100° x 0.200°).tif")))
    }
}
