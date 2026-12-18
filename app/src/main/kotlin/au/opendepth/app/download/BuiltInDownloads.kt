package au.opendepth.app.download

import au.opendepth.app.model.DataSource
import au.opendepth.app.settings.XyzTilePreset
import au.opendepth.app.settings.XyzTilePresets

/**
 * The built-in satellite pictures the Offline maps screen offers to save straight away, without
 * adding them as a layer first. Made from [XyzTilePresets] each time, never stored, so the list
 * follows the app's updates. Nothing here touches Android, so it is unit tested.
 */
object BuiltInDownloads {

    /** A picture this coarse (about 300 m a pixel at zoom 9) isn't worth saving for the water. */
    private const val LEAST_TOP_ZOOM = 10

    /**
     * The satellite presets that may be saved offline and have the detail to be worth it: EOX,
     * AIMS, DEA and USGS. NASA's daily pictures (zoom 9 at most) and the online-only Copernicus
     * depths are left out.
     */
    fun builtInDownloadable(presets: List<XyzTilePreset> = XyzTilePresets.ALL): List<XyzTilePreset> =
        presets.filter { it.category == XyzTilePreset.Category.SATELLITE && it.offline && it.maxZoom >= LEAST_TOP_ZOOM }

    /** Where [preset] has pictures, for its row: "World" when it doesn't say. */
    fun coverage(preset: XyzTilePreset): String = preset.coverage.ifBlank { "World" }

    /** The download source for [preset], made on the fly: the same area picker and DETAIL as any other. */
    fun sourceFor(preset: XyzTilePreset): DataSource = DataSource(
        id = ID_PREFIX + preset.id,
        name = preset.label,
        urlTemplate = preset.urlTemplate,
        attribution = preset.attribution,
        builtIn = true
    )

    /**
     * The saved sources to list under MAP SOURCES: the built-in one an older version stored (EOX)
     * is left out, since the built-in list above already offers it. A link somebody added
     * themselves always stays, even when it is the same map.
     */
    fun yourSources(saved: List<DataSource>, presets: List<XyzTilePreset> = XyzTilePresets.ALL): List<DataSource> {
        val offered = builtInDownloadable(presets).map { it.urlTemplate }.toSet()
        return saved.filterNot { it.builtIn && it.urlTemplate.trim() in offered }
    }

    const val ID_PREFIX = "preset:"
}
