package au.opendepth.app.util

import android.content.SharedPreferences
import androidx.core.content.edit
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * The time zone the times the app shows are in: the phone's (the default, followed as it
 * changes, so travelling and daylight saving are picked up), UTC, or a zone picked under
 * Settings > Tides and sea conditions. Only what is shown follows it: times kept or written
 * out (GPX, tracks, photos, saved tides) stay as they are. The zones come with the phone
 * (the IANA time zone database); nothing is downloaded. Pure Kotlin apart from the saved
 * choice; unit-tested.
 */
object DisplayTime {

    /** The saved choice, in the main preferences (so it goes into backups). */
    const val KEY = "display_time_zone"

    /** Follow the phone. */
    const val PHONE = ""

    const val UTC = "UTC"

    /** An IANA zone id, [UTC], or [PHONE]; read again on every call, so a change shows at once. */
    @Volatile
    var chosen: String = PHONE

    /** The last zone id parsed, and its zone (null: not a zone). */
    @Volatile
    private var parsed: Pair<String, ZoneId?> = PHONE to null

    /** The zone times are shown in; the phone's when following it, or when [chosen] isn't a zone. */
    val zoneId: ZoneId get() = zoneOf(chosen)

    val timeZone: TimeZone
        get() = if (chosen.isEmpty()) TimeZone.getDefault() else TimeZone.getTimeZone(zoneId)

    /** True when times read as the phone's clock: following it, or a zone that keeps the same time. */
    val followsPhone: Boolean
        get() {
            if (chosen.isEmpty()) return true
            val zone = zoneId
            val phone = ZoneId.systemDefault()
            return zone.id == phone.id || zone.rules == phone.rules
        }

    fun load(prefs: SharedPreferences) {
        chosen = prefs.getString(KEY, PHONE).orEmpty()
    }

    fun set(prefs: SharedPreferences, id: String) {
        chosen = id
        prefs.edit { if (id.isEmpty()) remove(KEY) else putString(KEY, id) }
    }

    /** [id] as a zone: the phone's for [PHONE] or anything that isn't a zone. */
    fun zoneOf(id: String): ZoneId {
        if (id.isEmpty()) return ZoneId.systemDefault()
        val last = parsed
        val zone = if (last.first == id) last.second else runCatching { ZoneId.of(id) }.getOrNull().also { parsed = id to it }
        return zone ?: ZoneId.systemDefault()
    }

    fun isZone(id: String): Boolean = id.isNotEmpty() && runCatching { ZoneId.of(id) }.isSuccess

    private val formatters = ConcurrentHashMap<String, DateTimeFormatter>()

    /** [millis] written with [pattern] in the zone shown. */
    fun format(pattern: String, millis: Long, locale: Locale = Locale.US): String = format(pattern, millis, zoneId, locale)

    fun format(pattern: String, millis: Long, zone: ZoneId, locale: Locale): String {
        val key = pattern + '|' + zone.id + '|' + locale.toLanguageTag()
        // A handful of patterns: kept, but never grown without end by zone after zone.
        if (formatters.size > MAX_FORMATTERS) formatters.clear()
        val formatter = formatters.getOrPut(key) { DateTimeFormatter.ofPattern(pattern, locale).withZone(zone) }
        return formatter.format(Instant.ofEpochMilli(millis))
    }

    /** [format], with the zone after it ("14:05 UTC") when times aren't the phone's: for a time shown on its own. */
    fun formatTagged(pattern: String, millis: Long, locale: Locale = Locale.US): String =
        format(pattern, millis, locale) + (tag(millis)?.let { " $it" }.orEmpty())

    /** Midnight [offsetDays] days from [millis]'s day, in the zone shown: a day is 23 or 25 hours when clocks change. */
    fun startOfDay(millis: Long, offsetDays: Int = 0): Long = startOfDay(millis, offsetDays, zoneId)

    fun startOfDay(millis: Long, offsetDays: Int, zone: ZoneId): Long =
        Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().plusDays(offsetDays.toLong())
            .atStartOfDay(zone).toInstant().toEpochMilli()

    /** "UTC" or "UTC+10" after a time shown, at [atMillis]; null when times are the phone's. */
    fun tag(atMillis: Long = System.currentTimeMillis()): String? = if (followsPhone) null else offsetText(zoneId, atMillis)

    /** "Times in UTC+10 (Australia/Brisbane)", or "Times in UTC"; null when times are the phone's. */
    fun header(atMillis: Long = System.currentTimeMillis()): String? {
        if (followsPhone) return null
        val offset = offsetText(zoneId, atMillis)
        return if (chosen == UTC) "Times in UTC" else "Times in $offset (${readable(zoneId.id)})"
    }

    /** "UTC", "UTC+10", "UTC+5:30", "UTC-3:30": [zone]'s offset at [atMillis]. */
    fun offsetText(zone: ZoneId, atMillis: Long): String = offsetText(zone.rules.getOffset(Instant.ofEpochMilli(atMillis)).totalSeconds)

    /** "UTC+5:30" for an offset of [seconds] east of UTC. */
    fun offsetText(seconds: Int): String {
        if (seconds == 0) return "UTC"
        val sign = if (seconds < 0) "-" else "+"
        val hours = abs(seconds) / 3600
        val minutes = abs(seconds) % 3600 / 60
        return if (minutes == 0) "UTC$sign$hours" else String.format(Locale.US, "UTC%s%d:%02d", sign, hours, minutes)
    }

    /** A zone id to read: "Australia/Lord Howe". */
    fun readable(id: String): String = id.replace('_', ' ')

    /** What Settings says for [id]: "This phone's (Australia/Sydney, UTC+11)", "UTC", "Australia/Perth (UTC+8)". */
    fun choiceLabel(id: String = chosen, atMillis: Long = System.currentTimeMillis()): String {
        if (id == UTC) return "UTC"
        if (!isZone(id)) {
            val phone = ZoneId.systemDefault()
            return "This phone's (${readable(phone.id)}, ${offsetText(phone, atMillis)})"
        }
        val zone = zoneOf(id)
        return "${readable(zone.id)} (${offsetText(zone, atMillis)})"
    }

    /** The regions zones are picked from (the first part of their ids), and their names. */
    val REGIONS: List<Pair<String, String>> = listOf(
        "Australia" to "Australia",
        "Pacific" to "Pacific",
        "Asia" to "Asia",
        "Indian" to "Indian Ocean",
        "America" to "America",
        "Europe" to "Europe",
        "Africa" to "Africa",
        "Atlantic" to "Atlantic",
        "Antarctica" to "Antarctica"
    )

    /** A zone to pick: its id, and "Lord Howe · UTC+11". */
    data class ZoneChoice(val id: String, val label: String)

    /**
     * The zones in [region] (one of [REGIONS]), by name, each with its offset at [atMillis].
     * Old names kept only as links to a city's zone are left out when that city is there:
     * capital-letter aliases (Australia/NSW, Australia/ACT) and the names in [OLD_NAMES]
     * (Australia/Queensland, Asia/Calcutta).
     */
    fun zonesIn(
        region: String,
        atMillis: Long = System.currentTimeMillis(),
        ids: Set<String> = ZoneId.getAvailableZoneIds()
    ): List<ZoneChoice> =
        ids.asSequence()
            .filter { it.startsWith("$region/") }
            .filterNot { id -> id.substringAfter('/').let { rest -> rest.length <= 4 && rest.all { it.isUpperCase() } } }
            .filterNot { id -> OLD_NAMES[id]?.let { it in ids } == true }
            .mapNotNull { id ->
                // The phone's own zone list: quick for a hundred zones at once. An id it doesn't know comes back as GMT.
                val zone = TimeZone.getTimeZone(id).takeIf { it.id == id } ?: return@mapNotNull null
                ZoneChoice(id, "${placeName(id)} · ${offsetText(zone.getOffset(atMillis) / 1000)}")
            }
            .sortedBy { it.label }
            .toList()

    /** "Lord Howe" for Australia/Lord_Howe, "Buenos Aires (Argentina)" for America/Argentina/Buenos_Aires. */
    fun placeName(id: String): String {
        val parts = id.split('/').drop(1).map(::readable)
        return when (parts.size) {
            0 -> readable(id)
            1 -> parts[0]
            else -> "${parts.last()} (${parts.dropLast(1).joinToString(", ")})"
        }
    }

    private const val MAX_FORMATTERS = 64

    /**
     * Old zone names the time zone database keeps only as links (its "backward" list), each with
     * the zone it stands for. Left out of the lists when that zone is on the phone; a phone too
     * old to know the new name keeps the old one.
     */
    val OLD_NAMES: Map<String, String> = mapOf(
        "Australia/Canberra" to "Australia/Sydney",
        "Australia/North" to "Australia/Darwin",
        "Australia/Queensland" to "Australia/Brisbane",
        "Australia/South" to "Australia/Adelaide",
        "Australia/Tasmania" to "Australia/Hobart",
        "Australia/Victoria" to "Australia/Melbourne",
        "Australia/West" to "Australia/Perth",
        "Australia/Yancowinna" to "Australia/Broken_Hill",
        "Pacific/Enderbury" to "Pacific/Kanton",
        "Pacific/Johnston" to "Pacific/Honolulu",
        "Pacific/Ponape" to "Pacific/Pohnpei",
        "Pacific/Samoa" to "Pacific/Pago_Pago",
        "Pacific/Truk" to "Pacific/Chuuk",
        "Pacific/Yap" to "Pacific/Chuuk",
        "Asia/Ashkhabad" to "Asia/Ashgabat",
        "Asia/Calcutta" to "Asia/Kolkata",
        "Asia/Chongqing" to "Asia/Shanghai",
        "Asia/Chungking" to "Asia/Shanghai",
        "Asia/Dacca" to "Asia/Dhaka",
        "Asia/Harbin" to "Asia/Shanghai",
        "Asia/Istanbul" to "Europe/Istanbul",
        "Asia/Kashgar" to "Asia/Urumqi",
        "Asia/Katmandu" to "Asia/Kathmandu",
        "Asia/Macao" to "Asia/Macau",
        "Asia/Rangoon" to "Asia/Yangon",
        "Asia/Saigon" to "Asia/Ho_Chi_Minh",
        "Asia/Tel_Aviv" to "Asia/Jerusalem",
        "Asia/Thimbu" to "Asia/Thimphu",
        "Asia/Ujung_Pandang" to "Asia/Makassar",
        "Asia/Ulan_Bator" to "Asia/Ulaanbaatar",
        "America/Argentina/ComodRivadavia" to "America/Argentina/Catamarca",
        "America/Atka" to "America/Adak",
        "America/Buenos_Aires" to "America/Argentina/Buenos_Aires",
        "America/Catamarca" to "America/Argentina/Catamarca",
        "America/Cordoba" to "America/Argentina/Cordoba",
        "America/Ensenada" to "America/Tijuana",
        "America/Fort_Wayne" to "America/Indiana/Indianapolis",
        "America/Godthab" to "America/Nuuk",
        "America/Indianapolis" to "America/Indiana/Indianapolis",
        "America/Jujuy" to "America/Argentina/Jujuy",
        "America/Knox_IN" to "America/Indiana/Knox",
        "America/Louisville" to "America/Kentucky/Louisville",
        "America/Mendoza" to "America/Argentina/Mendoza",
        "America/Montreal" to "America/Toronto",
        "America/Porto_Acre" to "America/Rio_Branco",
        "America/Rosario" to "America/Argentina/Cordoba",
        "America/Santa_Isabel" to "America/Tijuana",
        "America/Shiprock" to "America/Denver",
        "America/Virgin" to "America/St_Thomas",
        "Atlantic/Faeroe" to "Atlantic/Faroe",
        "Atlantic/Jan_Mayen" to "Europe/Oslo",
        "Africa/Asmera" to "Africa/Asmara",
        "Africa/Timbuktu" to "Africa/Bamako",
        "Europe/Belfast" to "Europe/London",
        "Europe/Kiev" to "Europe/Kyiv",
        "Europe/Tiraspol" to "Europe/Chisinau",
        "Antarctica/South_Pole" to "Antarctica/McMurdo"
    )
}
