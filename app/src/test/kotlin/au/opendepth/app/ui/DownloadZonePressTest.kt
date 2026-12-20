package au.opendepth.app.ui

import au.opendepth.app.ui.DownloadZoneDialog.PressAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Download pressed straight after drawing the box used to do nothing until Assess had been pressed. */
class DownloadZonePressTest {

    @Test
    fun `Download before any Assess checks the size and then starts`() {
        assertEquals(PressAction.Assess(8..14, thenDownload = true), DownloadZoneDialog.pressAction(download = true, assessed = null, shown = 8..14))
    }

    @Test
    fun `Download after Assess for the zooms shown starts at once`() {
        assertEquals(PressAction.Start(8..14), DownloadZoneDialog.pressAction(download = true, assessed = 8..14, shown = 8..14))
    }

    @Test
    fun `Download after the zooms changed checks the new zooms first`() {
        assertEquals(PressAction.Assess(8..13, thenDownload = true), DownloadZoneDialog.pressAction(download = true, assessed = 8..14, shown = 8..13))
    }

    @Test
    fun `Assess only checks, assessed or not`() {
        assertEquals(PressAction.Assess(8..14, thenDownload = false), DownloadZoneDialog.pressAction(download = false, assessed = null, shown = 8..14))
        assertEquals(PressAction.Assess(8..14, thenDownload = false), DownloadZoneDialog.pressAction(download = false, assessed = 8..14, shown = 8..14))
    }

    @Test
    fun `zooms that aren't a range are said, for either button`() {
        assertEquals(PressAction.BadZooms, DownloadZoneDialog.pressAction(download = true, assessed = 8..14, shown = null))
        assertEquals(PressAction.BadZooms, DownloadZoneDialog.pressAction(download = false, assessed = null, shown = null))
    }

    @Test
    fun `the zoom fields are read as a range`() {
        assertEquals(8..14, DownloadZoneDialog.readZoomRange("8", " 14 "))
        assertNull(DownloadZoneDialog.readZoomRange("14", "8"))
        assertNull(DownloadZoneDialog.readZoomRange("", "8"))
        assertNull(DownloadZoneDialog.readZoomRange("-1", "8"))
    }
}
