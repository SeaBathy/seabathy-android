package au.opendepth.app.conditions

/** The credits the saved satellite maps need, by who made each one. */
object SatelliteCredits {
    /** Copernicus Marine's gap-free ocean colour, behind water clarity and chlorophyll. */
    const val COPERNICUS_OCEAN_COLOUR = "Generated using E.U. Copernicus Marine Service Information; https://doi.org/10.48670/moi-00279"

    /** NOAA's Geo-polar Blended day and night sea temperature ([SatelliteKind.SEA_TEMP_BLEND]). */
    const val GEO_POLAR_BLEND = "Sea temperature: NOAA Geo-polar Blended SST (GHRSST), via NOAA CoastWatch"

    /** The satellite sea temperature ([SatelliteKind.SEA_TEMP]) from NASA JPL's MUR, its main source. */
    const val MUR_SST = "Sea temperature: NASA JPL MUR SST via NOAA CoastWatch"
    /** From its first backup, NOAA Coral Reef Watch's CoralTemp. */
    const val CORAL_TEMP_SST = "Sea temperature: NOAA Coral Reef Watch CoralTemp, via NOAA OceanWatch"
    /** From its second, NOAA's Geo-polar Blended night-time map. */
    const val GEO_POLAR_SST = "Sea temperature: NOAA Geo-polar Blended SST (GHRSST, night), via NOAA CoastWatch"

    /**
     * The credit for a satellite sea temperature from [source] ([SatelliteGrid.MUR] or a backup):
     * MUR's when it wasn't recorded (pictures saved before 1.6.3), as the app credited them then.
     */
    fun seaTemp(source: String?): String = when (source) {
        SatelliteGrid.CORAL_TEMP -> CORAL_TEMP_SST
        SatelliteGrid.GEO_POLAR -> GEO_POLAR_SST
        else -> MUR_SST
    }

    /** The chart's short name for the satellite sea temperature's maker, by [source]. */
    private fun seaTempShort(source: String?): String = when (source) {
        SatelliteGrid.CORAL_TEMP -> "NOAA Coral Reef Watch CoralTemp"
        SatelliteGrid.GEO_POLAR -> "NOAA Geo-polar Blended SST"
        else -> "NASA JPL MUR"
    }

    /**
     * The full credit for one saved [picture], by who made it: for "About this layer" and anything
     * else that names one picture's source.
     */
    fun ofPicture(picture: SatelliteGrid): String =
        if (picture.kind == SatelliteKind.SEA_TEMP) seaTemp(picture.source) else of(mapOf(picture.kind to picture)).joinToString("; ")

    /**
     * The credits for [satellites] (the observed ones: the ocean model's sea level is credited
     * while its paths show). Water clarity is Copernicus Marine's, or NASA's when that can't be had:
     * both are credited for a picture saved before the app noted which. Chlorophyll is Copernicus
     * Marine's when it says so, else NOAA's blend (as every one saved before 1.6.3 was).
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
        satellites[SatelliteKind.SEA_TEMP]?.let { add(seaTempShort(it.source)) }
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
