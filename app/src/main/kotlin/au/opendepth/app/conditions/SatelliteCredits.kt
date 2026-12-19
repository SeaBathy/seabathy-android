package au.opendepth.app.conditions

/** The credits the saved satellite maps need, by who made each one. */
object SatelliteCredits {
    /** Copernicus Marine's gap-free ocean colour, behind water clarity and chlorophyll. */
    const val COPERNICUS_OCEAN_COLOUR = "Generated using E.U. Copernicus Marine Service Information; https://doi.org/10.48670/moi-00279"

    /** NOAA's Geo-polar Blended day and night sea temperature ([SatelliteKind.SEA_TEMP_BLEND]). */
    const val GEO_POLAR_BLEND = "Sea temperature: NOAA Geo-polar Blended SST (GHRSST), via NOAA CoastWatch"

    /**
     * The credits for [satellites] (the observed ones: the ocean model's sea level is credited
     * while its paths show). Water clarity is Copernicus Marine's, or NASA's when that can't be had:
     * both are credited for a picture saved before the app noted which. Chlorophyll is Copernicus
     * Marine's when it says so, else NOAA's blend (as every one saved before 1.6.4 was).
     */
    fun of(satellites: Map<SatelliteKind, SatelliteGrid>): List<String> = buildList {
        val clarity = satellites[SatelliteKind.WATER_CLARITY]
        val clarityNasa = clarity?.maybeNasa == true
        val chlorophyll = satellites[SatelliteKind.CHLOROPHYLL]
        val chlorophyllCopernicus = chlorophyll?.source == SatelliteGrid.COPERNICUS
        val chlorophyllNoaa = chlorophyll != null && !chlorophyllCopernicus
        val noaaKinds = satellites.keys.any {
            !it.isModel && it != SatelliteKind.TEMP_BELOW && it != SatelliteKind.WATER_CLARITY && it != SatelliteKind.CHLOROPHYLL &&
                it != SatelliteKind.SEA_TEMP_BLEND && it != SatelliteKind.SEA_TEMP_HOURLY
        }
        if (noaaKinds || clarityNasa || chlorophyllNoaa) add("NOAA CoastWatch")
        if (SatelliteKind.SEA_TEMP in satellites) add("NASA JPL MUR")
        if (clarity?.maybeCopernicus == true || chlorophyllCopernicus) add(COPERNICUS_OCEAN_COLOUR)
        if (clarityNasa || chlorophyllNoaa) add("NASA Ocean Biology (Aqua MODIS)")
        // NOAA's chlorophyll blend may hold Sentinel-3A OLCI's pictures; the sea level holds Sentinel-6's.
        if (SatelliteKind.SEA_LEVEL in satellites || chlorophyllNoaa) add("contains modified Copernicus Sentinel data")
        if (SatelliteKind.SEA_LEVEL in satellites) add("AVISO+")
        if (SatelliteKind.TEMP_BELOW in satellites) add("HYCOM")
        if (SatelliteKind.SEA_TEMP_BLEND in satellites) add(GEO_POLAR_BLEND)
        // The hourly passes: the acknowledgement each satellite's server asks for.
        satellites[SatelliteKind.SEA_TEMP_HOURLY]?.let { addAll(HourlySeaTemp.credits(it)) }
    }

    /** The map card's line for a chlorophyll picture: of its day when gap-filled, else the 5 days to it. */
    fun chlorophyllCardLine(picture: SatelliteGrid, day: String): String =
        if (picture.source == SatelliteGrid.COPERNICUS) "Satellite map for $day (gaps filled)" else "Satellite map of the 5 days to $day"
}
