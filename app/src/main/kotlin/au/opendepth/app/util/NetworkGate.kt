package au.opendepth.app.util

import android.content.SharedPreferences
import androidx.core.content.edit
import au.opendepth.app.diagnostics.DiagnosticLog
import okhttp3.CacheControl
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

/**
 * The offline test's one gate: while it is on, nothing leaves the phone. Every OkHttp client
 * the app builds adds [interceptor], and every HttpURLConnection is preceded by [check]; MapLibre's
 * own requests go through [mapLibreClient]. The loopback tile server (127.0.0.1) still answers,
 * so saved layers draw as they do at sea.
 *
 * A refusal is an [UnknownHostException], the error a phone with no signal gives, so every
 * caller (and MapLibre, which retries those when the connection comes back) treats it as no
 * internet. A client with its own HTTP cache still gets what the cache holds, as at sea.
 *
 * The state is a time ([untilMillis]): the test turns itself off after [MAX_MS] (12 hours),
 * in the download service and the alert job too, as they read it in this process.
 */
object NetworkGate {
    private const val TAG = "OfflineTest"

    /** When the offline test ends (millis), in the app's settings; absent when it's off. Not backed up. */
    const val KEY_UNTIL = "offline_test_until"

    /** The longest the test stays on: it ends by itself after this. */
    const val MAX_MS = 12 * 60 * 60_000L

    /** A refused log line for a host is written at most this often. */
    private const val LOG_EVERY_MS = 60_000L

    /** When the test ends (millis since 1970), or 0 when it is off. */
    @Volatile
    var untilMillis: Long = 0L
        internal set

    /** The clock, replaced in tests. */
    @Volatile
    internal var clock: () -> Long = { System.currentTimeMillis() }

    /** True while the offline test is on: no request leaves the phone. */
    @JvmStatic
    val offlineTest: Boolean get() = untilMillis > clock()

    /**
     * Thrown in place of a request while the test is on: what a phone with no signal says. The
     * message is the host, as an [UnknownHostException]'s is, since callers put it in their own
     * words ("Can't reach <host>. Check the phone's internet connection.").
     */
    class OfflineTestException(host: String?) : UnknownHostException(host ?: "the internet (offline test)")

    private val lastLogged = ConcurrentHashMap<String, Long>()

    /**
     * Refuses requests to anywhere but this phone while the test is on. A request is first put
     * to the client's cache (only-if-cached), so a client with a cache answers from it; with
     * nothing cached (or no cache) the request fails as with no signal, before any lookup.
     */
    val interceptor: Interceptor = Interceptor { chain ->
        val request = chain.request()
        val host = request.url.host
        if (!offlineTest || isLocal(host)) return@Interceptor chain.proceed(request)
        val cached = chain.proceed(request.newBuilder().cacheControl(CacheControl.FORCE_CACHE).build())
        // OkHttp answers 504 itself when only-if-cached finds nothing: no request was made.
        if (cached.code != UNSATISFIABLE) return@Interceptor cached
        cached.close()
        refused(host)
        throw OfflineTestException(host)
    }

    /** For HttpURLConnection callers: throws [OfflineTestException] for [url] while the test is on (before opening it). */
    @JvmStatic
    @Throws(OfflineTestException::class)
    fun check(url: String) {
        if (!offlineTest) return
        val host = runCatching { URI(url).host }.getOrNull()
        if (url.startsWith("file:") || (host != null && isLocal(host))) return
        refused(host ?: "?")
        throw OfflineTestException(host)
    }

    /** This phone: the loopback tile server and nothing else. */
    @JvmStatic
    fun isLocal(host: String): Boolean {
        val h = host.trim().removePrefix("[").removeSuffix("]").lowercase()
        return h == "localhost" || h == "::1" || h == "0:0:0:0:0:0:0:1" || LOOPBACK_V4.matches(h)
    }

    /** MapLibre's client: as MapLibre builds its own (20 requests a host at once), plus the gate. */
    fun mapLibreClient(): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(interceptor)
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = 20 })
        .build()

    // State -------------------------------------------------------------------------------

    /**
     * The end of a test saved as [stored], or 0 when it is off: it has ended by [now], or it
     * ends further ahead than [MAX_MS] (the clock was moved back, or a bad value).
     */
    fun activeUntil(stored: Long, now: Long): Long = if (stored > now && stored - now <= MAX_MS) stored else 0L

    /** At start: puts the saved test back if it hasn't ended, else clears it. */
    fun load(prefs: SharedPreferences) {
        val stored = runCatching { prefs.getLong(KEY_UNTIL, 0L) }.getOrDefault(0L)
        val until = activeUntil(stored, clock())
        if (until == 0L && prefs.contains(KEY_UNTIL)) prefs.edit { remove(KEY_UNTIL) }
        untilMillis = until
        if (until != 0L) DiagnosticLog.log(TAG, "offline test still on from before")
    }

    /** Turns the test on for [MAX_MS] and returns when it ends. */
    fun turnOn(prefs: SharedPreferences): Long {
        val until = clock() + MAX_MS
        prefs.edit { putLong(KEY_UNTIL, until) }
        untilMillis = until
        lastLogged.clear()
        DiagnosticLog.log(TAG, "offline test on: no internet used")
        return until
    }

    fun turnOff(prefs: SharedPreferences) {
        prefs.edit { remove(KEY_UNTIL) }
        untilMillis = 0L
        DiagnosticLog.log(TAG, "offline test off")
    }

    /** One line a minute for each host refused, so the log shows what would have gone out. */
    private fun refused(host: String) {
        val now = clock()
        val last = lastLogged[host]
        if (last != null && now - last < LOG_EVERY_MS) return
        lastLogged[host] = now
        DiagnosticLog.log(TAG, "refused: $host (offline test)")
    }

    private const val UNSATISFIABLE = 504
    private val LOOPBACK_V4 = Regex("""127(\.\d{1,3}){3}""")
}
