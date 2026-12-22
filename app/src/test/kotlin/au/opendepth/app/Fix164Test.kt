package au.opendepth.app

import au.opendepth.app.conditions.FlowSpread
import au.opendepth.app.nav.DepthWords
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.storage.GpxImporter
import au.opendepth.app.ui.HelmRules
import au.opendepth.app.util.DataSources
import au.opendepth.app.util.DataSources.State
import au.opendepth.app.util.DataSources.Status
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** The 1.6.4 fixes that are plain sums and words. */
class Fix164Test {

    @Test
    fun `zooming out keeps the share of flow lines the old view covers`() {
        assertEquals(0.25, FlowSpread.keepShare(-400.0, -100.0), 1e-12)   // one zoom level out: a quarter of the screen
        assertEquals(1.0, FlowSpread.keepShare(-100.0, -400.0), 0.0)      // in: all stay
        assertEquals(1.0, FlowSpread.keepShare(-100.0, -100.0), 0.0)
        assertEquals(1.0, FlowSpread.keepShare(0.0, -100.0), 0.0)
        assertTrue(FlowSpread.onScreen(0.0, 5.0, 10, 10))
        assertFalse(FlowSpread.onScreen(-0.1, 5.0, 10, 10))
    }

    @Test
    fun `ground the tide never covers is land, not drying`() {
        val f = NavFormat(NavUnits())
        assertEquals("+0.4 m dries", DepthWords.of(0.4, f))
        assertEquals("land, +19.8 m", DepthWords.of(19.8, f))
        assertEquals("14.0 m", DepthWords.of(-14.0, f))
    }

    @Test
    fun `points with no usable position are counted`() {
        val r = GpxImporter.parse("""<gpx><wpt lat="-20.1" lon="149.0"/><wpt lat="-95" lon="149.0"/><wpt lon="149.0"/></gpx>""".byteInputStream())
        assertEquals(1, r.waypoints.size)
        assertEquals(2, r.skipped)
    }

    @Test
    fun `a broken GPX file is explained without the parser's own words`() {
        val message = runCatching { GpxImporter.parse("<gpx><wpt lat=".byteInputStream()) }.exceptionOrNull()?.message
        assertEquals("This GPX file is damaged or incomplete. Export it again and retry.", message)
    }

    @Test
    fun `sideways the cards leave the crosshair clear`() {
        assertEquals(433, HelmRules.cardWidthDp(landscape = true, screenWidthDp = 914, screenHeightDp = 411))
        assertNull(HelmRules.cardWidthDp(landscape = false, screenWidthDp = 411, screenHeightDp = 914))
        assertNull(HelmRules.cardWidthDp(landscape = true, screenWidthDp = 1280, screenHeightDp = 800))
        assertNull(HelmRules.cardWidthDp(landscape = true, screenWidthDp = 568, screenHeightDp = 320))
    }

    private fun source(url: String, tries: Int = 1) = DataSources.Source(DataSources.Group.DEPTHS, "x", "y", "z", url, tries)

    @Test
    fun `a service is working, down or slow to start from its answers`() {
        val asked = AtomicInteger()
        val slow = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            val body = when (path) {
                "/empty" -> ""
                "/second" -> if (asked.incrementAndGet() < 2) "" else "II*"
                else -> "fine"
            }
            if (path == "/gone") throw java.net.UnknownHostException("gone")
            if (path == "/hiccup" && slow.incrementAndGet() < 2) throw java.net.SocketTimeoutException("slow")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (path == "/fault") 503 else 200).message("m")
                .body(body.toResponseBody(null)).build()
        }.build()
        val base = "https://example.com"
        assertEquals(State.WORKING, DataSources.check(source("$base/ok"), http, 1).state)
        assertEquals(Status(State.DOWN, "Its server has a fault (503)"), DataSources.check(source("$base/fault"), http, 1))
        assertEquals(State.DOWN, DataSources.check(source("$base/empty", tries = 2), http, 1).state)
        assertEquals(State.WORKING, DataSources.check(source("$base/second", tries = 3), http, 1).state)
        assertEquals(State.WORKING, DataSources.check(source("$base/hiccup"), http, 1).state)
        assertEquals(State.NO_INTERNET, DataSources.check(source("$base/gone"), http, 1).state)
    }

    @Test
    fun `offline blames no service, one missing address does`() {
        val gone = Status(State.NO_INTERNET)
        assertEquals("No internet: nothing could be checked.", DataSources.summary(listOf(gone, gone)))
        assertEquals("1 of 2 isn't answering. The rest are working.", DataSources.summary(listOf(gone, Status(State.WORKING))))
        assertEquals("All 1 are working.", DataSources.summary(listOf(Status(State.WORKING))))
    }

    @Test
    fun `each source is listed once, over https`() {
        assertEquals(DataSources.ALL.size, DataSources.ALL.map { it.name }.toSet().size)
        assertTrue(DataSources.ALL.all { it.url.startsWith("https://") })
    }
}
