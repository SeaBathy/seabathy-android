package au.opendepth.app.fishing

import au.opendepth.app.conditions.ConditionsFeature
import au.opendepth.app.conditions.SatelliteCredits
import au.opendepth.app.conditions.SatelliteGrid
import au.opendepth.app.conditions.SatelliteKind
import au.opendepth.app.map.DepthContours
import au.opendepth.app.nav.DepthUnit
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.Locale

/**
 * Gathers the lines and points the plotter export writes ([PlotterGpx]):
 * depth contours at chosen depths, and the sea conditions' lines as the map
 * draws them. Pure Kotlin, unit-tested on the JVM.
 */
object PlotterLines {

    /** The most contour depths one export takes. */
    const val MAX_DEPTHS = 20

    /**
     * The lines where [values] ([cols] to a row, metres negative down, NaN
     * for none) cross [depthM] metres below the surface, as lng, lat pairs
     * through [placement]. Specks a cell or so across are left out.
     */
    fun contourAt(values: FloatArray, cols: Int, rows: Int, depthM: Double, placement: DepthContours.Placement): List<DoubleArray> {
        if (!(depthM > 0.0)) return emptyList()
        // Shifted so the depth wanted is 0, and traced with a step so wide that 0 is the only level crossed.
        val shift = depthM.toFloat()
        val shifted = FloatArray(values.size) { values[it] + shift }
        val levels = DepthContours.trace(shifted, cols, rows, step = ONE_LEVEL_STEP, top = 0.0)
        return levels.filter { it.level == 0.0 }.flatMap { it.lines }.filter { it.size >= 4 && !DepthContours.isSpeck(it) }.map { line ->
            DoubleArray(line.size) { i -> if (i % 2 == 0) placement.lng(line[i]) else placement.lat(line[i]) }
        }
    }

    /**
     * Depths typed in [unit] ("10, 20, 30" or "10 20 30"), as metres: positive,
     * each once, shallowest first, at most [MAX_DEPTHS].
     */
    fun parseDepths(text: String, unit: DepthUnit): List<Double> =
        // "20m" and "60 ft" read as 20 and 60: units are dropped, the unit is [unit].
        text.split(',', ';', ' ', '\n', '\t').mapNotNull { part -> part.filter { it.isDigit() || it == '.' }.toDoubleOrNull() }
            .filter { it > 0 && it.isFinite() }
            .map { it / unit.perMetre }
            .distinctBy { Math.round(it * 1000) }
            .sorted()
            .take(MAX_DEPTHS)

    /** Depths as they are typed back: "10, 20, 30", in [unit]. */
    fun depthsText(depthsM: List<Double>, unit: DepthUnit): String = depthsM.joinToString(", ") { number(it * unit.perMetre) }

    /**
     * Depths to suggest over water from [shallowM] to [deepM] (positive):
     * round numbers of [unit], about six of them.
     */
    fun suggestDepths(shallowM: Double, deepM: Double, unit: DepthUnit): List<Double> {
        if (!(deepM > shallowM) || !(deepM > 0)) return emptyList()
        val step = DepthContours.stepFor(-deepM, -shallowM.coerceAtLeast(0.0), DepthContours.AUTO, unit).let { auto ->
            // Auto aims at about 16 lines; a plotter wants fewer, and whole numbers of the unit.
            listOf(1.0, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0, 200.0, 500.0, 1000.0)
                .firstOrNull { it >= auto && (deepM - shallowM) * unit.perMetre / it <= 6 } ?: auto
        }
        val first = Math.floor(shallowM * unit.perMetre / step).toLong() + 1
        val last = Math.floor(deepM * unit.perMetre / step).toLong()
        return (first..last).map { it * step / unit.perMetre }.take(MAX_DEPTHS)
    }

    /** A contour's track name: "20 m contour". */
    fun contourName(depthM: Double, unit: DepthUnit): String = "${number(depthM * unit.perMetre)} ${unit.label} contour"

    /** What a sea line or point was worked out from, for the file's credits ([seaCredit]). */
    enum class SeaSource {
        /** Temperature lines and the target band's edges: the satellite temperature map they're traced on. */
        TEMPERATURE_LINES,
        /** Temperature fronts and breaks: the satellite sea temperature. */
        SEA_TEMP,
        /** Eddy outlines and middles: the satellite sea level. */
        SEA_LEVEL,
        /** Chlorophyll fronts: the chlorophyll picture (Copernicus Marine's, or NOAA's blend). */
        CHLOROPHYLL,
        /** Eddy forecast paths and their days: the observed eddies moved by the Copernicus Marine model. */
        EDDY_FORECAST,
        /** Where the currents meet, from the Copernicus Marine model's currents. */
        OCEAN_MODEL,
        /** Where the currents meet, from the forecast's currents (Open-Meteo's). */
        FORECAST
    }

    /** A line from the sea conditions' map lines: a track name, its points (lng, lat pairs) and what it came from. */
    class SeaLine(val name: String, val points: DoubleArray, val source: SeaSource)

    /** A point from them: an eddy's middle, or a day on its forecast path. */
    class SeaPoint(val name: String, val lat: Double, val lng: Double, val source: SeaSource)

    /**
     * The sea conditions' map lines ([geoJson], as drawn: features with
     * "kind" and "label") named for a plotter: temperature lines "21.5 °C",
     * the target band's edges "Band edge 21.5 °C", eddy outlines "Warm eddy
     * edge +20 cm", fronts "Temperature front 1.4 °C (major)", "Chlorophyll
     * front (medium)", eddy forecast paths "Warm eddy path (forecast to 25 Dec)", where the
     * currents meet "Currents meet (model, 19 Dec)" (or "forecast"); eddy middles
     * and the forecast's marked days ("Warm eddy +7 d") as points. [temperatureLabel] is "°C" or "°F".
     */
    fun seaLines(geoJson: String, temperatureLabel: String): Pair<List<SeaLine>, List<SeaPoint>> {
        val lines = ArrayList<SeaLine>()
        val points = ArrayList<SeaPoint>()
        val root = runCatching { JsonParser.parseString(geoJson).asJsonObject }.getOrNull() ?: return lines to points
        val features = root.getAsJsonArray("features") ?: return lines to points
        for (element in features) {
            val feature = element as? JsonObject ?: continue
            val properties = feature.getAsJsonObject("properties") ?: continue
            val kind = properties.get("kind")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
            val label = properties.get("label")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty().trim()
            val geometry = feature.getAsJsonObject("geometry") ?: continue
            val coordinates = geometry.getAsJsonArray("coordinates") ?: continue
            when (geometry.get("type")?.asString) {
                "LineString" -> {
                    var source = SeaSource.TEMPERATURE_LINES
                    val name = when (kind) {
                        "temp", "minor" -> "${label.removeSuffix("°").trim()} $temperatureLabel"
                        "band" -> "Band edge " + label.replace("°", " °")
                        "warm", "warm_light" -> "Warm eddy edge $label".also { source = SeaSource.SEA_LEVEL }
                        "cold", "cold_light" -> "Cold eddy edge $label".also { source = SeaSource.SEA_LEVEL }
                        in FRONT_GRADES -> {
                            source = if (kind.startsWith("front")) SeaSource.SEA_TEMP else SeaSource.CHLOROPHYLL
                            frontName(kind, label, temperatureLabel)
                        }
                        "meet1", "meet2" -> {
                            val day = properties.get("day")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty().trim()
                            // From the ocean model's currents, or the forecast's standing in for them.
                            val from = if (properties.get("from")?.takeIf { it.isJsonPrimitive }?.asString == "forecast") "forecast" else "model"
                            source = if (from == "forecast") SeaSource.FORECAST else SeaSource.OCEAN_MODEL
                            "Currents meet ($from" + (if (day.isEmpty()) "" else ", $day") + ")"
                        }
                        "path_warm", "path_warm_light", "path_cold", "path_cold_light" -> {
                            source = SeaSource.EDDY_FORECAST
                            val until = properties.get("until")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty().trim()
                            (if (kind.startsWith("path_warm")) "Warm" else "Cold") + " eddy path" + if (until.isEmpty()) "" else " (forecast to $until)"
                        }
                        else -> continue
                    }
                    val xy = DoubleArray(coordinates.size() * 2)
                    for (i in 0 until coordinates.size()) {
                        val pair = coordinates[i].asJsonArray
                        xy[2 * i] = pair[0].asDouble
                        xy[2 * i + 1] = pair[1].asDouble
                    }
                    if (xy.size >= 4) lines += SeaLine(name, xy, source)
                }
                "Point" -> {
                    if (coordinates.size() < 2) continue
                    var source = SeaSource.SEA_LEVEL
                    val name = when (kind) {
                        "warm" -> "Warm eddy " + label.removePrefix("W").trim()
                        "cold" -> "Cold eddy " + label.removePrefix("C").trim()
                        "eddy_day" -> {
                            val eddy = properties.get("eddy")?.takeIf { it.isJsonPrimitive }?.asString
                            source = SeaSource.EDDY_FORECAST
                            (if (eddy == "cold") "Cold" else "Warm") + " eddy $label"
                        }
                        else -> continue
                    }
                    points += SeaPoint(name, coordinates[1].asDouble, coordinates[0].asDouble, source)
                }
            }
        }
        return lines to points
    }

    /**
     * The credit for sea lines worked out from [sources], as the file's metadata says it: each
     * maker's credit as the chart gives it, by who made the saved picture ([satellites], the area's),
     * with the Copernicus Marine model's DOI for the eddy forecast and the model's currents, and
     * Open-Meteo's for the forecast's. [temperatureLines]: the pictures the temperature lines may
     * be traced on. Null with no sea lines.
     */
    fun seaCredit(sources: Set<SeaSource>, satellites: Map<SatelliteKind, SatelliteGrid>, temperatureLines: Set<SatelliteKind>): String? {
        if (sources.isEmpty()) return null
        val credits = LinkedHashSet<String>()
        fun picture(kind: SatelliteKind) = satellites[kind]?.let { credits += SatelliteCredits.ofPicture(it) }
        if (SeaSource.TEMPERATURE_LINES in sources) temperatureLines.forEach(::picture)
        if (SeaSource.SEA_TEMP in sources) picture(SatelliteKind.SEA_TEMP)
        if (SeaSource.SEA_LEVEL in sources || SeaSource.EDDY_FORECAST in sources) picture(SatelliteKind.SEA_LEVEL)
        if (SeaSource.CHLOROPHYLL in sources) picture(SatelliteKind.CHLOROPHYLL)
        if (SeaSource.EDDY_FORECAST in sources || SeaSource.OCEAN_MODEL in sources) credits += ConditionsFeature.EDDY_FORECAST_CREDIT
        if (SeaSource.FORECAST in sources) credits += FORECAST_CREDIT
        if (credits.isEmpty()) return null
        return "Sea lines worked out by SeaBathy (changed from the original) from: " + credits.joinToString("; ") + "."
    }

    /** The forecast's currents' credit, as the catch log's file gives it. */
    const val FORECAST_CREDIT = "Weather data by Open-Meteo.com (https://open-meteo.com), CC BY 4.0 (${CatchRecords.CC_BY}), " +
        "with E.U. Copernicus Marine Service Information"

    /** A front's track name: "Temperature front 1.4 °C (major)", "Chlorophyll front ×2.3 (major)", "Temperature front (medium)". */
    private fun frontName(kind: String, label: String, temperatureLabel: String): String {
        val temperature = kind.startsWith("front")
        val amount = when {
            label.isEmpty() -> ""
            temperature -> " ${label.removeSuffix("°").trim()} $temperatureLabel"
            else -> " $label"
        }
        return (if (temperature) "Temperature front" else "Chlorophyll front") + amount + " (${FRONT_GRADES.getValue(kind)})"
    }

    /** The fronts' map kinds and the grade each is. */
    private val FRONT_GRADES = mapOf(
        "front1" to "major", "front2" to "medium", "front3" to "minor",
        "chl1" to "major", "chl2" to "medium", "chl3" to "minor"
    )

    private fun number(v: Double): String =
        if (Math.abs(v - Math.round(v)) < 0.05) Math.round(v).toString() else String.format(Locale.US, "%.1f", v)

    /** Wider than any sea is deep: only the level at 0 is traced. */
    private const val ONE_LEVEL_STEP = 1e6
}
