package au.opendepth.app.tides

import au.opendepth.app.nav.NavGeo
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.cos

/** A tide gauge in the built-in list ([GaugeIndex]), with harmonic constants from TICON-4. */
class TideGauge internal constructor(
    /** Its place in the list. */
    val id: Int,
    val name: String,
    val lat: Double,
    val lng: Double,
    /** Up a river or estuary: its tides hold only close by ([reachM]). */
    val isRiver: Boolean,
    /** ISO 3166 alpha-3 country code, as TICON gives it. */
    val country: String,
    /** Who measured the sea level (GESLA-4's source: UHSLC, BOM, NOAA and so on). */
    val source: String,
    /** Years of sea level the constants were worked out from, and the last of them. */
    val years: Int,
    val lastYear: Int,
    internal val offset: Int,
    internal val mask: Long
) {
    /** How far from the gauge its tides are used, metres. */
    val reachM: Double get() = (if (isRiver) GaugeIndex.RIVER_REACH_KM else GaugeIndex.COASTAL_REACH_KM) * 1000.0
}

/**
 * The tide gauges built into the app (assets/[ASSET], made by tools/ticon_index.py from
 * TICON-4, CC BY 4.0): about 3,000 coastal and river gauges worldwide, each with up to 50
 * constituents. A spot uses the nearest gauge within that gauge's reach: [COASTAL_REACH_KM],
 * or [RIVER_REACH_KM] for gauges up rivers. Checked against Maritime Safety Queensland's
 * official predictions, beyond about 10 km a port's gauge can be 15 to 40 minutes out
 * (an estuary, an offshore bar, a different channel). The nearest gauge is taken whatever
 * waters the spot is in, so one inside an estuary can be used for the coast outside it, and
 * TICON lists no Australian or New Zealand gauge as up a river: the tide screen names the
 * gauge. The constants are read from the file only when a gauge's tides are worked out.
 */
class GaugeIndex private constructor(
    private val data: ByteArray,
    /** Names of the constituents in the file, in its order. */
    private val constituentNames: List<String>,
    val gauges: List<TideGauge>
) {
    /** Engine index of each of the file's constituents (-1 if unknown, which the tool never writes). */
    private val engineIndex = IntArray(constituentNames.size) { AstroTide.index(constituentNames[it]) }

    /** The gauge whose tides hold at [lat]/[lng], or null if none is near enough. */
    fun nearest(lat: Double, lng: Double): TideGauge? {
        if (!lat.isFinite() || !lng.isFinite()) return null
        // About 0.1 degrees of latitude is beyond any reach: skips the distance sum for most.
        val band = MAX_REACH_KM / 110.0
        val lngBand = band / cos(Math.toRadians(lat)).coerceAtLeast(0.05)
        var best: TideGauge? = null
        var bestM = Double.MAX_VALUE
        for (g in gauges) {
            if (abs(g.lat - lat) > band) continue
            var dLng = abs(g.lng - lng)
            if (dLng > 180) dLng = 360 - dLng // across the 180° line
            if (dLng > lngBand) continue
            val m = NavGeo.distanceM(lat, lng, g.lat, g.lng)
            if (m <= g.reachM && m < bestM) {
                best = g
                bestM = m
            }
        }
        return best
    }

    /** The gauge's harmonic constants (amplitudes metres, phase lags degrees, the engine's convention). */
    fun constants(gauge: TideGauge): HarmonicConstants {
        val names = ArrayList<Int>()
        val amps = ArrayList<Double>()
        val phases = ArrayList<Double>()
        var pos = gauge.offset
        for (i in constituentNames.indices) {
            if (gauge.mask and (1L shl i) == 0L) continue
            val amp = unsignedShort(pos)
            val phase = unsignedShort(pos + 2)
            pos += 4
            if (engineIndex[i] < 0) continue
            names += engineIndex[i]
            amps += amp / 10000.0
            phases += phase / 100.0
        }
        return HarmonicConstants(names.toIntArray(), amps.toDoubleArray(), phases.toDoubleArray())
    }

    private fun unsignedShort(at: Int): Int = ((data[at].toInt() and 0xFF) shl 8) or (data[at + 1].toInt() and 0xFF)

    companion object {
        const val ASSET = "tides/ticon_gauges.bin"

        /** Shown with tides from a gauge, on the tide screen and the chart's credit line (CC BY 4.0 asks for the credit). */
        const val CREDIT = "TICON-4, Hart-Davis, Dettmering & Seitz (2025), CC BY 4.0"

        /** How far from a coastal gauge, and from a gauge up a river, its tides are used. */
        const val COASTAL_REACH_KM = 10.0
        const val RIVER_REACH_KM = 5.0
        private const val MAX_REACH_KM = COASTAL_REACH_KM

        private const val MAGIC = 0x54474931 // "TGI1"
        private const val VERSION = 1

        /** Reads the list from [input] and closes it. */
        fun read(input: InputStream): GaugeIndex = input.use { parse(it.readBytes()) }

        /** No gauges: used if the built-in list can't be read. */
        fun empty(): GaugeIndex = GaugeIndex(ByteArray(0), emptyList(), emptyList())

        fun parse(bytes: ByteArray): GaugeIndex {
            val counter = CountingStream(bytes)
            val d = DataInputStream(counter)
            if (d.readInt() != MAGIC || d.readInt() != VERSION) throw IOException("Not a tide gauge list")
            d.readUTF() // credit, for anyone reading the file
            val names = List(d.readUnsignedByte()) { d.readUTF() }
            if (names.size > 64) throw IOException("Tide gauge list is damaged")
            val sources = List(d.readUnsignedByte()) { d.readUTF() }
            val count = d.readInt()
            if (count !in 0..MAX_GAUGES) throw IOException("Tide gauge list is damaged")
            val gauges = ArrayList<TideGauge>(count)
            val country = ByteArray(3)
            for (id in 0 until count) {
                val name = d.readUTF()
                val lat = d.readInt() / 1e5
                val lng = d.readInt() / 1e5
                val river = d.readUnsignedByte() == 1
                d.readFully(country)
                val source = sources.getOrElse(d.readUnsignedByte()) { "" }
                val years = d.readShort().toInt()
                val lastYear = d.readShort().toInt()
                val mask = d.readLong()
                val offset = counter.position
                val present = java.lang.Long.bitCount(mask)
                if (d.skipBytes(4 * present) != 4 * present) throw IOException("Tide gauge list is cut short")
                gauges += TideGauge(id, name, lat, lng, river, String(country, Charsets.US_ASCII).trim(), source, years, lastYear, offset, mask)
            }
            return GaugeIndex(bytes, names, gauges)
        }

        private const val MAX_GAUGES = 100_000
    }

    /** A byte stream that says how far it has read. */
    private class CountingStream(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        val position: Int get() = pos
    }
}

/**
 * Tides at a built-in tide gauge ([GaugeIndex]), worked out on the phone from the
 * gauge's harmonic constants ([AstroTide]): no download, any date. Heights are metres
 * about the gauge's mean sea level, the way the Maritime Safety Queensland curves come.
 * Against official predictions at the same gauges (2026), highs and lows are typically
 * within 2 to 5 minutes (MSQ, LINZ, NOAA) and heights within a few cm; at some ports
 * where TICON's record goes back a century, 5 to 10 minutes.
 */
class GaugeTides(val index: GaugeIndex) {

    private val constants = ConcurrentHashMap<Int, HarmonicConstants>()
    private val lowest = ConcurrentHashMap<Int, Double>()

    fun constants(gauge: TideGauge): HarmonicConstants = constants.getOrPut(gauge.id) { index.constants(gauge) }

    /**
     * The tide from [fromMillis] to [toMillis], a height every [stepMillis], with its highs
     * and lows exact to the minute (TideCurve.extremes gives them as they are).
     */
    fun curve(gauge: TideGauge, fromMillis: Long, toMillis: Long, stepMillis: Long = 10 * 60_000L): TideCurve {
        require(stepMillis > 0 && toMillis >= fromMillis)
        val start = Math.floorDiv(fromMillis, stepMillis) * stepMillis
        val count = ((toMillis - start) / stepMillis).toInt() + 2
        val c = constants(gauge)
        val heights = AstroTide.heights(c, start, count, stepMillis)
        val times = LongArray(count) { start + it * stepMillis }
        return TideCurve(times, heights, AstroTide.extremes(c, start, times.last() + 1))
    }

    /** Highs and lows from [fromMillis] to [toMillis], metres about mean sea level. */
    fun extremes(gauge: TideGauge, fromMillis: Long, toMillis: Long): List<TideExtreme> =
        AstroTide.extremes(constants(gauge), fromMillis, toMillis)

    /**
     * Lowest Astronomical Tide at the gauge: the lowest tide over 19 years (2018 to 2036, a
     * whole nodal cycle), metres about mean sea level, so negative: LAT is this far below
     * mean sea level. Takes about a second on a phone the first time; kept after that.
     */
    fun lowestAstronomical(gauge: TideGauge): Double = lowest.getOrPut(gauge.id) { AstroTide.lowestAstronomical(constants(gauge)) }
}
