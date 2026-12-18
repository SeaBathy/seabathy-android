package au.opendepth.app.util

import android.content.SharedPreferences
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

class NetworkGateTest {
    private var now = 1_800_000_000_000L
    private val hour = 3_600_000L

    @Before
    fun fixedClock() {
        NetworkGate.clock = { now }
        NetworkGate.untilMillis = 0L
    }

    @After
    fun restore() {
        NetworkGate.untilMillis = 0L
        NetworkGate.clock = { System.currentTimeMillis() }
    }

    /** A client with the gate whose DNS fails the test if it is ever asked: no lookup, no connection. */
    private fun client(lookups: MutableList<String>) = OkHttpClient.Builder()
        .addInterceptor(NetworkGate.interceptor)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                lookups += hostname
                if (NetworkGate.isLocal(hostname)) return listOf(InetAddress.getLoopbackAddress())
                throw UnknownHostException("looked up $hostname")
            }
        })
        .connectTimeout(5, TimeUnit.SECONDS)
        .build()

    @Test
    fun `a remote request is refused without looking up or connecting`() {
        val prefs = MemoryPrefs()
        NetworkGate.turnOn(prefs)
        assertTrue(NetworkGate.offlineTest)
        val lookups = mutableListOf<String>()
        try {
            client(lookups).newCall(Request.Builder().url("https://tiles.example.invalid/1/2/3.png").build()).execute().close()
            fail("the request went out")
        } catch (e: NetworkGate.OfflineTestException) {
            // What a phone with no signal says, so callers treat it as no internet.
            assertTrue(e is UnknownHostException)
            assertTrue(e.message!!.startsWith("Offline test is on"))
        }
        assertTrue(lookups.toString(), lookups.isEmpty())
    }

    @Test
    fun `the loopback tile server still answers, and everything goes out when the test is off`() {
        // A one-answer tile server on this machine, as the app's own serves saved layers.
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val answer = Thread {
            runCatching {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    while (reader.readLine()?.isNotEmpty() == true) Unit
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\ntile".toByteArray())
                        flush()
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        try {
            val url = "http://127.0.0.1:${server.localPort}/t/1/2/3"
            val lookups = mutableListOf<String>()
            NetworkGate.turnOn(MemoryPrefs())
            client(lookups).newCall(Request.Builder().url(url).build()).execute().use { r ->
                assertEquals(200, r.code)
                assertEquals("tile", r.body!!.string())
            }
            NetworkGate.check(url)
            NetworkGate.turnOff(MemoryPrefs())
            assertFalse(NetworkGate.offlineTest)
            // Off: a remote host is asked for as usual (here the fake DNS answers no such host).
            try {
                client(lookups).newCall(Request.Builder().url("https://tiles.example.invalid/x").build()).execute().close()
                fail("expected the fake DNS to refuse")
            } catch (e: UnknownHostException) {
                assertFalse(e is NetworkGate.OfflineTestException)
            }
            assertEquals(listOf("tiles.example.invalid"), lookups.filterNot { NetworkGate.isLocal(it) })
        } finally {
            server.close()
            answer.join(2_000)
        }
    }

    @Test
    fun `check throws for remote addresses only while the test is on`() {
        NetworkGate.check("https://example.invalid/data.json")
        NetworkGate.turnOn(MemoryPrefs())
        try {
            NetworkGate.check("https://example.invalid/data.json")
            fail("not refused")
        } catch (e: NetworkGate.OfflineTestException) {
            assertTrue(e.message!!.contains("example.invalid"))
        }
        NetworkGate.check("http://localhost:8080/x")
        NetworkGate.check("http://127.0.0.1:41234/x")
        NetworkGate.check("http://[::1]:41234/x")
        NetworkGate.check("file:///data/user/0/app/files/box.tif")
    }

    @Test
    fun `only this phone counts as local`() {
        assertTrue(NetworkGate.isLocal("127.0.0.1"))
        assertTrue(NetworkGate.isLocal("localhost"))
        assertTrue(NetworkGate.isLocal("::1"))
        assertTrue(NetworkGate.isLocal("[::1]"))
        assertFalse(NetworkGate.isLocal("10.0.2.2"))
        assertFalse(NetworkGate.isLocal("127.example.com.au"))
        assertFalse(NetworkGate.isLocal("tiles.example.com"))
    }

    @Test
    fun `the test ends by itself after 12 hours`() {
        val prefs = MemoryPrefs()
        val until = NetworkGate.turnOn(prefs)
        assertEquals(now + 12 * hour, until)
        assertEquals(until, prefs.getLong(NetworkGate.KEY_UNTIL, 0L))
        now += 11 * hour
        assertTrue(NetworkGate.offlineTest)
        now += hour
        assertFalse(NetworkGate.offlineTest)
    }

    @Test
    fun `at start a running test comes back and an ended one is cleared`() {
        val prefs = MemoryPrefs()
        prefs.edit().putLong(NetworkGate.KEY_UNTIL, now + 2 * hour).apply()
        NetworkGate.load(prefs)
        assertTrue(NetworkGate.offlineTest)

        prefs.edit().putLong(NetworkGate.KEY_UNTIL, now - 1).apply()
        NetworkGate.load(prefs)
        assertFalse(NetworkGate.offlineTest)
        assertFalse(prefs.contains(NetworkGate.KEY_UNTIL))

        // An end further off than 12 hours (the clock was moved back) isn't trusted.
        prefs.edit().putLong(NetworkGate.KEY_UNTIL, now + 13 * hour).apply()
        NetworkGate.load(prefs)
        assertFalse(NetworkGate.offlineTest)
        assertFalse(prefs.contains(NetworkGate.KEY_UNTIL))
    }

    @Test
    fun `active until`() {
        assertEquals(0L, NetworkGate.activeUntil(0L, now))
        assertEquals(0L, NetworkGate.activeUntil(now, now))
        assertEquals(now + hour, NetworkGate.activeUntil(now + hour, now))
        assertEquals(now + 12 * hour, NetworkGate.activeUntil(now + 12 * hour, now))
        assertEquals(0L, NetworkGate.activeUntil(now + 12 * hour + 1, now))
    }

    @Test
    fun `turning off clears the saved end`() {
        val prefs = MemoryPrefs()
        NetworkGate.turnOn(prefs)
        NetworkGate.turnOff(prefs)
        assertFalse(NetworkGate.offlineTest)
        assertFalse(prefs.contains(NetworkGate.KEY_UNTIL))
    }

    private class MemoryPrefs : SharedPreferences {
        val map = LinkedHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
        override fun getString(key: String, defValue: String?) = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String, defValue: Int) = map[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long) = map[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float) = map[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean) = map[key] as? Boolean ?: defValue
        override fun contains(key: String) = key in map
        override fun edit(): SharedPreferences.Editor = Editor()
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        inner class Editor : SharedPreferences.Editor {
            private val puts = LinkedHashMap<String, Any?>()
            private val removes = mutableSetOf<String>()
            private var clear = false
            override fun putString(k: String, v: String?) = apply { puts[k] = v }
            override fun putStringSet(k: String, v: MutableSet<String>?) = apply { puts[k] = v?.toSet() }
            override fun putInt(k: String, v: Int) = apply { puts[k] = v }
            override fun putLong(k: String, v: Long) = apply { puts[k] = v }
            override fun putFloat(k: String, v: Float) = apply { puts[k] = v }
            override fun putBoolean(k: String, v: Boolean) = apply { puts[k] = v }
            override fun remove(k: String) = apply { removes += k }
            override fun clear() = apply { clear = true }
            override fun commit(): Boolean {
                if (clear) map.clear()
                removes.forEach { map.remove(it) }
                map.putAll(puts)
                return true
            }
            override fun apply() { commit() }
        }
    }
}
