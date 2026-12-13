package au.opendepth.app.map

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * A chart's tile store is opened by the tile server on the first tile, not
 * on the main thread when the chart goes on the map (opening can empty a
 * big store), and nothing is left open when the chart never draws a tile.
 */
class ChartTilesLazyStoreFix162Test {

    private class FakeStore : ChartTiles.Store {
        val tiles = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
        val closes = AtomicInteger(0)
        override fun read(z: Int, x: Int, y: Int): ByteArray? = tiles["$z/$x/$y"]
        override fun write(z: Int, x: Int, y: Int, bytes: ByteArray) {
            tiles["$z/$x/$y"] = bytes
        }
        override fun close() {
            closes.incrementAndGet()
        }
    }

    @Test
    fun `nothing is opened until a tile is read or written`() {
        val opens = AtomicInteger(0)
        val inner = FakeStore()
        val store = ChartTiles.LazyStore { opens.incrementAndGet(); inner }
        assertEquals(0, opens.get())
        store.write(3, 1, 2, byteArrayOf(7))
        assertEquals(1, opens.get())
        assertArrayEquals(byteArrayOf(7), store.read(3, 1, 2))
        assertNull(store.read(3, 1, 3))
        assertEquals(1, opens.get())
    }

    @Test
    fun `closed before it was ever opened, it opens nothing`() {
        val opens = AtomicInteger(0)
        val store = ChartTiles.LazyStore { opens.incrementAndGet(); FakeStore() }
        store.close()
        assertNull(store.read(0, 0, 0))
        store.write(0, 0, 0, byteArrayOf(1))
        assertEquals(0, opens.get())
    }

    @Test
    fun `a store that cannot be opened is not tried again`() {
        val opens = AtomicInteger(0)
        val none = ChartTiles.LazyStore { opens.incrementAndGet(); null }
        repeat(5) { assertNull(none.read(1, 0, 0)) }
        none.write(1, 0, 0, byteArrayOf(1))
        assertEquals(1, opens.get())

        val failing = ChartTiles.LazyStore { opens.incrementAndGet(); throw IllegalStateException("disk full") }
        repeat(5) { assertNull(failing.read(1, 0, 0)) }
        assertEquals(2, opens.get())
        failing.close()
    }

    @Test
    fun `the opened store is closed once, and no tile is kept after`() {
        val inner = FakeStore()
        val store = ChartTiles.LazyStore { inner }
        store.write(2, 0, 0, byteArrayOf(4))
        store.close()
        store.close()
        assertEquals(1, inner.closes.get())
        assertNull(store.read(2, 0, 0))
        store.write(2, 1, 1, byteArrayOf(5))
        assertNull(inner.tiles["2/1/1"])
    }

    @Test(timeout = 10_000)
    fun `closed while it opens, what it opened is closed and close does not wait`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val inner = FakeStore()
        val store = ChartTiles.LazyStore {
            entered.countDown()
            release.await()
            inner
        }
        val read = AtomicReference<Any?>("not yet")
        val server = Thread { read.set(store.read(5, 5, 5)) }
        server.start()
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        // The main thread closes the chart while a tile server thread is still opening its store.
        store.close()
        release.countDown()
        server.join(5_000)
        assertNull(read.get())
        assertEquals(1, inner.closes.get())
    }
}
