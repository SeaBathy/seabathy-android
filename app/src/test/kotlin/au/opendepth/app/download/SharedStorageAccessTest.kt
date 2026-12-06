package au.opendepth.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedStorageAccessTest {

    @Test
    fun `from Android 11 only all files access counts`() {
        assertTrue(sharedAccessFor(sdk = 30, isManager = true, isLegacy = false, writeGranted = false))
        assertFalse(sharedAccessFor(sdk = 36, isManager = false, isLegacy = false, writeGranted = true))
    }

    @Test
    fun `on Android 10 a storage grant without legacy storage is not shared access`() {
        assertFalse(sharedAccessFor(sdk = 29, isManager = false, isLegacy = false, writeGranted = true))
        assertTrue(sharedAccessFor(sdk = 29, isManager = false, isLegacy = true, writeGranted = true))
        // So offline maps go to the app's own folder there.
        val access = sharedAccessFor(sdk = 29, isManager = false, isLegacy = false, writeGranted = true)
        assertEquals(OfflineFolder.APP, offlineFolderFor(hasAllFilesAccess = access, sdk = 29))
    }

    @Test
    fun `before Android 10 the storage permission is enough`() {
        assertTrue(sharedAccessFor(sdk = 28, isManager = false, isLegacy = false, writeGranted = true))
        assertFalse(sharedAccessFor(sdk = 26, isManager = false, isLegacy = false, writeGranted = false))
    }
}
