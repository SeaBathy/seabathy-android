package au.opendepth.app.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** A high-detail file is named from its box's middle and both spans, so another box never reuses it. */
class HighDetailFileNameTest {

    private fun area(s: Double, w: Double, n: Double, e: Double) = SeabedDownload.Area(s, w, n, e, trimmed = false)

    @Test
    fun theNameCarriesTheMiddleAndBothSpans() {
        assertEquals(
            "High detail 20.250S 148.900E (0.100° x 0.200°).tif",
            HighDetailDepths.fileName(area(-20.30, 148.80, -20.20, 149.00))
        )
    }

    @Test
    fun aTallerOrWiderBoxOverTheSameSpotGetsItsOwnFile() {
        val tall = HighDetailDepths.fileName(area(-20.40, 148.80, -20.10, 149.00))   // 0.30 tall, 0.20 wide
        val wide = HighDetailDepths.fileName(area(-20.35, 148.75, -20.15, 149.05))   // 0.20 tall, 0.30 wide
        assertNotEquals(tall, wide)
        // The same box again keeps its file.
        assertEquals(tall, HighDetailDepths.fileName(area(-20.40, 148.80, -20.10, 149.00)))
    }

    @Test
    fun aBoxShiftedSixHundredMetresGetsItsOwnFile() {
        val a = HighDetailDepths.fileName(area(-20.300, 148.800, -20.200, 149.000))
        val b = HighDetailDepths.fileName(area(-20.300, 148.806, -20.200, 149.006))
        assertNotEquals(a, b)
    }
}
