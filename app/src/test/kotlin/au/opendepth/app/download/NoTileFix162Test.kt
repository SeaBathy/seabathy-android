package au.opendepth.app.download

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * A tile the server has none of (404, 410, 204, an empty reply) is "no tile here": asked for once,
 * not retried, and not counted as a failed download. Real failures are still retried.
 */
class NoTileFix162Test {
    private lateinit var server: ServerSocket
    private val requests = AtomicInteger()
    private val tile = ByteArray(200) { it.toByte() }

    @Before
    fun start() {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    socket.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val path = reader.readLine()?.split(" ")?.getOrNull(1).orEmpty()
                        while (reader.readLine()?.isNotEmpty() == true) { /* headers */ }
                        requests.incrementAndGet()
                        val out = s.getOutputStream()
                        val nl = "" + '\r' + '\n'
                        fun head(status: String, extra: String = "", length: Int = 0) =
                            out.write(("HTTP/1.1 " + status + nl + extra + "Content-Length: " + length + nl + "Connection: close" + nl + nl).toByteArray())
                        when {
                            path.startsWith("/missing/") -> head("404 Not Found")
                            path.startsWith("/gone/") -> head("410 Gone")
                            path.startsWith("/nocontent/") -> head("204 No Content")
                            path.startsWith("/emptyok/") -> head("200 OK", "Content-Type: image/png" + nl, 0)
                            path.startsWith("/broken/") -> head("500 Internal Server Error")
                            path.startsWith("/pause/") -> head("429 Too Many Requests", "Retry-After: 60" + nl)
                            else -> {
                                head("200 OK", "Content-Type: image/png" + nl, tile.size)
                                out.write(tile)
                            }
                        }
                        out.flush()
                    }
                }
            }
        }
    }

    @After
    fun stop() = server.close()

    private fun template(path: String) = "http://127.0.0.1:${server.localPort}/$path/{z}/{x}/{y}.png"

    @Test
    fun `a 404 is no tile, asked for once`() {
        val client = TileFetchClient()
        assertSame(FetchOutcome.NoTile, client.fetchForDownload(template("missing"), 10, 1, 1))
        assertEquals(1, requests.get())
        assertNull(client.refusal)
    }

    @Test
    fun `410 gone, 204 no content and an empty reply are no tile too`() {
        val client = TileFetchClient()
        assertSame(FetchOutcome.NoTile, client.fetchForDownload(template("gone"), 10, 1, 1))
        assertSame(FetchOutcome.NoTile, client.fetchForDownload(template("nocontent"), 10, 1, 1))
        assertSame(FetchOutcome.NoTile, client.fetchForDownload(template("emptyok"), 10, 1, 1))
        assertEquals(3, requests.get())
    }

    @Test
    fun `a server error is still a failure, retried`() {
        val client = TileFetchClient()
        val outcome = client.fetchForDownload(template("broken"), 10, 1, 1)
        assertFalse(outcome is FetchOutcome.NoTile)
        assertFalse(outcome is FetchOutcome.Success)
        assertEquals(RetryingFetcher.DEFAULT_MAX_ATTEMPTS, requests.get())
    }

    @Test
    fun `a real tile comes back with its bytes`() {
        val client = TileFetchClient()
        val outcome = client.fetchForDownload(template("ok"), 10, 1, 1)
        assertTrue(outcome is FetchOutcome.Success)
        assertEquals(tile.size, (outcome as FetchOutcome.Success).bytes.size)
        // The older call keeps its shape: bytes, or null for no tile.
        assertEquals(tile.size, client.fetchTile(template("ok"), 10, 2, 1)?.size)
        assertNull(client.fetchTile(template("missing"), 10, 1, 1))
    }

    @Test
    fun `cancelling ends a long pause the server asked for`() {
        val client = TileFetchClient()
        thread(isDaemon = true) {
            Thread.sleep(500)
            client.cancelInFlight()
        }
        val started = System.currentTimeMillis()
        // 429 with "Retry-After: 60": the second try would wait a minute.
        val outcome = client.fetchForDownload(template("pause"), 10, 1, 1)
        val took = System.currentTimeMillis() - started
        assertFalse(outcome is FetchOutcome.Success)
        assertTrue("took $took ms", took < 5_000)
    }
}
