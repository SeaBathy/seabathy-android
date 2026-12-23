package au.opendepth.app.util

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * The free online services the app gets its data from, and a check of whether each is answering:
 * Settings > Data sources. A check asks for the smallest thing the service gives (a version line,
 * one tiny tile, a description) and stops reading after a few hundred bytes. Nothing about the
 * user or where they are is sent: every request is the same for everyone.
 */
object DataSources {

    enum class Group(val title: String) {
        DEPTHS("Depths"),
        SEA("Sea, wind and tides"),
        MAPS("Maps and satellite"),
        LAYERS("Australian layers")
    }

    /** [uses] says what stops working without it; [licence] is its terms in a few words. */
    data class Source(
        val group: Group,
        val name: String,
        val uses: String,
        val licence: String,
        val url: String,
        /** Tries before an empty answer counts as down (GMRT often sends an empty file, then a good one). */
        val tries: Int = 1,
        /** Only the first bytes are asked for: the address is a big file. */
        val firstBytes: Boolean = false
    )

    enum class State { WORKING, DOWN, NO_INTERNET }

    /** [detail] is why it is down, in plain words. */
    data class Status(val state: State, val detail: String = "")

    private const val ERDDAP = "/erddap/version"

    val ALL: List<Source> = listOf(
        Source(Group.DEPTHS, "GMRT", "Standard depths, worldwide, and the fill round high detail overseas", "CC BY 4.0",
            "https://www.gmrt.org/services/GridServer?north=-20.10&south=-20.15&east=149.05&west=149.00&layer=topo&format=geotiff&resolution=low", tries = 4),
        Source(Group.DEPTHS, "IMAS (University of Tasmania)", "High detail, Australia", "CC BY 4.0",
            com.seabathy.bathypicker.core.Catalog.BASE_URL + "01_shallow_bathy.tif", firstBytes = true),
        Source(Group.DEPTHS, "AusSeabed survey files", "High detail surveys, Australia", "CC BY 4.0",
            "https://ausseabed-public-bathymetry.s3.ap-southeast-2.amazonaws.com/?list-type=2&max-keys=1"),
        Source(Group.DEPTHS, "AusSeabed warehouse (Geoscience Australia)", "High detail and seabed samples, Australia", "CC BY 4.0",
            "https://warehouse.ausseabed.gov.au/geoserver/ows?service=WCS&version=2.0.1&request=GetCapabilities"),
        Source(Group.DEPTHS, "Department of Transport, Western Australia", "High detail seabed LiDAR and harbour surveys, WA", "CC BY 4.0",
            "https://gis.transport.wa.gov.au/transport-wa-public/bathymetry/rasters/Naturaliste_20240426_Yallingup_LiDAR_Mean.bag", firstBytes = true),
        Source(Group.DEPTHS, "NOAA NCEI", "High detail, United States", "Public domain",
            "https://gis.ngdc.noaa.gov/arcgis/rest/services/DEM_mosaics/DEM_global_mosaic/ImageServer?f=json"),
        Source(Group.DEPTHS, "LINZ", "High detail, New Zealand", "CC BY 4.0",
            "https://nz-coastal.s3.ap-southeast-2.amazonaws.com/new-zealand/new-zealand/dem_1m/2193/collection.json"),
        Source(Group.DEPTHS, "EMODnet", "High detail, Europe", "CC BY 4.0",
            "https://ows.emodnet-bathymetry.eu/wcs?service=WCS&version=2.0.1&request=GetCapabilities"),
        Source(Group.DEPTHS, "CHS NONNA", "High detail, Canada", "Open Government Licence - Canada",
            "https://nonna-geoserver.data.chs-shc.ca/geoserver/wcs?service=WCS&version=2.0.1&request=GetCapabilities"),
        Source(Group.DEPTHS, "Digital Earth Pacific", "High detail, Pacific islands", "CC BY 4.0",
            "https://stac.digitalearthpacific.org/collections/dep_s2_sdb"),

        Source(Group.SEA, "Open-Meteo wind", "Wind and gusts", "CC BY 4.0, free for non-commercial use",
            "https://api.open-meteo.com/data/ecmwf_ifs025/static/meta.json"),
        Source(Group.SEA, "Open-Meteo marine", "Waves, swell, currents and model tides", "CC BY 4.0, free for non-commercial use",
            "https://marine-api.open-meteo.com/data/meteofrance_wave/static/meta.json"),
        Source(Group.SEA, "PacIOOS (University of Hawaii)", "Backup wind and waves", "Free, with credit", "https://pae-paha.pacioos.hawaii.edu$ERDDAP"),
        Source(Group.SEA, "Copernicus Marine", "Water clarity, chlorophyll and the ocean model", "Free, with credit",
            "https://wmts.marine.copernicus.eu/teroWmts?SERVICE=WMTS&VERSION=1.0.0&REQUEST=GetCapabilities"),
        Source(Group.SEA, "NOAA CoastWatch", "Satellite sea temperature, sea level and salinity", "Public domain", "https://coastwatch.noaa.gov$ERDDAP"),
        Source(Group.SEA, "NOAA CoastWatch West Coast", "Satellite sea temperature", "Public domain", "https://coastwatch.pfeg.noaa.gov$ERDDAP"),
        Source(Group.SEA, "NOAA OceanWatch", "Satellite pictures of the sea", "Public domain", "https://oceanwatch.pifsc.noaa.gov$ERDDAP"),
        Source(Group.SEA, "NOAA PolarWatch", "Satellite pictures of the sea", "Public domain", "https://polarwatch.noaa.gov$ERDDAP"),
        Source(Group.SEA, "NOAA AOML", "Hourly sea temperature, Americas", "Public domain", "https://cwcgom.aoml.noaa.gov$ERDDAP"),
        Source(Group.SEA, "HYCOM", "Temperature below the surface", "Public domain",
            "https://ncss.hycom.org/thredds/ncss/FMRC_ESPC-D-V02_t3z/FMRC_ESPC-D-V02_t3z_best.ncd/dataset.xml"),
        Source(Group.SEA, "Queensland open data", "Official tide tables, Queensland", "CC BY 4.0", "https://www.data.qld.gov.au/api/3/action/status_show"),

        Source(Group.MAPS, "OpenFreeMap", "The base map", "OpenStreetMap data, ODbL", "https://tiles.openfreemap.org/planet"),
        Source(Group.MAPS, "EOX Sentinel-2 cloudless", "Satellite map, also saved offline", "CC BY-NC-SA 4.0, non-commercial",
            "https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless-2024_3857/default/g/0/0/0.jpg"),
        Source(Group.MAPS, "NASA GIBS", "Daily satellite pictures", "Free, with credit",
            "https://gibs.earthdata.nasa.gov/wmts/epsg3857/best/BlueMarble_ShadedRelief/default/GoogleMapsCompatible_Level8/0/0/0.jpeg"),
        Source(Group.MAPS, "AIMS eAtlas", "Reefs and shallows from space", "CC BY 4.0", "https://maps.eatlas.org.au/maps/gwc/service/wmts?REQUEST=GetCapabilities"),
        Source(Group.MAPS, "Digital Earth Australia", "Coast at low and high tide", "CC BY 4.0",
            "https://ows.dea.ga.gov.au/?service=WMS&version=1.3.0&request=GetCapabilities"),
        Source(Group.MAPS, "USGS", "Aerial pictures, United States", "Public domain",
            "https://basemap.nationalmap.gov/arcgis/rest/services/USGSImageryOnly/MapServer?f=json"),

        Source(Group.LAYERS, "Seamap Australia (IMAS)", "Seagrass", "CC BY 4.0",
            "https://geoserver.imas.utas.edu.au/geoserver/seamap/wms?service=WMS&version=1.3.0&request=GetCapabilities"),
        Source(Group.LAYERS, "NSW Government", "NSW seabed reefs", "CC BY 4.0",
            "https://mapprod3.environment.nsw.gov.au/arcgis/rest/services/Marine/NSW_seabed_reef_extent/MapServer/1?f=json")
    )

    private const val ENOUGH_BYTES = 256L
    private const val RETRY_MS = 1_000L

    private val client by lazy {
        OkHttpClient.Builder().addInterceptor(NetworkGate.interceptor).dns(FallbackDns)
            .connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).callTimeout(25, TimeUnit.SECONDS).build()
    }

    /**
     * Asks [source], and asks again before calling it down: a single slow or lost answer is common
     * and says nothing about the service. One known to send empty answers gets more tries. Off the
     * main thread.
     */
    fun check(source: Source, http: OkHttpClient = client, retryMs: Long = RETRY_MS): Status {
        var last = Status(State.DOWN, EMPTY)
        var hiccups = 0
        repeat(source.tries + 1) { attempt ->
            if (attempt > 0) Thread.sleep(retryMs)
            last = once(source, http)
            when {
                last.state == State.WORKING -> return last
                last.detail == EMPTY -> if (attempt + 1 >= source.tries) return last
                // A clear refusal or fault is an answer; only silence is worth asking about again.
                last.detail !in SILENCE || ++hiccups > 1 -> return last
            }
        }
        return last
    }

    private const val EMPTY = "It answers, but with an empty file"
    private const val NOT_FOUND = "Couldn't find it"
    private const val TOO_LONG = "It took too long to answer"
    private const val BROKE = "The connection failed"
    private val SILENCE = setOf(NOT_FOUND, TOO_LONG, BROKE)

    private fun once(source: Source, http: OkHttpClient): Status {
        val request = Request.Builder().url(source.url).header("User-Agent", "SeaBathy (Android)")
        if (source.firstBytes) request.header("Range", "bytes=0-255")
        val call = http.newCall(request.build())
        return try {
            call.execute().use { response ->
                val status = when {
                    !response.isSuccessful -> Status(State.DOWN, httpWords(response.code))
                    response.body?.source()?.request(1) != true -> Status(State.DOWN, EMPTY)
                    else -> {
                        // A little more, so a connection that breaks straight away counts as down.
                        response.body?.source()?.request(ENOUGH_BYTES)
                        Status(State.WORKING)
                    }
                }
                // The rest (some descriptions run to megabytes) is not wanted.
                call.cancel()
                status
            }
        } catch (error: UnknownHostException) {
            Status(State.NO_INTERNET, NOT_FOUND)
        } catch (error: InterruptedIOException) {
            Status(State.DOWN, TOO_LONG)
        } catch (error: IOException) {
            Status(State.DOWN, BROKE)
        }
    }

    /** A server's error number in words. */
    fun httpWords(code: Int): String = when (code) {
        401, 403 -> "It refused the request ($code)"
        404, 410 -> "The data has moved ($code)"
        429 -> "It is busy: too many requests ($code)"
        in 500..599 -> "Its server has a fault ($code)"
        else -> "It answered with an error ($code)"
    }

    /**
     * The line above the list. When nothing at all could be found the phone is offline, so no
     * service is blamed; one missing address among many that work is that service's own trouble.
     */
    fun summary(results: Collection<Status>): String {
        if (results.isEmpty()) return ""
        if (offline(results)) return "No internet: nothing could be checked."
        val down = results.count { it.state != State.WORKING }
        return when (down) {
            0 -> "All ${results.size} are working."
            1 -> "1 of ${results.size} isn't answering. The rest are working."
            else -> "$down of ${results.size} aren't answering. The rest are working."
        }
    }

    fun offline(results: Collection<Status>): Boolean = results.isNotEmpty() && results.all { it.state == State.NO_INTERNET }
}
