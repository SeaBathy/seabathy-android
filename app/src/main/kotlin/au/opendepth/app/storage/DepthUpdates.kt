package au.opendepth.app.storage

import android.content.Context
import androidx.core.content.edit
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.util.NetworkGate
import com.seabathy.bathypicker.core.Catalog
import com.seabathy.bathypicker.core.Http
import com.seabathy.bathypicker.core.Surveys
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Whether there are newer depths for the areas of Australia already downloaded.
 *
 * About once a day, with internet, the app fetches its list of surveys (the same file it is built
 * with, from the app's public code page) and asks IMAS when its composite was last changed. What
 * is compared with what happens here on the phone: neither server is told which areas are saved.
 * It only says there is something newer; nothing is downloaded until the person asks.
 */
object DepthUpdates {
    private const val TAG = "DepthUpdates"

    private const val LIST_URL =
        "https://raw.githubusercontent.com/SeaBathy/seabathy-android/main/app/src/main/assets/bathypicker/extra_surveys.json"
    private const val EVERY_MS = 24 * 60 * 60_000L
    /** After a check that didn't get through. */
    private const val RETRY_MS = 60 * 60_000L
    private const val MAX_LIST_BYTES = 8_000_000

    private const val KEY_ON = "depth_updates_on"
    private const val KEY_NEXT = "depth_updates_next"
    private const val KEY_ETAG = "depth_updates_etag"
    private const val KEY_IMAS = "depth_updates_imas_"

    /** The composite's files for the shelf, 0 to 200 m: deeper ones changing says nothing about a fishing ground. */
    private val IMAS_ZONES = listOf("shallow", "mesophotic", "rariphotic")

    private fun prefs(context: Context) = context.getSharedPreferences("od", Context.MODE_PRIVATE)

    fun isOn(context: Context): Boolean = prefs(context).getBoolean(KEY_ON, true)

    fun setOn(context: Context, on: Boolean) = prefs(context).edit { putBoolean(KEY_ON, on) }

    // What a saved file was made from ------------------------------------------------------------

    /**
     * A depths file on the phone: its [area], the day it was made, the day of the survey list it
     * was made from (null before 1.6.6, which didn't write it) and its sources file's text.
     */
    data class Made(val area: SeabedDownload.Area, val day: String, val listDay: String?, val sources: String)

    private val NAME = Regex(
        """High detail (\d+\.\d{3})([SN]) (\d+\.\d{3})([EW]) \((\d+\.\d{3})° x (\d+\.\d{3})°\)(?: \d{4}-\d\d-\d\d(?: \d+)?)?\.tif"""
    )
    private val MADE_ON = Regex("""^Made with .* on (\d{4}-\d\d-\d\d)\.""", RegexOption.MULTILINE)
    private val LIST_DAY = Regex("""^${HighDetailDepths.LIST_LINE}(\d{4}-\d\d-\d\d)$""", RegexOption.MULTILINE)

    /** The area a high-detail file covers, from its name ([HighDetailDepths.fileName]), or null for any other file. */
    fun areaOf(fileName: String): SeabedDownload.Area? {
        val m = NAME.matchEntire(fileName)?.groupValues ?: return null
        val lat = m[1].toDouble() * if (m[2] == "S") -1 else 1
        val lng = m[3].toDouble() * if (m[4] == "W") -1 else 1
        val dLat = m[5].toDouble() / 2
        val dLng = m[6].toDouble() / 2
        if (dLat <= 0 || dLng <= 0) return null
        return SeabedDownload.Area(lat - dLat, lng - dLng, lat + dLat, lng + dLng, trimmed = false)
    }

    /** Null when it isn't a high-detail file of Australian waters. Reads its sources file: off the main thread. */
    fun made(file: File): Made? {
        val area = areaOf(file.name)?.takeIf(HighDetailDepths::australian) ?: return null
        val sources = runCatching { File(file.path + AppOwnedArtifacts.SOURCES_SUFFIX).readText() }.getOrDefault("")
        val day = MADE_ON.find(sources)?.groupValues?.get(1) ?: SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(file.lastModified()))
        return Made(area, day, LIST_DAY.find(sources)?.groupValues?.get(1), sources)
    }

    // Comparing ----------------------------------------------------------------------------------

    /** What is newer for a saved area: surveys added to the list since, or else the day IMAS's composite changed. */
    data class Newer(val surveys: List<String>, val imasDay: String?) {
        /** The line on the layer's card. */
        val line: String
            get() = if (surveys.isNotEmpty()) {
                "Newer depths: ${surveys.first()}" + if (surveys.size > 1) " and ${surveys.size - 1} more" else ""
            } else {
                "IMAS updated its depths on $imasDay. This area may have changed."
            }
    }

    /** [imasDay]: when IMAS's composite last changed (yyyy-mm-dd), or null when that isn't known. */
    fun newer(made: Made, list: Surveys?, imasDay: String?): Newer? {
        val a = made.area
        val surveys = list?.newer(doubleArrayOf(a.west, a.south, a.east, a.north), made.listDay ?: made.day, made.listDay == null, made.sources)
            .orEmpty().map { it.name }.distinct()
        // Only a file made from the composite can be behind it.
        val imas = imasDay?.takeIf { it > made.day && made.sources.contains(Catalog.CITATION) }
        return if (surveys.isEmpty() && imas == null) null else Newer(surveys, imas)
    }

    /** What is newer for each of [files], by path. Uses only what is on the phone; off the main thread. */
    fun find(context: Context, files: List<File>): Map<String, Newer> {
        val made = files.mapNotNull { f -> made(f)?.let { f.path to it } }
        if (made.isEmpty()) return emptyMap()
        val list = HighDetailDepths.extras(context)
        val imasDay = IMAS_ZONES.mapNotNull { prefs(context).getString(KEY_IMAS + it, null)?.substringBefore('|') }.maxOrNull()
        return made.mapNotNull { (path, m) -> newer(m, list, imasDay)?.let { path to it } }.toMap()
    }

    // Asking the servers ------------------------------------------------------------------------

    fun isDue(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val next = prefs(context).getLong(KEY_NEXT, 0L)
        // Further ahead than a check ever sets it: the phone's clock was moved back.
        return now >= next || next - now > EVERY_MS
    }

    /** Fetches the list and IMAS's dates. Never throws: what doesn't answer is asked again in an hour. Off the main thread. */
    fun refresh(context: Context) {
        val list = runCatching { refreshList(context) }
        val imas = runCatching { IMAS_ZONES.forEach { refreshImas(context, it) } }
        val failed = listOfNotNull(list.exceptionOrNull(), imas.exceptionOrNull())
        failed.forEach { DiagnosticLog.log(TAG, "check: ${it.javaClass.simpleName} ${it.message}") }
        prefs(context).edit { putLong(KEY_NEXT, System.currentTimeMillis() + if (failed.isEmpty()) EVERY_MS else RETRY_MS) }
    }

    private fun refreshList(context: Context) = open(LIST_URL) { con ->
        val saved = HighDetailDepths.savedExtras(context)
        if (saved.exists()) prefs(context).getString(KEY_ETAG, null)?.let { con.setRequestProperty("If-None-Match", it) }
        when (con.responseCode) {
            HttpURLConnection.HTTP_NOT_MODIFIED -> Unit
            HttpURLConnection.HTTP_OK -> {
                val bytes = con.inputStream.use { it.readBytes() }
                val text = bytes.decodeToString()
                if (bytes.size > MAX_LIST_BYTES || Surveys.parse(text, "online") == null) throw java.io.IOException("the list can't be read")
                val part = File(saved.path + ".part")
                part.writeText(text)
                if (!part.renameTo(saved)) throw java.io.IOException("the list can't be saved")
                prefs(context).edit { putString(KEY_ETAG, con.getHeaderField("ETag")) }
                HighDetailDepths.listsChanged()
            }
            else -> throw java.io.IOException("HTTP ${con.responseCode} for the list")
        }
    }

    /**
     * When a file of the composite last changed. A new date on a file of the same size is IMAS
     * moving it, not new depths, so the day first seen is kept.
     */
    private fun refreshImas(context: Context, zone: String) = open(Catalog.BASE_URL + Catalog.zone(zone).file) { con ->
        con.requestMethod = "HEAD"
        if (con.responseCode != HttpURLConnection.HTTP_OK) throw java.io.IOException("HTTP ${con.responseCode} from IMAS")
        val changed = con.lastModified
        val size = con.contentLengthLong
        if (changed <= 0 || size <= 0) return@open
        val before = prefs(context).getString(KEY_IMAS + zone, null)
        if (before?.substringAfter('|') == size.toString()) return@open
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(changed))
        prefs(context).edit { putString(KEY_IMAS + zone, "$day|$size") }
    }

    private fun <T> open(url: String, body: (HttpURLConnection) -> T): T {
        NetworkGate.check(url)
        val con = URL(url).openConnection() as HttpURLConnection
        con.connectTimeout = 15_000
        con.readTimeout = 30_000
        con.setRequestProperty("User-Agent", Http.userAgent)
        try {
            return body(con)
        } finally {
            con.disconnect()
        }
    }
}
