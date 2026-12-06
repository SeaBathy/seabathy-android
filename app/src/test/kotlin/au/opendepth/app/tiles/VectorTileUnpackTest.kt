package au.opendepth.app.tiles

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPOutputStream

class VectorTileUnpackTest {

    /** A vector tile starts with field 3 (layers), wire type 2: 0x1A. */
    private val protobuf = byteArrayOf(0x1A, 0x05, 0x0A, 0x03, 'a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte())

    @Test
    fun `a gzipped tile is served unzipped`() {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(protobuf) }
        val served = unpackVectorTile(out.toByteArray())
        assertEquals(0x1A, served[0].toInt())
        assertArrayEquals(protobuf, served)
    }

    @Test
    fun `a zlib tile is served unzipped`() {
        val out = ByteArrayOutputStream()
        DeflaterOutputStream(out).use { it.write(protobuf) }
        assertArrayEquals(protobuf, unpackVectorTile(out.toByteArray()))
    }

    @Test
    fun `a plain tile is passed through`() {
        assertArrayEquals(protobuf, unpackVectorTile(protobuf))
        assertArrayEquals(ByteArray(0), unpackVectorTile(ByteArray(0)))
    }

    @Test
    fun `a damaged gzip tile fails rather than serving junk`() {
        val bad = byteArrayOf(0x1F, 0x8B.toByte(), 0x08, 0x00, 0x01, 0x02)
        assertTrue(runCatching { unpackVectorTile(bad) }.isFailure)
    }
}
