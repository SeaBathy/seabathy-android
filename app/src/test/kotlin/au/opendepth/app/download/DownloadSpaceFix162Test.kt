package au.opendepth.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** An offline download is refused up front, or stopped while running, before it fills the phone. */
class DownloadSpaceFix162Test {

    @get:Rule
    val temp = TemporaryFolder()

    private val mb = 1024L * 1024

    @Test
    fun `a download that fits with the margin to spare is allowed`() {
        assertNull(notEnoughSpaceReason(estimatedBytes = 500 * mb, usableBytes = 500 * mb + DOWNLOAD_SPACE_MARGIN_BYTES))
        assertNull(notEnoughSpaceReason(estimatedBytes = 10 * mb, usableBytes = 8_000 * mb))
    }

    @Test
    fun `a download that would eat into the margin is refused with the numbers`() {
        // The audit's case: about 4 GB on a phone with 2.5 GB free.
        val reason = notEnoughSpaceReason(estimatedBytes = 4_000 * mb, usableBytes = 2_500 * mb)
        assertNotNull(reason)
        assertTrue(reason!!, reason.startsWith("Not enough free storage"))
        assertTrue(reason, reason.contains("3.9 GB"))
        assertTrue(reason, reason.contains("2.4 GB"))
        assertNotNull(notEnoughSpaceReason(estimatedBytes = 500 * mb, usableBytes = 500 * mb + DOWNLOAD_SPACE_MARGIN_BYTES - 1))
    }

    @Test
    fun `free space that can't be told is not a reason to refuse`() {
        assertNull(notEnoughSpaceReason(estimatedBytes = 4_000 * mb, usableBytes = 0L))
        assertFalse(isLowOnStorage(0L))
    }

    @Test
    fun `a running download stops only when the phone is down to its last bit of space`() {
        assertTrue(isLowOnStorage(1L))
        assertTrue(isLowOnStorage(DOWNLOAD_MIN_FREE_BYTES - 1))
        assertFalse(isLowOnStorage(DOWNLOAD_MIN_FREE_BYTES))
        assertFalse(isLowOnStorage(10_000 * mb))
    }

    @Test
    fun `a folder not created yet is measured where it will be`() {
        val notYet = File(temp.root, "Download/SeaBathy")
        assertFalse(notYet.exists())
        // Java says 0 for a path that doesn't exist; its parent's free space is the real answer.
        assertEquals(0L, notYet.usableSpace)
        assertTrue(usableSpaceFor(notYet) > 0L)
        assertEquals(temp.root.usableSpace.toDouble(), usableSpaceFor(notYet).toDouble(), 64.0 * mb)
    }
}
