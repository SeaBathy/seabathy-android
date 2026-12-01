package au.opendepth.app.settings

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** One of the person's own map links, kept so it can be used again without typing it. */
data class SavedBasemap(val name: String, val url: String, val attribution: String)

/** The saved map links, newest first, kept in the settings as JSON (so a backup carries them). */
object SavedBasemaps {
    private const val MAX_NAME = 60
    private const val MAX_CREDIT = 160

    fun parse(json: String?): List<SavedBasemap> {
        if (json.isNullOrBlank()) return emptyList()
        val array = runCatching { JsonParser.parseString(json).asJsonArray }.getOrNull() ?: return emptyList()
        return clean(array.mapNotNull { element ->
            runCatching {
                val o = element.asJsonObject
                SavedBasemap(
                    o.get("name")?.asString.orEmpty(),
                    o.get("url")?.asString.orEmpty(),
                    o.get("attribution")?.asString.orEmpty()
                )
            }.getOrNull()
        })
    }

    fun toJson(list: List<SavedBasemap>): String = JsonArray().apply {
        list.forEach { m ->
            add(JsonObject().apply {
                addProperty("name", m.name)
                addProperty("url", m.url)
                addProperty("attribution", m.attribution)
            })
        }
    }.toString()

    /** Only usable links, one entry per link, each with a name. */
    fun clean(list: List<SavedBasemap>): List<SavedBasemap> {
        val seen = HashSet<String>()
        return list.mapNotNull { m ->
            val url = m.url.trim()
            if (XyzTilePresets.validationError(url) != null || !seen.add(url)) return@mapNotNull null
            SavedBasemap(m.name.trim().take(MAX_NAME).ifBlank { defaultName(url) }, url, m.attribution.trim().take(MAX_CREDIT))
        }
    }

    /** [item] first; the same link saved again replaces its old name and credit. */
    fun upsert(list: List<SavedBasemap>, item: SavedBasemap): List<SavedBasemap> =
        clean(listOf(item) + list.filter { it.url != item.url.trim() })

    fun remove(list: List<SavedBasemap>, url: String): List<SavedBasemap> = list.filter { it.url != url }

    /** A name for a link nobody named: its server's name. */
    fun defaultName(url: String): String =
        runCatching { java.net.URI(url.trim().replace("{", "").replace("}", "")).host }.getOrNull()
            ?.removePrefix("www.")
            ?.takeIf { it.isNotBlank() }
            ?: "My map"
}
