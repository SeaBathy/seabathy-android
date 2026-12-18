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
 * A WMTS map (AIMS's, from eAtlas) answers a tile past the edge of its pictures with a 400
 * "TileOutOfRange": that is "no tile here", asked for once, and not a failed download.
 */
class TileOutOfRangeTest {
    private lateinit var server: ServerSocket
    private val requests = AtomicInteger()

    private val outOfRange = """<?xml version="1.0" encoding="UTF-8"?>
<ExceptionReport version="1.1.0" xmlns="http://www.opengis.net/ows/1.1">
  <Exception exceptionCode="TileOutOfRange" locator="TILEROW">
    <ExceptionText>Row 614 is out of range, min: 535 max:610</ExceptionText>
  </Exception>
</ExceptionReport>"""

    private val badRequest = """<?xml version="1.0" encoding="UTF-8"?>
<ExceptionReport version="1.1.0" xmlns="http://www.opengis.net/ows/1.1">
  <Exception exceptionCode="InvalidParameterValue" locator="FORMAT"/>
</ExceptionReport>"""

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
                        val body = (if (path.startsWith("/outside/")) outOfRange else badRequest).toByteArray()
                        out.write(
                            ("HTTP/1.1 400 Bad Request" + nl + "Content-Type: text/xml" + nl + "Content-Length: " + body.size + nl +
                                "Connection: close" + nl + nl).toByteArray()
                        )
                        out.write(body)
                        out.flush()
                    }
                }
            }
        }
    }

    @After
    fun stop() = server.close()

    private fun template(path: String) = "http://127.0.0.1:${server.localPort}/$path/{z}/{y}/{x}?format=image/jpeg"

    @Test
    fun `a tile out of the map's range is no tile, asked for once`() {
        val client = TileFetchClient()
        assertSame(FetchOutcome.NoTile, client.fetchForDownload(template("outside"), 10, 942, 614))
        assertEquals(1, requests.get())
        assertNull(client.refusal)
    }

    @Test
    fun `any other bad request is still a failure, not an empty tile`() {
        val client = TileFetchClient()
        val outcome = client.fetchForDownload(template("broken"), 10, 942, 614)
        assertFalse(outcome is FetchOutcome.NoTile)
        assertFalse(outcome is FetchOutcome.Success)
        assertNull(client.refusal)
    }

    @Test
    fun `only a 400 naming TileOutOfRange counts`() {
        assertTrue(TileFetchClient.isTileOutOfRange(400, outOfRange))
        assertFalse(TileFetchClient.isTileOutOfRange(400, badRequest))
        assertFalse(TileFetchClient.isTileOutOfRange(400, ""))
        assertFalse(TileFetchClient.isTileOutOfRange(500, outOfRange))
    }
}
