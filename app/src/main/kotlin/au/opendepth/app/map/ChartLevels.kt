package au.opendepth.app.map

import au.opendepth.app.model.ChartColours
import au.opendepth.app.model.ChartFineLines
import au.opendepth.app.model.ChartSpec
import au.opendepth.app.nav.DepthUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * What a chart made from a depth layer draws ([ChartSpec]): the depths of
 * its contour lines, which of them are bold, and the colour of the water
 * between them, as AT5 Chart Maker's depth charts do. Every colour edge is
 * also a line, so the colours change exactly on the lines.
 *
 * Depths here are in the chart's unit, positive down (ground above the
 * depth file's zero is negative). Pure Kotlin, unit-tested on the JVM.
 */
object ChartLevels {

    /** A setting that cannot make a chart, with what to tell the user. */
    class SpecError(message: String) : IllegalArgumentException(message)

    /**
     * One contour line: its [depth], whether it is [bold] (shown at every
     * zoom), the [safety] contour, or [fine] (only shown zoomed in, with its
     * colour step, when the chart's fine lines wait for that).
     */
    class Level(val depth: Double, val bold: Boolean, val safety: Boolean, val fine: Boolean) {
        val label: String get() = ChartLevels.label(depth)
    }

    /** Water from [from] down to the next band's depth, in [colour] (0xRRGGBB), or left clear (null). The first band starts at minus infinity: ground above zero. */
    class ColourBand(val from: Double, val colour: Int?)

    /**
     * A whole chart: its lines shallowest first, the colour bands, and for a
     * chart whose fine lines appear only zoomed in, the bands on the bold
     * lines alone for zoomed out.
     */
    class Plan(val levels: List<Level>, val bands: List<ColourBand>, val zoomedOutBands: List<ColourBand>?)

    /** The colours a style draws with, besides the water. */
    class StyleColours(val land: Int, val drying: Int, val boldLine: Int, val fineLine: Int)

    const val SAFETY_LINE = 0x1E1E1E
    const val SHALLOW = 0xF2A0A0
    const val WHITE = 0xFFFFFF

    /** The most lines one chart takes. */
    const val MAX_LINES = 2000

    /** The most colour steps of a soft style: past this every other line gets one. */
    private const val MAX_STEPS = 40

    private const val EPS = 1e-6

    private val SOFT_RAMP = intArrayOf(0x20B4FC, 0x4CC2FC, 0x6ACCFC, 0x8AD2FC, 0xA2DAFC, 0xB6E2F8, 0xC8EAF8)
    private val SOFT_BLUE_RAMP = intArrayOf(0x4084D6, 0xDEEEFA)

    fun styleColours(colours: ChartColours): StyleColours = when (colours) {
        ChartColours.SOFT -> StyleColours(land = 0xFFEF73, drying = 0x9CCD00, boldLine = 0x404040, fineLine = 0xA8A8A8)
        ChartColours.PAPER -> StyleColours(land = 0xC9B97A, drying = 0x83B295, boldLine = 0x7D898C, fineLine = 0x7D898C)
        ChartColours.PAPER_DUSK -> StyleColours(land = 0x8F8457, drying = 0x6F977F, boldLine = 0x4A5254, fineLine = 0x5E686B)
        ChartColours.SOFT_BLUE -> StyleColours(land = 0xC9B97A, drying = 0x96C878, boldLine = 0x7D898C, fineLine = 0x9AA4A6)
        ChartColours.CUSTOM -> StyleColours(land = 0xC9B97A, drying = 0x83B295, boldLine = 0x7D898C, fineLine = 0x7D898C)
    }

    // ---------------------------------------------------------------- the lines

    /**
     * The auto spacing in [unit]: a line every metre (5 ft, 1 fm) in the
     * shallows, wider in deep water.
     */
    fun autoStep(unit: DepthUnit): Double = when (unit) {
        DepthUnit.METRES -> 1.0
        DepthUnit.FEET -> 5.0
        DepthUnit.FATHOMS -> 1.0
    }

    /**
     * Past each depth, a spacing is at least this wide, as on a paper chart
     * (5 m past 50 m, 10 m past 200 m, 50 m past 500 m, 100 m past 1000 m),
     * as round numbers of [unit].
     */
    private fun widening(unit: DepthUnit): List<Pair<Double, Double>> = when (unit) {
        DepthUnit.METRES -> listOf(50.0 to 5.0, 200.0 to 10.0, 500.0 to 50.0, 1000.0 to 100.0)
        DepthUnit.FEET -> listOf(150.0 to 20.0, 600.0 to 50.0, 1500.0 to 100.0, 3000.0 to 500.0)
        DepthUnit.FATHOMS -> listOf(25.0 to 2.0, 100.0 to 5.0, 250.0 to 20.0, 500.0 to 50.0)
    }

    /** What the lines setting holds: a spacing, a list of depths, or neither (null, for an empty or unreadable entry). */
    sealed class LinesSetting {
        class Every(val step: Double) : LinesSetting()
        class Depths(val depths: List<Double>) : LinesSetting()
    }

    /** Reads "auto", "5" or "2, 5, 10, 20" (spaces or semicolons work too; "m" and "ft" are ignored). */
    fun readLines(text: String, unit: DepthUnit): LinesSetting {
        val cleaned = text.trim().lowercase(Locale.ROOT)
        if (cleaned.isEmpty() || cleaned == ChartSpec.AUTO) return LinesSetting.Every(autoStep(unit))
        val parts = cleaned.split(',', ';', ' ', '\n', '\t').map { it.trim().trimEnd('m', 'f', 't', ' ') }.filter { it.isNotEmpty() }
        val numbers = parts.map { it.toDoubleOrNull() ?: throw SpecError("Lines every: type a number, a list such as 2, 5, 10, or auto") }
        if (numbers.any { !it.isFinite() || it < 0 }) throw SpecError("Lines every: depths must be 0 or more")
        if (numbers.size == 1) {
            if (!(numbers[0] > 0)) throw SpecError("Lines every: the spacing must be more than 0")
            return LinesSetting.Every(numbers[0])
        }
        return LinesSetting.Depths(numbers.distinctBy { Math.round(it * 1000) }.sorted())
    }

    /**
     * The depths of the contour lines [spec] asks for, over water down to
     * [deepest], shallowest first, within the line depths. Throws
     * [SpecError] for a setting that cannot be read or makes too many.
     */
    fun lineDepths(spec: ChartSpec, deepest: Double): List<Double> {
        if (!(deepest > 0)) return emptyList()
        val wanted = when (val setting = readLines(spec.lines, spec.unit)) {
            is LinesSetting.Depths -> setting.depths.filter { it > 0 && it <= deepest }
            is LinesSetting.Every -> spaced(setting.step, deepest, if (spec.widerInDeep) widening(spec.unit) else emptyList())
        }
        val from = spec.linesFrom
        val to = if (spec.linesTo > 0) spec.linesTo else Double.POSITIVE_INFINITY
        val inRange = wanted.filter { it >= from - EPS && it <= to + EPS }
        if (inRange.size > MAX_LINES) {
            throw SpecError("That makes ${inRange.size} lines. Pick a wider spacing or fewer line depths (at most $MAX_LINES)")
        }
        return inRange
    }

    /** Every multiple of [step] down to [deepest], the spacing at least [widening]'s past each of its depths. */
    private fun spaced(step: Double, deepest: Double, widening: List<Pair<Double, Double>>): List<Double> {
        val out = ArrayList<Double>()
        // (down to, spacing): the spacing asked for in the shallows, then at least each wider one.
        val bands = ArrayList<Pair<Double, Double>>()
        var spacing = step
        for ((past, atLeast) in widening) {
            bands += past to spacing
            spacing = max(step, atLeast)
        }
        bands += Double.POSITIVE_INFINITY to spacing
        var from = 0.0
        for ((to, every) in bands) {
            if (from >= deepest) break
            val end = min(to, deepest)
            var k = ceil((from + EPS) / every).toLong()
            while (true) {
                val v = round(k * every * 1e6) / 1e6
                if (v > end + EPS) break
                if (out.isEmpty() || v > out.last() + EPS) out += v
                if (out.size > MAX_LINES * 4) {
                    throw SpecError("That makes too many lines. Pick a wider spacing or fewer line depths (at most $MAX_LINES)")
                }
                k++
            }
            from = to
        }
        return out
    }

    /** The spacing used at [depth] for a spacing of [step]: wider in deep water. */
    private fun spacingAt(depth: Double, step: Double, spec: ChartSpec): Double {
        if (!spec.widerInDeep) return step
        var spacing = step
        for ((past, atLeast) in widening(spec.unit)) if (depth > past + EPS) spacing = max(step, atLeast)
        return spacing
    }

    private fun isMultiple(value: Double, of: Double): Boolean {
        if (!(of > 0)) return false
        val q = value / of
        return abs(q - round(q)) < 1e-6
    }

    // ---------------------------------------------------------------- the whole chart

    /**
     * The chart [spec] makes of water from [shallowest] (negative where
     * the depth file has ground above zero) to [deepest].
     */
    fun plan(spec: ChartSpec, shallowest: Double, deepest: Double): Plan {
        val hasLand = shallowest < 0
        val lines = lineDepths(spec, deepest)
        val setting = readLines(spec.lines, spec.unit)
        fun bold(depth: Double): Boolean = when (setting) {
            // A list is the depths the user wants: all of them bold.
            is LinesSetting.Depths -> true
            is LinesSetting.Every -> depth <= EPS || isMultiple(depth, spec.boldEvery) ||
                spacingAt(depth, setting.step, spec) >= spec.boldEvery - EPS
        }
        val bands = if (spec.areas) colourBands(spec, lines, hasLand) else emptyList()
        val fineWait = spec.fineLines != ChartFineLines.ALWAYS && lines.any { !bold(it) }
        val zoomedOut = if (fineWait && spec.areas) colourBands(spec, lines.filter { bold(it) }, hasLand) else null

        fun key(depth: Double) = Math.round(depth * 1e4)
        val depths = java.util.TreeMap<Long, Double>()
        fun put(depth: Double) {
            if (depth >= -EPS && depth <= deepest + EPS) depths[key(depth)] = depth
        }
        lines.forEach(::put)
        if (hasLand) put(0.0)
        if (spec.safetyDepth > 0) put(spec.safetyDepth)
        for (b in bands) if (b.from.isFinite()) put(b.from)
        zoomedOut?.forEach { b -> if (b.from.isFinite()) put(b.from) }

        val lineKeys = lines.map(::key).toHashSet()
        // Colour edges zoomed out (the drying line, the ends of a highlight, the bold lines) show at every zoom.
        val zoomedOutEdges = zoomedOut.orEmpty().filter { it.from.isFinite() }.map { key(it.from) }.toHashSet()
        val levels = depths.values.map { depth ->
            val safety = spec.safetyDepth > 0 && abs(depth - spec.safetyDepth) < EPS
            val isBold = bold(depth)
            val fine = fineWait && key(depth) in lineKeys && !isBold && !safety && key(depth) !in zoomedOutEdges
            Level(depth, isBold, safety, fine)
        }
        return Plan(levels, bands, zoomedOut)
    }

    // ---------------------------------------------------------------- the colours

    /** The colour of water at [depth] (minus for ground above zero), or null where it is left clear. */
    fun colourAt(bands: List<ColourBand>, depth: Double): Int? {
        var colour: Int? = null
        for (b in bands) {
            if (b.from <= depth) colour = b.colour else break
        }
        return colour
    }

    /**
     * The colour bands for [spec] with contour lines at [lines]: ground,
     * the drying strip, the style's water bands, then the safety depth and
     * the highlighted range on top, and water outside the line depths left
     * clear when asked. Neighbouring bands of one colour are joined.
     */
    fun colourBands(spec: ChartSpec, lines: List<Double>, hasLand: Boolean): List<ColourBand> {
        val style = styleColours(spec.colours)
        val custom = if (spec.colours == ChartColours.CUSTOM) parseCustom(spec.customColours) else null
        val dry = spec.dryingStrip.coerceAtLeast(0.0)
        val waterFrom = dry
        val bands = ArrayList<ColourBand>()
        bands += ColourBand(Double.NEGATIVE_INFINITY, if (spec.land && hasLand) style.land else null)
        if (dry > EPS) bands += ColourBand(0.0, custom?.first ?: style.drying)

        when (spec.colours) {
            ChartColours.SOFT, ChartColours.SOFT_BLUE -> {
                val whiteEdge = lines.firstOrNull { it >= spec.whiteFrom - EPS && it > waterFrom + EPS }
                var steps = listOf(waterFrom) + lines.filter { it > waterFrom + EPS && (whiteEdge == null || it < whiteEdge - EPS) }
                while (steps.size > MAX_STEPS) steps = steps.filterIndexed { i, _ -> i % 2 == 0 }
                val soft = spec.colours == ChartColours.SOFT
                val ramp = if (soft) SOFT_RAMP else SOFT_BLUE_RAMP
                val last = steps.last().coerceAtLeast(EPS)
                steps.forEachIndexed { i, s ->
                    val t = when {
                        steps.size <= 1 -> 0.0
                        soft -> i.toDouble() / (steps.size - 1)
                        else -> sqrt(max(0.0, s) / last)
                    }
                    bands += ColourBand(s, rampColour(ramp, t))
                }
                if (whiteEdge != null) bands += ColourBand(whiteEdge, WHITE)
            }
            else -> {
                val water = when (spec.colours) {
                    ChartColours.PAPER -> paperBands(spec.unit, dusk = false)
                    ChartColours.PAPER_DUSK -> paperBands(spec.unit, dusk = true)
                    else -> custom?.second ?: emptyList()
                }
                if (water.isEmpty()) throw SpecError("Custom colours: add at least one depth and colour, such as 0:73B6EF")
                // Bands starting in the drying strip start where it ends instead; of those only the deepest is kept.
                val starting = water.lastOrNull { it.first <= waterFrom + EPS } ?: water.first()
                bands += ColourBand(waterFrom, starting.second)
                water.filter { it.first > waterFrom + EPS }.forEach { bands += ColourBand(it.first, it.second) }
            }
        }

        fun split(at: Double) {
            var k = -1
            for (i in bands.indices) if (bands[i].from <= at + EPS) k = i
            if (k < 0) return
            if (abs(bands[k].from - at) > EPS) bands.add(k + 1, ColourBand(at, bands[k].colour))
        }
        fun recolour(from: Double, to: Double, colour: Int?) {
            for (i in bands.indices) {
                val b = bands[i]
                if (b.from >= from - EPS && b.from < to - EPS) bands[i] = ColourBand(b.from, colour)
            }
        }

        val safety = spec.safetyDepth
        if (safety > waterFrom + EPS) {
            split(waterFrom)
            split(safety)
            recolour(waterFrom, safety, SHALLOW)
        }
        val a = max(spec.highlightFrom, waterFrom)
        val b = spec.highlightTo
        if (b > a + EPS) {
            split(a)
            split(b)
            recolour(a, b, spec.highlightColour)
        }
        if (spec.onlyWithinLines && lines.isNotEmpty()) {
            // Water shallower than the shallowest line (but not the drying strip) and deeper than the deepest is
            // left clear: each only when the line depths stop short of it.
            if (spec.linesFrom > 0) {
                val lo = max(lines.first(), waterFrom)
                split(lo)
                recolour(waterFrom, lo, null)
            }
            if (spec.linesTo > 0) {
                val hi = lines.last()
                split(hi)
                recolour(hi, Double.POSITIVE_INFINITY, null)
            }
        }

        // One band per colour run.
        val merged = ArrayList<ColourBand>()
        for (band in bands) {
            if (merged.isNotEmpty() && merged.last().colour == band.colour) continue
            merged += band
        }
        return merged
    }

    /** The paper chart (S-52) water bands, in [unit]: 0, 2, 5 and 10 m (0, 6, 18, 30 ft; 0, 1, 3, 5 fm). */
    private fun paperBands(unit: DepthUnit, dusk: Boolean): List<Pair<Double, Int>> {
        val depths = when (unit) {
            DepthUnit.METRES -> doubleArrayOf(0.0, 2.0, 5.0, 10.0)
            DepthUnit.FEET -> doubleArrayOf(0.0, 6.0, 18.0, 30.0)
            DepthUnit.FATHOMS -> doubleArrayOf(0.0, 1.0, 3.0, 5.0)
        }
        val colours = if (dusk) intArrayOf(0x629ACB, 0x81A8CE, 0x9EB5C0, 0xB4C7CA) else intArrayOf(0x73B6EF, 0x98C5F2, 0xBAD5E1, 0xD4EAEE)
        return depths.indices.map { depths[it] to colours[it] }
    }

    /**
     * Custom colours, "min:83B295, 0:73B6EF, 2:98C5F2" (start depth :
     * RRGGBB; min is the drying strip): the drying colour, if given, and the
     * water bands, shallowest first.
     */
    fun parseCustom(text: String): Pair<Int?, List<Pair<Double, Int>>> {
        var drying: Int? = null
        val water = ArrayList<Pair<Double, Int>>()
        for (raw in text.split(',', ';', '\n')) {
            val item = raw.trim()
            if (item.isEmpty()) continue
            val colon = item.indexOf(':')
            if (colon < 0) throw SpecError("Custom colours: write each as depth:colour, such as 2:98C5F2")
            val depthText = item.substring(0, colon).trim().lowercase(Locale.ROOT)
            val colourText = item.substring(colon + 1).trim().removePrefix("#")
            if (colourText.length != 6 || colourText.any { Character.digit(it, 16) < 0 }) {
                throw SpecError("Custom colours: '$colourText' should be 6 letters and digits, such as 98C5F2")
            }
            val colour = colourText.toInt(16)
            if (depthText == "min") {
                drying = colour
            } else {
                val depth = depthText.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }
                    ?: throw SpecError("Custom colours: '$depthText' is not a depth")
                water += depth to colour
            }
        }
        if (water.size > 30) throw SpecError("Custom colours: at most 30 depths")
        return drying to water.sortedBy { it.first }.distinctBy { Math.round(it.first * 1000) }
    }

    private fun rampColour(ramp: IntArray, t: Double): Int {
        if (ramp.size == 1) return ramp[0]
        val f = t.coerceIn(0.0, 1.0) * (ramp.size - 1)
        val a = min(ramp.size - 2, floor(f).toInt())
        val u = f - a
        var colour = 0
        for (shift in intArrayOf(16, 8, 0)) {
            val x = (ramp[a] shr shift) and 0xFF
            val y = (ramp[a + 1] shr shift) and 0xFF
            colour = colour or ((x + (y - x) * u).roundToInt().coerceIn(0, 255) shl shift)
        }
        return colour
    }

    // ---------------------------------------------------------------- labels

    /** A depth as it is written on the chart: "5", "1.5", "0.25". */
    fun label(depth: Double): String {
        val rounded = round(depth * 100) / 100
        if (abs(rounded - round(rounded)) < 1e-9) return round(rounded).toLong().toString()
        return String.format(Locale.US, "%.2f", rounded).trimEnd('0').trimEnd('.')
    }

    /**
     * A spot sounding as it is written: to a tenth under 31 (as on paper
     * charts), whole above, always rounded to the shallower side.
     */
    fun soundingLabel(depth: Double): String {
        if (depth < 31) {
            val tenths = floor(depth * 10 + 1e-6) / 10
            return if (abs(tenths - round(tenths)) < 1e-9) round(tenths).toLong().toString()
            else String.format(Locale.US, "%.1f", tenths)
        }
        return floor(depth + 1e-6).toLong().toString()
    }

    /** A colour as the chart's data writes it: "#RRGGBB". */
    fun hex(colour: Int): String = String.format(Locale.US, "#%06X", colour and 0xFFFFFF)
}
