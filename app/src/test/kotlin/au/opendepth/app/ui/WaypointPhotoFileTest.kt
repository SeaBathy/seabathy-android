package au.opendepth.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WaypointPhotoFileTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun aPlainNameIsInThePhotosFolder() {
        val dir = temp.newFolder("photos")
        assertEquals(File(dir, "a1b2.jpg"), waypointPhotoFile(dir, "a1b2.jpg"))
    }

    @Test
    fun namesThatLeaveTheFolderAreRefused() {
        val dir = temp.newFolder("photos")
        assertNull(waypointPhotoFile(dir, "../shared_prefs/od.xml"))
        assertNull(waypointPhotoFile(dir, "..\\od.xml"))
        assertNull(waypointPhotoFile(dir, "sub/p.jpg"))
        assertNull(waypointPhotoFile(dir, ".."))
        assertNull(waypointPhotoFile(dir, "."))
    }

    @Test
    fun aMissingNameIsRefused() {
        val dir = temp.newFolder("photos")
        assertNull(waypointPhotoFile(dir, null))
        assertNull(waypointPhotoFile(dir, ""))
    }
}
