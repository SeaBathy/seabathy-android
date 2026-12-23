package au.opendepth.app.ui

import android.content.Context
import au.opendepth.app.conditions.ColourChoice
import au.opendepth.app.conditions.HourlySeaTemp
import au.opendepth.app.conditions.PointSeries
import au.opendepth.app.conditions.SatelliteCredits
import au.opendepth.app.conditions.SatelliteGrid
import au.opendepth.app.map.DetailMap
import au.opendepth.app.map.FishingInfo
import au.opendepth.app.map.MarineZonesController
import au.opendepth.app.map.NavMarksController
import au.opendepth.app.model.LayerKind
import au.opendepth.app.model.MapCredits
import au.opendepth.app.model.OverlayLayer
import au.opendepth.app.settings.XyzTilePreset
import au.opendepth.app.settings.XyzTilePresets

/**
 * "About this layer": what a layer shows, where it comes from, how fresh it is and what to keep
 * in mind, in a few plain lines. [credit] is the credit the layer carries on the chart (the same
 * constant the chart's credit line uses), so the two never differ.
 */
data class Explainer(
    val title: String,
    val what: String,
    val source: String,
    val fresh: String,
    val limits: String,
    val credit: String,
    /** "Not for navigation" under the credit: for everything about depths, marks, zones and the sea. */
    val notForNavigation: Boolean = true
)

/**
 * The explainers for every layer the app can show: each sea conditions map, each built-in online
 * map, each Australian layer, the detail map, catches and the layers in the Layers drawer. Pure
 * text, unit-tested; [show] puts one on an [InfoCard].
 */
object LayerExplainers {

    private const val OFFLINE_SAVED = "Saved on this phone with the area: works with no signal until you update it."
    private const val GUIDE_ONLY = "A guide only: it can be wrong, missing or out of date."
    private const val MODEL_NEAR_SHORE = "Worked out by models about 8 km apart: near the shore, round headlands and in " +
        "narrow channels the real sea can be quite different."
    private const val CLOUD_GAPS = "Cloud hides the sea from the satellite, so some days have gaps."
    private const val MUR_CREDIT = SatelliteCredits.MUR_SST
    private const val SEA_LEVEL_CREDIT = "Data courtesy of NOAA; Sentinel data courtesy of Copernicus Program; Generated using AVISO+ products"
    private const val HYCOM_CREDIT = "HYCOM Consortium (ESPC-D-V02 ocean model)"
    private const val SALINITY_CREDIT = "Salinity: NOAA CoastWatch (SMAP, SMOS)"

    // Sea conditions -------------------------------------------------------------------------

    /**
     * The explainer for a sea conditions map; null for [ColourChoice.NONE], which shows nothing.
     * With the area's saved [picture] for the map, a satellite map whose maker can change (sea
     * temperature and its breaks, chlorophyll, water clarity: each has backups) is credited to the
     * one that made it, as the chart's credit line is ([SatelliteCredits.of]).
     */
    fun forColour(choice: ColourChoice, picture: SatelliteGrid? = null): Explainer? {
        val e = forColourPlain(choice) ?: return null
        val p = picture?.takeIf { it.kind == choice.satellite } ?: return e
        return when (choice) {
            ColourChoice.SEA_TEMP_SATELLITE, ColourChoice.SEA_TEMP_BREAKS, ColourChoice.CHLOROPHYLL, ColourChoice.WATER_CLARITY ->
                e.copy(credit = SatelliteCredits.ofPicture(p))
            else -> e
        }
    }

    private fun forColourPlain(choice: ColourChoice): Explainer? = when (choice) {
        ColourChoice.NONE -> null
        ColourChoice.CURRENT -> forecast(
            choice.label,
            "How fast the surface water moves, by colour, with lines or arrows showing where it goes.",
            "Tidal flow is included, but only as the model sees it: in bays, passages and narrow channels the real " +
                "stream can be much stronger. Check the tide too."
        )
        ColourChoice.WAVES -> forecast(
            choice.label,
            "The height of the waves, wind waves and swell together, by colour.",
            "A wave height is an average of the bigger waves: single waves can be about twice as high."
        )
        ColourChoice.SWELL -> forecast(
            choice.label,
            "The height of the swell alone: waves made by wind far away, by colour, with where it comes from.",
            "Swell wraps round headlands and builds on shallow bars more than the model shows."
        )
        ColourChoice.WIND -> forecast(
            choice.label,
            "Wind speed 10 m above the sea, by colour, with moving lines showing where it blows. With the wind " +
                "outlook on, a coarser wind every 3 hours carries on to about day 16.",
            "Gusts are stronger than the average. The outlook is a rough guide only."
        )
        ColourChoice.SEA_TEMP_FORECAST -> forecast(
            choice.label,
            "The forecast temperature of the water at the surface, hour by hour.",
            "Smoother than the satellite maps: small breaks and eddies may not show."
        )
        ColourChoice.SEA_TEMP_SATELLITE -> Explainer(
            title = choice.label,
            what = "The temperature at the surface measured from satellites, one map a day, coloured over the area's own range " +
                "so a 1 degree break stands out.",
            source = "NASA JPL's MUR blend, via NOAA CoastWatch. When it can't be had: NOAA Coral Reef Watch, then " +
                "NOAA's Geo-polar Blended map.",
            fresh = "Updated once a day; the card says which day. $OFFLINE_SAVED",
            limits = "A whole-day average: the top of the water warms in the afternoon sun. $CLOUD_GAPS",
            credit = MUR_CREDIT
        )
        ColourChoice.SEA_TEMP_BLEND -> Explainer(
            title = choice.label,
            what = "The surface temperature blended from day and night satellite passes, with the day's warming allowed for. " +
                "Covers the whole world, Australia included.",
            source = "NOAA's Geo-polar Blended sea temperature (GHRSST), via NOAA CoastWatch.",
            fresh = "Updated once a day; the card says which day. $OFFLINE_SAVED",
            limits = "About 5 km detail: coarser than the main satellite map close to the coast.",
            credit = SatelliteCredits.GEO_POLAR_BLEND
        )
        ColourChoice.SEA_TEMP_HOURLY -> Explainer(
            title = choice.label,
            what = "The newest surface temperatures from satellites that pass every hour, the last clear one at each spot.",
            source = "NOAA's GOES-West and GOES-East satellites, via NOAA CoastWatch.",
            fresh = "Looked for once an hour while this map shows; the card says the time of the passes.",
            limits = HourlySeaTemp.WHERE.replaceFirstChar { it.uppercase() } + " $CLOUD_GAPS",
            credit = HourlySeaTemp.Source.entries.joinToString("; ") { it.credit }
        )
        ColourChoice.SEA_TEMP_BREAKS -> Explainer(
            title = choice.label,
            what = "Where the surface temperature changes quickly over a short distance: bright lines are sharp breaks, " +
                "where fish often gather.",
            source = "Worked out on this phone from the satellite sea temperature map.",
            fresh = "From the same day's satellite map. $OFFLINE_SAVED",
            limits = "Cloud gaps and the coast can make false edges. $GUIDE_ONLY",
            credit = MUR_CREDIT
        )
        ColourChoice.TEMP_BELOW -> Explainer(
            title = choice.label,
            what = "The water temperature at the depth picked in sea conditions settings, from an ocean model.",
            source = "The HYCOM ocean model.",
            fresh = "The model's estimate for one day; the card says which. $OFFLINE_SAVED",
            limits = "A model, not a measurement: a rough guide to the water below.",
            credit = HYCOM_CREDIT
        )
        ColourChoice.CHLOROPHYLL -> Explainer(
            title = choice.label,
            what = "How green the water is with plankton: where it changes from blue to green, bait and fish often gather.",
            source = "Copernicus Marine's daily gap-free map from several satellites. When it can't be had: NOAA's blend of " +
                "the last 5 days.",
            fresh = "Updated once a day; the card says which day. $OFFLINE_SAVED",
            limits = "Mud and river water near the coast can read as high chlorophyll.",
            credit = SatelliteCredits.COPERNICUS_OCEAN_COLOUR
        )
        ColourChoice.SEA_LEVEL -> Explainer(
            title = choice.label,
            what = "How much the sea surface sits above or below its average: warm eddies are high (red), cold eddies " +
                "are low (blue). Eddies are marked W and C with their size.",
            source = "NOAA CoastWatch's blend of satellite altimeters. The eddy forecast's paths come from Copernicus " +
                "Marine's ocean model.",
            fresh = "Updated once a day; the card says which day. $OFFLINE_SAVED",
            limits = "About 25 km detail: small eddies near the coast don't show. The paths are a model forecast.",
            credit = "$SEA_LEVEL_CREDIT. Eddy forecast: ${au.opendepth.app.conditions.ConditionsFeature.EDDY_FORECAST_CREDIT}"
        )
        ColourChoice.SALINITY -> Explainer(
            title = choice.label,
            what = "How salty the surface water is: fresher water shows river and rain outflow.",
            source = "NOAA CoastWatch, from the SMAP and SMOS satellites.",
            fresh = "Updated once a day; the card says which day. $OFFLINE_SAVED",
            limits = "Coarse (tens of km) and often missing within about 40 km of the coast.",
            credit = SALINITY_CREDIT
        )
        ColourChoice.WATER_CLARITY -> Explainer(
            title = choice.label,
            what = "A rough guess at how far you could see down, in metres, from the colour of the water.",
            source = "Copernicus Marine's daily gap-free map. When it can't be had: NASA's Aqua MODIS, via NOAA CoastWatch.",
            fresh = "Updated once a day; the card says the latest day used. $OFFLINE_SAVED",
            limits = "An estimate from the satellite, not a measurement. Shallow sand can read as clear water.",
            credit = SatelliteCredits.COPERNICUS_OCEAN_COLOUR
        )
    }

    private fun forecast(title: String, what: String, limits: String) = Explainer(
        title = title,
        what = what,
        source = "Open-Meteo's forecast, from Copernicus Marine, Météo-France, ECMWF, DWD and NOAA models. When it can't be " +
            "had: NOAA's GFS and WaveWatch III (via PacIOOS).",
        fresh = "Hour by hour for up to 8 days, with the 48 hours gone (hindcast) on the time bar. Kept up to date for " +
            "your spot; $OFFLINE_SAVED",
        limits = "$limits $MODEL_NEAR_SHORE",
        credit = PointSeries.OPEN_METEO_CREDIT
    )

    // Built-in online maps -------------------------------------------------------------------------

    /** The explainer for a built-in online map ([XyzTilePresets.ALL]); null for an id that isn't one. */
    fun forPreset(id: String?): Explainer? {
        val preset = XyzTilePresets.byId(id) ?: return null
        return presetText(preset)?.let { (what, source, fresh, limits) ->
            Explainer(preset.label, what, source, fresh, limits, preset.attribution, notForNavigation = preset.category == XyzTilePreset.Category.NAUTICAL)
        }
    }

    private data class Texts(val what: String, val source: String, val fresh: String, val limits: String)

    private const val ONLINE_ONLY = "Fetched while you look: online only, never saved offline."
    private const val SAVE_SMALL = "Fetched while you look; small areas can be saved in Offline maps for no signal."

    private fun presetText(p: XyzTilePreset): Texts? = when (p.id) {
        "eox_s2cloudless" -> Texts(
            "A cloud-free picture of the whole world made from many Sentinel-2 satellite passes, about 10 m detail.",
            "EOX IT Services, from Copernicus Sentinel-2 pictures (2024).",
            "$SAVE_SMALL Made once a year.",
            "Free for personal, non-commercial use. Water colour is not depth."
        )
        "gibs_true_colour_n20", "gibs_true_colour_n21" -> Texts(
            "Yesterday's or today's picture from the ${if (p.id.endsWith("n20")) "NOAA-20" else "NOAA-21"} satellite, " +
                "about 250 m: water colour, cloud, river plumes.",
            "NASA's Global Imagery Browse Services.",
            "A new picture every day. Fetched while you look; too coarse to be worth saving offline.",
            "Coarse: good for the colour of the water over a wide area, not for detail. Cloud hides the sea."
        )
        "dea_tidal_low", "dea_tidal_high" -> Texts(
            "A cloud-free picture of the Australian coast taken only at ${if (p.id.endsWith("low")) "low" else "high"} tide, " +
                "10 m detail: banks, channels and reef flats show.",
            "Digital Earth Australia, Geoscience Australia, from Sentinel-2 pictures (2024).",
            "$SAVE_SMALL Made from a year of pictures.",
            "Australian coast only; offshore Great Barrier Reef reefs aren't in it."
        )
        "aims_s2_clear", "aims_s2_lowtide" -> Texts(
            if (p.id == "aims_s2_clear") "Sentinel-2 pictures processed to see into clear water, 10 m: reefs, sand and channels."
            else "Sentinel-2 pictures taken at low tide, 10 m: reef flats, banks and drying sand.",
            "The Australian Institute of Marine Science (AIMS), from Sentinel-2 pictures 2015-2024.",
            "$SAVE_SMALL Made from years of pictures.",
            "Northern Australia and the Great Barrier Reef only. Water colour is not depth."
        )
        "cmems_sdb_coastal" -> Texts(
            "Depths of 0 to 40 m estimated from the colour of the water in satellite pictures, about 100 m detail: pale is " +
                "shallow, dark is deeper.",
            "Copernicus Marine Service (satellite-derived bathymetry).",
            "Made once, released November 2025. $ONLINE_ONLY",
            "An estimate, often wrong in murky water: never steer by it."
        )
        XyzTilePresets.GMRT_MASK_ID -> Texts(
            "Where ships have surveyed the seabed with multibeam sonar: there, Standard seabed depths come sharper.",
            "GMRT, Global Multi-Resolution Topography (Lamont-Doherty Earth Observatory).",
            "Updated as new surveys are added. $ONLINE_ONLY",
            "Shows where surveys are, not their depths."
        )
        "usgs_imagery" -> Texts(
            "Aerial and satellite pictures, sharpest over the USA.",
            "USGS The National Map.",
            SAVE_SMALL,
            "Best over the USA; elsewhere it is coarse."
        )
        "openstreetmap" -> Texts(
            "The standard street map made by volunteers: roads, towns, parks and some marine features.",
            "OpenStreetMap contributors.",
            "Fetched while you look; changes as people edit it. Its rules don't allow saving it offline.",
            "Not a chart: depths, marks and hazards are mostly missing."
        )
        "opentopomap" -> Texts(
            "A topographic map with land contours and hill shading, from OpenStreetMap data.",
            "OpenTopoMap, from OpenStreetMap contributors and SRTM heights.",
            "Fetched while you look. Its makers ask for no bulk downloads, so it isn't saved offline.",
            "Shows land only: no depths."
        )
        else -> null
    }

    // Australian layers -----------------------------------------------------------------------

    /** The ids of the Australian fishing layers, as Settings > Australia lists them. */
    const val WRECKS = "wrecks"
    const val REEFS = "reefs"
    const val SHARK_GEAR = "shark_gear"
    const val CLOSURES = "closures"
    const val NSW_REEFS = "nsw_reefs"
    const val SEAGRASS = "seagrass"
    const val SEABED_SAMPLES = "seabed_samples"
    val FISHING_IDS = listOf(WRECKS, REEFS, SHARK_GEAR, CLOSURES, NSW_REEFS, SEAGRASS, SEABED_SAMPLES)

    private const val BUILT_IN = "Built into the app: works offline."

    /** The explainer for a fishing layer in [FISHING_IDS]; null for any other id. */
    fun forFishing(id: String): Explainer? = when (id) {
        WRECKS -> Explainer(
            "Shipwrecks",
            "About 5,700 known wrecks round Australia, tap one for its name, year and history.",
            "The Australasian Underwater Cultural Heritage Database (Australian Government).",
            BUILT_IN + " Taken from the database in 2026.",
            "Many positions are approximate, and the depth over a wreck isn't known. Many wrecks are protected: " +
                "don't disturb them or take anything.",
            FishingInfo.WRECKS_CREDIT
        )
        REEFS -> Explainer(
            "Artificial reefs",
            "Reefs built for fishing: Queensland's artificial reefs and the Gold Coast's.",
            "The Queensland Government and the City of Gold Coast.",
            BUILT_IN,
            "Positions as published; reef modules settle and spread. Check local rules.",
            FishingInfo.REEFS_CREDIT
        )
        SHARK_GEAR -> Explainer(
            "Shark nets and drumlines",
            "Where Queensland's Shark Control Program sets nets and drumlines.",
            "The Queensland Government, Shark Control Program.",
            "$BUILT_IN ${FishingInfo.SHARK_POSITIONS}",
            "Keep clear and don't touch the gear.",
            FishingInfo.SHARK_CREDIT
        )
        CLOSURES -> Explainer(
            "Fishing closures",
            "Closed waters, fishing limits, no-anchoring areas and fish habitat areas.",
            "GBRMPA, the Queensland Government and WA DPIRD.",
            "$BUILT_IN As of ${FishingInfo.CLOSURES_DATE}.",
            FishingInfo.CHECK_RULES,
            FishingInfo.CLOSURES_CREDIT
        )
        NSW_REEFS -> Explainer(
            "NSW seabed reefs",
            "Rocky reef on the NSW seabed, mapped from lidar and sonar surveys.",
            "The NSW Government (DCCEEW), seabed reef extent 2023.",
            "Loads as you zoom in and is kept for offline.",
            "Only where NSW has surveyed: no outline doesn't mean no reef.",
            FishingInfo.NSW_REEF_CREDIT
        )
        SEAGRASS -> Explainer(
            "Seagrass",
            "Mapped seagrass beds, shaded on the chart; tap one for what it is.",
            "Seamap Australia (IMAS, University of Tasmania), national benthic habitat layer.",
            "Online only: fetched while you look. IMAS's map service, the only one serving it, is sometimes down; then no beds are shaded and a tap says the service isn't answering.",
            "Mapped by many surveys of different years; beds come and go.",
            FishingInfo.SEAGRASS_CREDIT
        )
        SEABED_SAMPLES -> Explainer(
            "Seabed samples (mud, sand, gravel)",
            "Spots where the seabed was sampled, coloured by what it is mostly made of; tap one for the mix.",
            "Geoscience Australia's Marine Sediments (MARS) database.",
            "Loads as you zoom in and is kept for offline.",
            "Each is one sample at one spot, often decades old.",
            FishingInfo.SEABED_SAMPLES_CREDIT
        )
        else -> null
    }

    val ZONES = Explainer(
        "Marine park zones",
        "Marine park zoning round Australia: green no-take zones, yellow limited fishing and blue general use.",
        "Each park's authority: DCCEEW, GBRMPA, the Queensland, NSW, SA, WA and Tasmanian governments, and CAPAD 2024.",
        "$BUILT_IN Zones that apply part of the year show only in season.",
        "A guide only: the official zoning map and rules are the law.",
        MarineZonesController.CREDIT
    )

    val NAMES = Explainer(
        "Reef and island names",
        "Names of reefs, islands, shoals, banks, rocks and seamounts, and reef numbers for unnamed reefs.",
        "Geoscience Australia's gazetteer and GBRMPA's reef features.",
        BUILT_IN,
        "Some places have more than one name; spellings follow the gazetteer.",
        MarineZonesController.NAMES_CREDIT
    )

    val RAMPS = Explainer(
        "Boat ramps",
        "Public boat ramps; tap one for its name.",
        "OpenStreetMap contributors (slipways not marked private).",
        BUILT_IN,
        "Check a ramp is open and suits your boat before you go.",
        MarineZonesController.RAMPS_CREDIT,
        notForNavigation = false
    )

    val NAV_MARKS = Explainer(
        "Buoys and beacons (beta)",
        "Navigation marks drawn as they look from the boat (IALA region A), with mooring areas, anchorages and marinas.",
        "Transport for NSW, WA Department of Transport, Victoria, Queensland, AMSA and OpenStreetMap contributors.",
        BUILT_IN,
        "Many marks are missing or out of date, and some types are guessed. Never steer by them.",
        NavMarksController.CREDIT
    )

    val DETAIL_MAP = Explainer(
        "Where the detail is",
        "How sharp the depth data is in each place: green is finest (under 2 m), through blue, to grey for the coarse " +
            "national model. Tap a patch for its survey.",
        "The AusSeabed survey lists built into the app (Geoscience Australia), with IMAS marine park mosaics and WA's Department of Transport surveys.",
        "$BUILT_IN Fades out as you zoom in close, under the depth colours.",
        "Shows where surveys are, not depths. Outside Australia it lists the sources High detail looks in.",
        DetailMap.CREDIT
    )

    val CATCHES = Explainer(
        "Your catches",
        "Fish you logged, with the sea and tide when caught: a solid fish for one kept, an outline for one released.",
        "You, from the Catch log.",
        "Kept on this phone and in your backups.",
        "Only you see them: nothing is sent anywhere.",
        "",
        notForNavigation = false
    )

    // Layers in the drawer ---------------------------------------------------------------------

    /**
     * The explainer for a layer in the Layers drawer. A built-in online map, or a saved copy of
     * one, explains as that map; the rest by kind, with the credit saved with the layer.
     */
    fun forLayer(layer: OverlayLayer, isDepth: Boolean): Explainer {
        val credit = MapCredits.current(layer.attribution).trim()
        val preset = XyzTilePresets.ALL.firstOrNull { it.urlTemplate == layer.source.trim() }
            ?: savedPreset(layer, credit)
        if (preset != null && (layer.kind == LayerKind.XYZ || layer.kind == LayerKind.MBTILES)) {
            forPreset(preset.id)?.let { e ->
                return if (layer.kind == LayerKind.MBTILES) e.copy(title = layer.name, fresh = "A copy saved on this phone: works offline, as it was when saved.")
                else e.copy(title = layer.name)
            }
        }
        val from = credit.ifEmpty { null }
        return when (layer.kind) {
            LayerKind.XYZ -> Explainer(
                layer.name,
                "A map you added from a link, drawn over the chart.",
                from ?: "The link you added.",
                "Fetched from its server while you look.",
                "Adding it was your choice: check its terms allow how you use it. ${MapCredits.OWN_MAP_NOTE}",
                credit,
                notForNavigation = true
            )
            LayerKind.MBTILES -> Explainer(
                layer.name,
                "A map pack (.mbtiles) on this phone, drawn over the chart.",
                from ?: "A file you loaded.",
                "Saved on this phone: works offline, as it was when made.",
                "Only load files you have the right to use.",
                credit
            )
            LayerKind.GEOTIFF -> if (isDepth) Explainer(
                layer.name,
                "Depths coloured from shallow to deep, with relief shading; the crosshair reads the depth under it. " +
                    "Colours, contours, 3D and the structure finder work from it.",
                from?.let { depthSource(it) } ?: "A depth file you loaded.",
                "Saved on this phone: works offline. Surveys are often years old; the sources file beside it says when.",
                "Depths are to the survey's own datum, not a chart datum, and can be wrong between soundings.",
                credit
            ) else Explainer(
                layer.name,
                "A picture (GeoTIFF) laid over the chart.",
                from ?: "A file you loaded.",
                "Saved on this phone: works offline.",
                "Only load files you have the right to use.",
                credit
            )
            LayerKind.CHART -> Explainer(
                layer.name,
                "A chart made on this phone from a depth layer: depth areas, contours and soundings.",
                "Made from ${layer.chart?.fromLayerName?.ifBlank { null } ?: "a depth layer"}.",
                "Saved on this phone: works offline. Made again from its settings when you change them.",
                "Only as good as the depths it was made from.",
                credit
            )
        }
    }

    /**
     * The built-in map a saved pack was made from, by the credit saved with it. Some maps share a
     * credit (the two true colour satellites, the coast at low and high tide): then only the one
     * the pack's name points to, or none, so a high-tide pack never reads as the low-tide one.
     */
    private fun savedPreset(layer: OverlayLayer, credit: String): XyzTilePreset? {
        if (layer.kind != LayerKind.MBTILES || credit.isEmpty()) return null
        val matches = XyzTilePresets.ALL.filter { it.attribution == credit }
        return matches.singleOrNull() ?: matches.singleOrNull { layer.name.contains(it.label, ignoreCase = true) }
    }

    /** Where a depth layer's numbers came from, in words, by the credit saved with it. */
    private fun depthSource(credit: String): String = when {
        "GMRT" in credit && "AusSeabed" !in credit && "IMAS" !in credit -> "GMRT's world seabed model (Standard seabed depths)."
        "AusSeabed" in credit || "Geoscience Australia" in credit || "IMAS" in credit ->
            "Australian surveys and models (High detail): $credit"
        else -> credit
    }

    // The card ------------------------------------------------------------------------------------

    /** The fine print: the credit, then "Not for navigation." where it applies. */
    fun finePrint(e: Explainer): String? = listOfNotNull(
        e.credit.trim().ifEmpty { null },
        MapCredits.NOT_FOR_NAVIGATION_NOTE.takeIf { e.notForNavigation }
    ).joinToString("\n").ifEmpty { null }

    /** The rows of the card, in order: What, From, How fresh, Good to know. */
    fun rows(e: Explainer): List<Pair<String, String>> = listOf(
        "What" to e.what,
        "From" to e.source,
        "How fresh" to e.fresh,
        "Good to know" to e.limits
    ).filter { it.second.isNotBlank() }

    /** Shows [e] on the app's information card. */
    fun show(context: Context, e: Explainer) {
        InfoCard(context).apply {
            badge = "About this layer"
            title = e.title
            rows(e).forEach { (label, value) -> rows += InfoCard.Row(label, value) }
            fine = finePrint(e)
            actions += InfoCard.Action("OK", primary = true)
        }.show()
    }

    /** Every explainer the app has (for the tests), with what it is for. */
    internal fun all(): List<Pair<String, Explainer>> = buildList {
        ColourChoice.entries.forEach { c -> forColour(c)?.let { add("colour ${c.name}" to it) } }
        XyzTilePresets.ALL.forEach { p -> forPreset(p.id)?.let { add("preset ${p.id}" to it) } }
        FISHING_IDS.forEach { id -> forFishing(id)?.let { add("fishing $id" to it) } }
        add("zones" to ZONES)
        add("names" to NAMES)
        add("ramps" to RAMPS)
        add("nav marks" to NAV_MARKS)
        add("detail map" to DETAIL_MAP)
        add("catches" to CATCHES)
    }
}
