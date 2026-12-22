package com.seabathy.bathypicker.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class TiffCreditTest {
    @get:Rule val folder = TemporaryFolder()

    private fun depths(): File = folder.newFile("d.tif").also { f ->
        FakeNet.tiff(f, 40, 30, 149.0, -20.0, 0.001, 0.001, Float.NaN) { x, y -> -(x + y).toFloat() }
    }

    @Test
    fun `a credit written is read back, and the depths are not touched`() {
        val f = depths()
        val before = f.readBytes()
        assertEquals("", TiffCredit.read(f))
        TiffCredit.write(f, "Depths: Toitū Te Whenua, CC BY 4.0")
        assertEquals("Depths: Toitū Te Whenua, CC BY 4.0", TiffCredit.read(f))
        // Only the header's address of the first directory changed; everything else was added after the end.
        val after = f.readBytes()
        assertArrayEquals(before.copyOfRange(16, before.size), after.copyOfRange(16, before.size))
        // The engine still opens it: same place, same size.
        val t = RemoteTiff.open(f.toURI().toString(), Job().apply { start() })
        assertEquals(149.0, t.gt[0], 1e-9)
        assertEquals(0.001, t.gt[1], 1e-12)
    }

    @Test
    fun `written again it replaces the old one`() {
        val f = depths()
        TiffCredit.write(f, "First")
        TiffCredit.write(f, "Second credit")
        assertEquals("Second credit", TiffCredit.read(f))
        TiffCredit.write(f, "abc")   // short enough to sit in the entry itself
        assertEquals("abc", TiffCredit.read(f))
    }

    @Test
    fun `big-endian and BigTIFF`() {
        // A bare big-endian classic TIFF: one entry (width), no next directory.
        val classic = ByteBuffer.allocate(26).order(ByteOrder.BIG_ENDIAN).put("MM".toByteArray()).putShort(42).putInt(8)
            .putShort(1).putShort(256).putShort(3).putInt(1).putShort(7).putShort(0).putInt(0).array()
        val a = folder.newFile("mm.tif").apply { writeBytes(classic) }
        TiffCredit.write(a, "Big-endian credit")
        assertEquals("Big-endian credit", TiffCredit.read(a))
        val big = ByteBuffer.allocate(52).order(ByteOrder.LITTLE_ENDIAN).put("II".toByteArray()).putShort(43).putShort(8).putShort(0).putLong(16)
            .putLong(1).putShort(256).putShort(3).putLong(1).putLong(7).putLong(0).array()
        val b = folder.newFile("big.tif").apply { writeBytes(big) }
        TiffCredit.write(b, "BigTIFF credit")
        assertEquals("BigTIFF credit", TiffCredit.read(b))
    }

    @Test
    fun `anything that isn't a TIFF has no credit and isn't changed`() {
        val f = folder.newFile("x.tif").apply { writeText("<html>not a tiff at all</html>") }
        assertEquals("", TiffCredit.read(f))
        assertTrue(runCatching { TiffCredit.write(f, "c") }.isFailure)
        assertEquals("<html>not a tiff at all</html>", f.readText())
        assertEquals("", TiffCredit.read(folder.newFile("empty.tif")))
    }
}
