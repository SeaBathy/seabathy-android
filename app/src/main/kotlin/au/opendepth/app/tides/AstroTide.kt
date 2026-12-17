package au.opendepth.app.tides

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * A place's harmonic constants: for each constituent ([AstroTide.CONSTITUENTS] index),
 * its amplitude in metres and Greenwich phase lag in degrees, in NOAA's convention.
 */
class HarmonicConstants(
    val constituents: IntArray,
    val amplitudesM: DoubleArray,
    val phasesDeg: DoubleArray
) {
    init {
        require(constituents.size == amplitudesM.size && constituents.size == phasesDeg.size)
        require(constituents.all { it in AstroTide.CONSTITUENTS.indices })
    }

    val size: Int get() = constituents.size

    /** Amplitude of a constituent by name, metres; 0 if not there. */
    fun amplitude(name: String): Double {
        val i = constituents.indexOf(AstroTide.index(name))
        return if (i < 0) 0.0 else amplitudesM[i]
    }

    companion object {
        /** From names (NOAA's and TICON's spellings both work); a name the engine doesn't know is left out. */
        fun of(names: List<String>, amplitudesM: List<Double>, phasesDeg: List<Double>): HarmonicConstants {
            val keep = names.indices.filter { AstroTide.index(names[it]) >= 0 }
            return HarmonicConstants(
                IntArray(keep.size) { AstroTide.index(names[keep[it]]) },
                DoubleArray(keep.size) { amplitudesM[keep[it]] },
                DoubleArray(keep.size) { phasesDeg[keep[it]] }
            )
        }
    }
}

/**
 * Tide predictions from harmonic constants, the way official tide tables are made:
 * the height is the sum over the constituents of f·A·cos(V + u − G), where A and G
 * are the place's amplitude and Greenwich phase lag, V the constituent's
 * astronomical argument (from the mean longitudes of the moon, sun, lunar perigee,
 * moon's node and solar perigee, Meeus' formulas) and f and u the corrections for
 * the moon's 18.6-year nodal cycle (Schureman's formulas, as NOAA uses them;
 * compound and shallow-water constituents take their parents'). Arguments follow
 * NOAA's conventions, so NOAA's published constants (phase_GMT) work as they are,
 * except M1 ([M1_NOAA_SHIFT_DEG]).
 *
 * Checked against NOAA's own predictions from its constants for 13 US stations
 * (2026 and 2035): highs and lows typically within a minute (NOAA rounds to the
 * minute) and 1 cm when the nodal corrections are fixed at the middle of the year,
 * as NOAA does ([heights]' nodalAtMillis); worked out each day, the default and
 * slightly more exact, within about 3 minutes and 5 cm of NOAA's. Slack diurnal
 * tides (Gulf of Mexico) turn so slowly that the time of a turn can be 10 to 20
 * minutes from NOAA's with the height within 1 cm. Pure Kotlin, unit-tested.
 */
object AstroTide {

    /** The basic nodal corrections; other constituents take products of these. */
    enum class Nodal { M2, O1, K1, K2, J1, OO1, MF, MM, L2, M1 }

    /**
     * A constituent: its argument is [t]·T + [s]·s + [h]·h + [p]·p + [n]·N + [p1]·p1 + [offsetDeg],
     * with T the mean sun's hour angle plus 180° (Schureman's T). Its nodal factor f is the
     * product of [nodal]'s factors, each to the power |k|, and its phase u the sum of k·u.
     */
    class Constituent internal constructor(
        val name: String,
        internal val t: Int,
        internal val s: Int,
        internal val h: Int,
        internal val p: Int,
        internal val n: Int,
        internal val p1: Int,
        internal val offsetDeg: Double,
        internal val nodal: Array<Pair<Nodal, Double>> = emptyArray()
    ) {
        val degreesPerHour: Double = t * 15.0 + s * S_PER_HOUR + h * H_PER_HOUR + p * P_PER_HOUR + n * N_PER_HOUR + p1 * P1_PER_HOUR

        internal fun argumentDeg(a: DoubleArray): Double =
            t * a[0] + s * a[1] + h * a[2] + p * a[3] + n * a[4] + p1 * a[5] + offsetDeg
    }

    private const val HOUR_MS = 3_600_000L
    private const val DAY_MS = 86_400_000L
    private const val MINUTE_MS = 60_000L
    private const val CENTURY_HOURS = 36525.0 * 24.0
    private const val S_PER_CENTURY = 481267.88123421
    private const val H_PER_CENTURY = 36000.76983
    private const val P_PER_CENTURY = 4069.0137287
    private const val N_PER_CENTURY = -1934.136261
    private const val P1_PER_CENTURY = 1.71946
    private const val S_PER_HOUR = S_PER_CENTURY / CENTURY_HOURS
    private const val H_PER_HOUR = H_PER_CENTURY / CENTURY_HOURS
    private const val P_PER_HOUR = P_PER_CENTURY / CENTURY_HOURS
    private const val N_PER_HOUR = N_PER_CENTURY / CENTURY_HOURS
    private const val P1_PER_HOUR = P1_PER_CENTURY / CENTURY_HOURS
    private const val UNIX_EPOCH_JD = 2440587.5
    private const val J2000_JD = 2451545.0

    /** Schureman's obliquity of the ecliptic and inclination of the moon's orbit. */
    private val OMEGA = Math.toRadians(23.452)
    private val INCLINATION = Math.toRadians(5.145)

    /**
     * NOAA's M1 phase lags are this many degrees more than this engine's (M1 has no
     * agreed convention; fitted to NOAA's predictions for 2026, 2030 and 2035): take it
     * off NOAA's phase_GMT for M1.
     */
    const val M1_NOAA_SHIFT_DEG = 200.4

    /**
     * A high and a low closer together than this are a wobble on a stand of the tide, not
     * a tide: both are left out of [extremes], as official tables leave them out.
     */
    const val WOBBLE_MS = 90 * MINUTE_MS

    /** The first of the 19 years [lowestAstronomical] looks at by default: 1 January 2018 UTC. */
    const val LAT_FROM_MILLIS = 1_514_764_800_000L

    private fun c(name: String, t: Int, s: Int, h: Int, p: Int, n: Int, p1: Int, offset: Double, vararg nodal: Pair<Nodal, Double>) =
        Constituent(name, t, s, h, p, n, p1, offset, arrayOf(*nodal))

    private val BY_M2 = Nodal.M2 to 1.0

    /** Every constituent of TICON-4 and of NOAA's standard 37. */
    val CONSTITUENTS: List<Constituent> = listOf(
        // Long period
        c("SA", 0, 0, 1, 0, 0, 0, 0.0),
        c("SSA", 0, 0, 2, 0, 0, 0, 0.0),
        c("MM", 0, 1, 0, -1, 0, 0, 0.0, Nodal.MM to 1.0),
        c("MSF", 0, 2, -2, 0, 0, 0, 0.0, Nodal.M2 to -1.0),
        c("MF", 0, 2, 0, 0, 0, 0, 0.0, Nodal.MF to 1.0),
        c("MTM", 0, 3, 0, -1, 0, 0, 0.0, Nodal.MF to 1.0),
        c("MSQM", 0, 4, -2, 0, 0, 0, 0.0, Nodal.MF to 1.0),
        // Diurnal
        c("2Q1", 1, -4, 1, 2, 0, 0, 90.0, Nodal.O1 to 1.0),
        c("SIGMA1", 1, -4, 3, 0, 0, 0, 90.0, Nodal.O1 to 1.0),
        c("Q1", 1, -3, 1, 1, 0, 0, 90.0, Nodal.O1 to 1.0),
        c("RHO1", 1, -3, 3, -1, 0, 0, 90.0, Nodal.O1 to 1.0),
        c("O1", 1, -2, 1, 0, 0, 0, 90.0, Nodal.O1 to 1.0),
        c("M1", 1, -1, 1, 0, 0, 0, 90.0, Nodal.M1 to 1.0),
        c("P1", 1, 0, -1, 0, 0, 0, 90.0),
        c("S1", 1, 0, 0, 0, 0, 0, 0.0),
        c("K1", 1, 0, 1, 0, 0, 0, -90.0, Nodal.K1 to 1.0),
        c("J1", 1, 1, 1, -1, 0, 0, -90.0, Nodal.J1 to 1.0),
        c("OO1", 1, 2, 1, 0, 0, 0, -90.0, Nodal.OO1 to 1.0),
        // Semidiurnal
        c("EPS2", 2, -5, 4, 1, 0, 0, 0.0, BY_M2),
        c("2N2", 2, -4, 2, 2, 0, 0, 0.0, BY_M2),
        c("MU2", 2, -4, 4, 0, 0, 0, 0.0, BY_M2),
        c("3N2", 2, -3, 2, 0, 0, 0, 0.0, BY_M2),
        c("N2", 2, -3, 2, 1, 0, 0, 0.0, BY_M2),
        c("NU2", 2, -3, 4, -1, 0, 0, 0.0, BY_M2),
        c("MA2", 2, -2, 1, 0, 0, 0, 0.0, BY_M2),
        c("M2", 2, -2, 2, 0, 0, 0, 0.0, BY_M2),
        c("MB2", 2, -2, 3, 0, 0, 0, 0.0, BY_M2),
        c("MKS2", 2, -2, 4, 0, 0, 0, 0.0, BY_M2, Nodal.K2 to 1.0),
        c("LAMBDA2", 2, -1, 0, 1, 0, 0, 180.0, BY_M2),
        c("L2", 2, -1, 2, -1, 0, 0, 180.0, Nodal.L2 to 1.0),
        c("3L2", 2, -1, 2, 0, 0, 0, 180.0, BY_M2),
        c("T2", 2, 0, -1, 0, 0, 1, 0.0),
        c("S2", 2, 0, 0, 0, 0, 0, 0.0),
        c("R2", 2, 0, 1, 0, 0, -1, 180.0),
        c("K2", 2, 0, 2, 0, 0, 0, 0.0, Nodal.K2 to 1.0),
        c("2SM2", 2, 2, -2, 0, 0, 0, 0.0, Nodal.M2 to -1.0),
        // Terdiurnal
        c("2MK3", 3, -4, 3, 0, 0, 0, 90.0, Nodal.M2 to 2.0, Nodal.K1 to -1.0),
        c("M3", 3, -3, 3, 0, 0, 0, 0.0, Nodal.M2 to 1.5),
        c("MK3", 3, -2, 3, 0, 0, 0, -90.0, BY_M2, Nodal.K1 to 1.0),
        c("T3", 3, 0, -1, 0, 0, 1, 0.0),
        c("S3", 3, 0, 0, 0, 0, 0, 0.0),
        c("R3", 3, 0, 1, 0, 0, -1, 0.0),
        // Quarter-diurnal and shorter
        c("N4", 4, -6, 4, 2, 0, 0, 0.0, Nodal.M2 to 2.0),
        c("MN4", 4, -5, 4, 1, 0, 0, 0.0, Nodal.M2 to 2.0),
        c("M4", 4, -4, 4, 0, 0, 0, 0.0, Nodal.M2 to 2.0),
        c("MS4", 4, -2, 2, 0, 0, 0, 0.0, BY_M2),
        c("S4", 4, 0, 0, 0, 0, 0, 0.0),
        c("2MO5", 5, -6, 5, 0, 0, 0, 90.0, Nodal.M2 to 2.0, Nodal.O1 to 1.0),
        c("2MK5", 5, -4, 5, 0, 0, 0, -90.0, Nodal.M2 to 2.0, Nodal.K1 to 1.0),
        c("M6", 6, -6, 6, 0, 0, 0, 0.0, Nodal.M2 to 3.0),
        c("2MS6", 6, -4, 4, 0, 0, 0, 0.0, Nodal.M2 to 2.0),
        c("S6", 6, 0, 0, 0, 0, 0, 0.0),
        c("M8", 8, -8, 8, 0, 0, 0, 0.0, Nodal.M2 to 4.0)
    )

    /** Other spellings of constituent names (TICON's and NOAA's). */
    private val ALIASES = mapOf("SGM" to "SIGMA1", "SIG1" to "SIGMA1", "EP2" to "EPS2", "LAM2" to "LAMBDA2", "RHO" to "RHO1")

    private val BY_NAME: Map<String, Int> = CONSTITUENTS.indices.associateBy { CONSTITUENTS[it].name }

    /** Index in [CONSTITUENTS] of [name], or -1. */
    fun index(name: String): Int {
        val upper = name.trim().uppercase()
        return BY_NAME[ALIASES[upper] ?: upper] ?: -1
    }

    /**
     * T, s, h, p, N and p1 in degrees at [millis] (UTC) into [out]: the mean sun's hour angle
     * plus 180°, and the mean longitudes of the moon, sun, lunar perigee, the moon's
     * ascending node and the solar perigee (Meeus).
     */
    internal fun astronomical(millis: Long, out: DoubleArray) {
        val days = millis / DAY_MS.toDouble()
        val t = (days + UNIX_EPOCH_JD - J2000_JD) / 36525.0
        val t2 = t * t
        val t3 = t2 * t
        val t4 = t3 * t
        out[0] = 180.0 + 360.0 * (days - floor(days))
        out[1] = 218.3164477 + S_PER_CENTURY * t - 0.0015786 * t2 + t3 / 538841.0 - t4 / 65194000.0
        out[2] = 280.46646 + H_PER_CENTURY * t + 0.0003032 * t2
        out[3] = 83.3532465 + P_PER_CENTURY * t - 0.0103200 * t2 - t3 / 80053.0 + t4 / 18999000.0
        out[4] = 125.04452 + N_PER_CENTURY * t + 0.0020708 * t2 + t3 / 450000.0
        out[5] = 282.93735 + P1_PER_CENTURY * t + 0.00046 * t2
    }

    /** f and u (degrees) of each basic [Nodal] for the node and perigee in [a] (from [astronomical]). */
    internal fun basicNodal(a: DoubleArray, f: DoubleArray, u: DoubleArray) {
        val node = Math.toRadians(a[4])
        val perigee = Math.toRadians(a[3])
        val w = OMEGA
        val i = INCLINATION
        val bigI = acos(cos(i) * cos(w) - sin(i) * sin(w) * cos(node))
        val e1 = atan(cos(0.5 * (w - i)) / cos(0.5 * (w + i)) * tan(0.5 * node)) - 0.5 * node
        val e2 = atan(sin(0.5 * (w - i)) / sin(0.5 * (w + i)) * tan(0.5 * node)) - 0.5 * node
        val xi = wrap(-(e1 + e2))
        val nu = wrap(e1 - e2)
        val sinI = sin(bigI)
        val sin2I = sin(2 * bigI)
        val nuPrime = atan2(sin2I * sin(nu), sin2I * cos(nu) + 0.3347)
        val twoNuSecond = atan2(sinI * sinI * sin(2 * nu), sinI * sinI * cos(2 * nu) + 0.0727)
        val sw = sin(w)
        val si = sin(i)
        val ci4 = cos(0.5 * i).pow(4)
        val halfI = 0.5 * bigI

        f[Nodal.M2.ordinal] = cos(halfI).pow(4) / (cos(0.5 * w).pow(4) * ci4)
        u[Nodal.M2.ordinal] = 2 * xi - 2 * nu
        f[Nodal.O1.ordinal] = sinI * cos(halfI).pow(2) / (sw * cos(0.5 * w).pow(2) * ci4)
        u[Nodal.O1.ordinal] = 2 * xi - nu
        val k1Mean = 0.5023 * sin(2 * w) * (1 - 1.5 * si * si) + 0.1681
        f[Nodal.K1.ordinal] = sqrt(0.2523 * sin2I * sin2I + 0.1689 * sin2I * cos(nu) + 0.0283) / k1Mean
        u[Nodal.K1.ordinal] = -nuPrime
        val k2Mean = 0.5023 * sw * sw * (1 - 1.5 * si * si) + 0.0365
        f[Nodal.K2.ordinal] = sqrt(0.2523 * sinI.pow(4) + 0.0367 * sinI * sinI * cos(2 * nu) + 0.0013) / k2Mean
        u[Nodal.K2.ordinal] = -twoNuSecond
        f[Nodal.J1.ordinal] = sin2I / (sin(2 * w) * (1 - 1.5 * si * si))
        u[Nodal.J1.ordinal] = -nu
        f[Nodal.OO1.ordinal] = sinI * sin(halfI).pow(2) / (sw * sin(0.5 * w).pow(2) * ci4)
        u[Nodal.OO1.ordinal] = -2 * xi - nu
        f[Nodal.MF.ordinal] = sinI * sinI / (sw * sw * ci4)
        u[Nodal.MF.ordinal] = -2 * xi
        f[Nodal.MM.ordinal] = (2.0 / 3.0 - sinI * sinI) / ((2.0 / 3.0 - sw * sw) * (1 - 1.5 * si * si))
        u[Nodal.MM.ordinal] = 0.0
        // L2 and M1 depend on the perigee too (P = p − ξ).
        val bigP = perigee - xi
        val tanHalfI = tan(halfI)
        f[Nodal.L2.ordinal] = f[Nodal.M2.ordinal] * sqrt(1 - 12 * tanHalfI * tanHalfI * cos(2 * bigP) + 36 * tanHalfI.pow(4))
        u[Nodal.L2.ordinal] = 2 * xi - 2 * nu - atan2(sin(2 * bigP), 1.0 / (6.0 * tanHalfI * tanHalfI) - cos(2 * bigP))
        val cosI = cos(bigI)
        f[Nodal.M1.ordinal] = f[Nodal.O1.ordinal] *
            sqrt(0.25 + 1.5 * cosI * cos(2 * bigP) / sqrt(cos(halfI)) + 2.25 * cosI * cosI / cos(halfI).pow(4))
        u[Nodal.M1.ordinal] = xi - nu + atan2((5 * cosI - 1) * sin(bigP), (7 * cosI + 1) * cos(bigP))
        for (k in u.indices) u[k] = Math.toDegrees(u[k])
    }

    private fun wrap(radians: Double): Double = atan2(sin(radians), cos(radians))

    /** Height (metres about mean sea level) at [timeMillis]. */
    fun heightAt(constants: HarmonicConstants, timeMillis: Long): Double = heights(constants, timeMillis, 1, MINUTE_MS)[0]

    /**
     * [count] heights (metres about mean sea level) from [startMillis], one every
     * [stepMillis]. The arguments and nodal corrections are worked out exactly at the
     * start of each day (UTC) and the angles turned step by step within it, so a year a
     * minute apart or 19 years an hour apart take well under a second. The nodal
     * corrections are those of each day, or all those of [nodalAtMillis] if given (how
     * NOAA's tables are made: the middle of the year).
     */
    fun heights(
        constants: HarmonicConstants,
        startMillis: Long,
        count: Int,
        stepMillis: Long,
        nodalAtMillis: Long? = null
    ): DoubleArray {
        require(count >= 0 && stepMillis > 0)
        val n = constants.size
        val out = DoubleArray(count)
        val cons = Array(n) { CONSTITUENTS[constants.constituents[it]] }
        val amp = DoubleArray(n)
        val cs = DoubleArray(n)
        val sn = DoubleArray(n)
        val stepCos = DoubleArray(n)
        val stepSin = DoubleArray(n)
        for (i in 0 until n) {
            val step = Math.toRadians(cons[i].degreesPerHour * stepMillis / HOUR_MS.toDouble())
            stepCos[i] = cos(step)
            stepSin[i] = sin(step)
        }
        val args = DoubleArray(6)
        val f = DoubleArray(Nodal.entries.size)
        val u = DoubleArray(Nodal.entries.size)
        if (nodalAtMillis != null) {
            astronomical(nodalAtMillis, args)
            basicNodal(args, f, u)
        }
        var k = 0
        while (k < count) {
            val t = startMillis + k * stepMillis
            astronomical(t, args)
            if (nodalAtMillis == null) basicNodal(args, f, u)
            for (i in 0 until n) {
                val con = cons[i]
                var fi = 1.0
                var ui = 0.0
                for ((kind, power) in con.nodal) {
                    fi *= if (power == 1.0 || power == -1.0) f[kind.ordinal] else f[kind.ordinal].pow(abs(power))
                    ui += power * u[kind.ordinal]
                }
                val angle = Math.toRadians(con.argumentDeg(args) + ui - constants.phasesDeg[i])
                amp[i] = fi * constants.amplitudesM[i]
                cs[i] = cos(angle)
                sn[i] = sin(angle)
            }
            val nextDay = (Math.floorDiv(t, DAY_MS) + 1) * DAY_MS
            val end = minOf(count.toLong(), k + maxOf(1L, (nextDay - t + stepMillis - 1) / stepMillis)).toInt()
            while (k < end) {
                var height = 0.0
                for (i in 0 until n) {
                    height += amp[i] * cs[i]
                    val c = cs[i] * stepCos[i] - sn[i] * stepSin[i]
                    sn[i] = sn[i] * stepCos[i] + cs[i] * stepSin[i]
                    cs[i] = c
                }
                out[k++] = height
            }
        }
        return out
    }

    /**
     * Highs and lows from [fromMillis] to [toMillis], in time order: found on the heights a
     * minute apart, the time and height of each turn between the minutes from a parabola
     * through the three around it. Wobbles on a stand of the tide ([WOBBLE_MS]) are left out.
     */
    fun extremes(constants: HarmonicConstants, fromMillis: Long, toMillis: Long, nodalAtMillis: Long? = null): List<TideExtreme> {
        if (toMillis <= fromMillis) return emptyList()
        // A margin each side, so a wobble cut by either end is judged whole.
        val start = Math.floorDiv(fromMillis - 3 * HOUR_MS, MINUTE_MS) * MINUTE_MS
        val stop = toMillis + 3 * HOUR_MS
        val all = ArrayList<TideExtreme>()
        var day = start
        while (day < stop) {
            val minutes = (minOf(DAY_MS, stop - day) + MINUTE_MS - 1) / MINUTE_MS
            val h = heights(constants, day - MINUTE_MS, minutes.toInt() + 2, MINUTE_MS, nodalAtMillis)
            for (j in 1..minutes.toInt()) {
                val before = h[j] - h[j - 1]
                val after = h[j + 1] - h[j]
                val isHigh = before > 0 && after <= 0
                val isLow = before < 0 && after >= 0
                if (!isHigh && !isLow) continue
                val bend = h[j - 1] - 2 * h[j] + h[j + 1]
                val shift = if (bend == 0.0) 0.0 else (0.5 * (h[j - 1] - h[j + 1]) / bend).coerceIn(-0.5, 0.5)
                val time = day + (j - 1) * MINUTE_MS + Math.round(shift * MINUTE_MS)
                all += TideExtreme(time, h[j] - 0.25 * (h[j - 1] - h[j + 1]) * shift, isHigh)
            }
            day += minutes * MINUTE_MS
        }
        return withoutWobbles(all).filter { it.timeMillis in fromMillis until toMillis }
    }

    /** [extremes] less each high and low pair closer than [WOBBLE_MS], the closest first. */
    internal fun withoutWobbles(extremes: List<TideExtreme>): List<TideExtreme> {
        val out = extremes.toMutableList()
        while (true) {
            var best = -1
            var bestGap = WOBBLE_MS
            for (i in 0 until out.size - 1) {
                val gap = out[i + 1].timeMillis - out[i].timeMillis
                if (gap < bestGap) {
                    bestGap = gap
                    best = i
                }
            }
            if (best < 0) return out
            out.removeAt(best + 1)
            out.removeAt(best)
        }
    }

    /**
     * The lowest tide over [years] years from [fromMillis]: Lowest Astronomical Tide, metres
     * about mean sea level (negative: LAT is this far below mean sea level). Hourly first,
     * then a minute apart around the lowest lows. 19 years covers the moon's nodal cycle.
     */
    fun lowestAstronomical(constants: HarmonicConstants, fromMillis: Long = LAT_FROM_MILLIS, years: Int = 19): Double {
        val count = (years * 365.25 * 24).toInt()
        val hourly = heights(constants, fromMillis, count, HOUR_MS)
        val lows = (1 until count - 1).filter { hourly[it] <= hourly[it - 1] && hourly[it] < hourly[it + 1] }
            .sortedBy { hourly[it] }
            .take(LAT_CANDIDATES)
        var lowest = hourly.minOrNull() ?: 0.0
        for (i in lows) {
            lowest = minOf(lowest, heights(constants, fromMillis + (i - 1) * HOUR_MS, 121, MINUTE_MS).min())
        }
        return lowest
    }

    private const val LAT_CANDIDATES = 40
}
