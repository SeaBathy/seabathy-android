package au.opendepth.app.map

import android.content.Context
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.tan

/**
 * Australia's coastline for charts: Geoscience Australia's GEODATA COAST
 * 100K (CC BY 4.0), packed as AT5 Chart Maker packs it (`.land`, see
 * AT5-Chart-Maker/tools/make_land.py). A chart draws its land and shore from
 * this rather than from the depth file's own heights, whose land, built from
 * coarse models, comes out in blocks.
 *
 * Points are kept as Web Mercator world coordinates (0 to 1 across and down),
 * in doubles, ready to be put on a tile. Parsing is plain Kotlin and
 * unit-tested; [load] reads the bundled file once.
 */
object Coastline {

    const val ASSET = "coastlines/australia_coast.land"
    const val CREDIT = "Coastline © Commonwealth of Australia (Geoscience Australia), CC BY 4.0"

    /** One ring of a land polygon (an outline or a hole), in world coordinates, with its box in degrees. */
    class Ring(val x: DoubleArray, val y: DoubleArray, val west: Double, val south: Double, val east: Double, val north: Double)

    class Data(val rings: List<Ring>) {
        /** The rings whose box meets the box [west]..[east], [south]..[north] (degrees). */
        fun near(west: Double, south: Double, east: Double, north: Double): List<Ring> =
            rings.filter { it.east >= west && it.west <= east && it.north >= south && it.south <= north }

        /** Whether world point ([wx], [wy]) is on land: inside an odd number of [among]'s rings. */
        fun isLand(wx: Double, wy: Double, among: List<Ring> = rings): Boolean {
            var inside = false
            for (r in among) {
                val xs = r.x
                val ys = r.y
                var j = xs.size - 1
                for (i in xs.indices) {
                    if ((ys[i] > wy) != (ys[j] > wy) && wx < (xs[j] - xs[i]) * (wy - ys[i]) / (ys[j] - ys[i]) + xs[i]) {
                        inside = !inside
                    }
                    j = i
                }
            }
            return inside
        }
    }

    @Volatile
    private var cached: Data? = null

    /** The bundled coastline, read on first use (call off the main thread); null if it can't be read. */
    fun load(context: Context): Data? {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val data = runCatching { context.applicationContext.assets.open(ASSET).use { parse(it.readBytes()) } }.getOrNull()
            cached = data
            return data
        }
    }

    fun worldX(lng: Double): Double = (lng + 180.0) / 360.0

    fun worldY(lat: Double): Double {
        val clamped = lat.coerceIn(-85.0, 85.0)
        val r = Math.toRadians(clamped)
        return (1.0 - ln(tan(PI / 4 + r / 2)) / PI) / 2.0
    }

    /** Reads a `.land` file: "S2ALAND1", a count, then per polygon its box, and its rings as zigzag varint steps of 1e-7 degrees. */
    fun parse(bytes: ByteArray): Data {
        require(bytes.size >= 12 && String(bytes, 0, 8, Charsets.US_ASCII) == "S2ALAND1") { "not a coastline file" }
        var pos = 8
        fun int32(): Int {
            val v = (bytes[pos].toInt() and 0xFF) or ((bytes[pos + 1].toInt() and 0xFF) shl 8) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 16) or ((bytes[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4
            return v
        }
        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                val b = bytes[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b < 0x80) return result
                shift += 7
            }
        }
        fun unzigzag(v: Long): Long = (v ushr 1) xor -(v and 1)
        val count = int32()
        val rings = ArrayList<Ring>()
        repeat(count) {
            val west = int32() / 1e7
            val south = int32() / 1e7
            val east = int32() / 1e7
            val north = int32() / 1e7
            val payload = int32()
            val end = pos + payload
            val ringCount = varint().toInt()
            repeat(ringCount) {
                val n = varint().toInt()
                val xs = DoubleArray(n)
                val ys = DoubleArray(n)
                var lon = 0L
                var lat = 0L
                var rw = Double.POSITIVE_INFINITY
                var re = Double.NEGATIVE_INFINITY
                var rs = Double.POSITIVE_INFINITY
                var rn = Double.NEGATIVE_INFINITY
                for (i in 0 until n) {
                    lon += unzigzag(varint())
                    lat += unzigzag(varint())
                    val lng = lon / 1e7
                    val la = lat / 1e7
                    xs[i] = worldX(lng)
                    ys[i] = worldY(la)
                    if (lng < rw) rw = lng
                    if (lng > re) re = lng
                    if (la < rs) rs = la
                    if (la > rn) rn = la
                }
                if (n >= 3) rings += Ring(xs, ys, rw, rs, re, rn)
            }
            pos = end
            check(west <= east && south <= north) { "bad polygon box" }
        }
        return Data(rings)
    }
}
