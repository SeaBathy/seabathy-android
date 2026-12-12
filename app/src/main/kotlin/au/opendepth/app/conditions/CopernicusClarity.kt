package au.opendepth.app.conditions

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.Inflater
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.tan

/**
 * Water clarity from the E.U. Copernicus Marine Service's gap-free daily ocean colour
 * (OCEANCOLOUR_GLO_BGC_L4_NRT_009_102, about 4 km): several satellites merged, with the
 * gaps clouds leave filled in, so every bit of sea has a value every day, as NOAA's S-NPP
 * pictures seemed to before that satellite ended in November 2026. Its Secchi depth (ZSD)
 * is the visibility the app shows.
 *
 * Read from the service's open map tiles, asked for in a plain grey scale whose shade gives
 * the value back: checked against the service's own point values in December 2026, within
 * about 0.3 m. Land comes back clear.
 */
object CopernicusClarity {
    const val HOST = "wmts.marine.copernicus.eu"
    private const val LAYER =
        "OCEANCOLOUR_GLO_BGC_L4_NRT_009_102/cmems_obs-oc_glo_bgc-transp_nrt_l4-gapfree-multi-4km_P1D_202311/ZSD"
    private const val STYLE = "cmap:gray,range:0/50"

    /** Visibility for a grey level: fitted to the service's point values (21 points, worst 0.32 m out). */
    const val METRES_PER_LEVEL = 0.21177
    const val METRES_AT_ZERO = 0.9886

    /** Finer tiles than this add nothing to 4 km data. */
    private const val MAX_ZOOM = 7
    private const val MAX_TILES = 12

    /** How far back to look for the newest day: it usually comes out a day or two late. */
    const val DAYS_BACK = 6

    /** Points a side, at most, and the finest spacing (the data's own, about 4 km). */
    private const val SIDE = 120
    private const val STEP_DEG = 1.0 / 24
    private const val DAY_MS = 86_400_000L
    private const val TILE = 256

    fun tileUrl(z: Int, x: Int, y: Int, dayMillis: Long): String {
        val day = java.time.Instant.ofEpochMilli(dayMillis).toString().substring(0, 10)
        return "https://$HOST/teroWmts?SERVICE=WMTS&VERSION=1.0.0&REQUEST=GetTile&FORMAT=image/png" +
            "&LAYER=$LAYER&STYLE=${STYLE.replace(":", "%3A").replace(",", "%2C").replace("/", "%2F")}" +
            "&TILEMATRIXSET=EPSG:3857&TILEMATRIX=$z&TILEROW=$y&TILECOL=$x&TIME=${day}T00:00:00.000Z"
    }

    fun tileX(lng: Double, z: Int): Double = (lng + 180.0) / 360.0 * (1 shl z)

    fun tileY(lat: Double, z: Int): Double {
        val l = lat.coerceIn(-85.0, 85.0)
        return (1 - asinh(tan(Math.toRadians(l))) / PI) / 2 * (1 shl z)
    }

    /** The finest zoom whose tiles over the area number at most [MAX_TILES]. */
    fun zoomFor(south: Double, west: Double, north: Double, east: Double): Int {
        for (z in MAX_ZOOM downTo 0) {
            val nx = floor(tileX(east, z)).toInt() - floor(tileX(west, z)).toInt() + 1
            val ny = floor(tileY(south, z)).toInt() - floor(tileY(north, z)).toInt() + 1
            if (nx * ny <= MAX_TILES) return z
        }
        return 0
    }

    /** Visibility in metres for a pixel; NaN for land and no data (clear). */
    fun metres(argb: Int): Float {
        if ((argb ushr 24) < 128) return Float.NaN
        val grey = (((argb shr 16) and 0xFF) + ((argb shr 8) and 0xFF) + (argb and 0xFF)) / 3.0
        return (grey * METRES_PER_LEVEL + METRES_AT_ZERO).toFloat()
    }

    /**
     * The newest day's picture over the area, as Kd490 (the app's measure of clarity, so the
     * visibility shown is this Secchi depth). [fetch] gets a tile's bytes, failing for a day
     * the service doesn't have.
     */
    fun picture(south: Double, west: Double, north: Double, east: Double, now: Long, fetch: (String) -> ByteArray): SatelliteGrid {
        val s = (south - STEP_DEG).coerceAtLeast(-85.0)
        val n = (north + STEP_DEG).coerceAtMost(85.0)
        val w = (west - STEP_DEG).coerceAtLeast(-180.0)
        val e = (east + STEP_DEG).coerceAtMost(180.0)
        val z = zoomFor(s, w, n, e)
        val x0 = floor(tileX(w, z)).toInt()
        val x1 = floor(tileX(e, z)).toInt().coerceAtMost((1 shl z) - 1)
        val y0 = floor(tileY(n, z)).toInt()
        val y1 = floor(tileY(s, z)).toInt().coerceAtMost((1 shl z) - 1)

        // The newest day there is: a day not out yet is refused.
        val today = now / DAY_MS * DAY_MS
        var day = -1L
        var first: Png? = null
        var refusal: IOException? = null
        for (back in 0..DAYS_BACK) {
            val d = today - back * DAY_MS
            try {
                first = Png.decode(fetch(tileUrl(z, x0, y0, d)))
                day = d
                break
            } catch (e: java.net.SocketTimeoutException) {
                throw e
            } catch (e: java.net.ConnectException) {
                throw e
            } catch (e: IOException) {
                refusal = e
            }
        }
        if (first == null) throw refusal ?: IOException("Copernicus has no water clarity for the last $DAYS_BACK days")

        val tiles = HashMap<Long, Png>()
        tiles[key(x0, y0)] = first
        for (y in y0..y1) for (x in x0..x1) {
            if (x == x0 && y == y0) continue
            tiles[key(x, y)] = Png.decode(fetch(tileUrl(z, x, y, day)))
        }

        val step = max(STEP_DEG, max(n - s, e - w) / SIDE)
        val lats = DoubleArray(((n - s) / step).toInt() + 1) { s + it * step }
        val lngs = DoubleArray(((e - w) / step).toInt() + 1) { w + it * step }
        val grid = GeoGrid(lats, lngs)
        val values = FloatArray(grid.size) { Float.NaN }
        var any = false
        for (r in lats.indices) {
            val py = tileY(lats[r], z) * TILE
            val ty = floor(py / TILE).toInt()
            for (c in lngs.indices) {
                val px = tileX(lngs[c], z) * TILE
                val tx = floor(px / TILE).toInt()
                val tile = tiles[key(tx, ty)] ?: continue
                val i = (px - tx * TILE).toInt().coerceIn(0, tile.width - 1)
                val j = (py - ty * TILE).toInt().coerceIn(0, tile.height - 1)
                val m = metres(tile.pixels[j * tile.width + i])
                if (m > 0f) {
                    values[grid.index(r, c)] = (WaterClarity.SECCHI_FACTOR / m).toFloat()
                    any = true
                }
            }
        }
        if (!any) throw ConditionsClient.NoDataException("Copernicus has no water clarity here (land)")
        // Each day's picture is the mean of that day.
        return SatelliteGrid(SatelliteKind.WATER_CLARITY, grid, day + DAY_MS / 2, values)
    }

    private fun key(x: Int, y: Int) = x.toLong() shl 32 or (y.toLong() and 0xFFFFFFFFL)

    /** A PNG as ARGB pixels: 8-bit grey, grey and alpha, RGB, RGBA or palette, not interlaced. */
    class Png(val width: Int, val height: Int, val pixels: IntArray) {
        companion object {
            fun decode(bytes: ByteArray): Png {
                val sig = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
                if (bytes.size < 8 || !bytes.copyOfRange(0, 8).contentEquals(sig)) throw IOException("not a PNG")
                var width = 0
                var height = 0
                var depth = 0
                var type = 0
                var palette = IntArray(0)
                var alphas = ByteArray(0)
                val data = ByteArrayOutputStream()
                var at = 8
                while (at + 8 <= bytes.size) {
                    val len = int(bytes, at)
                    val name = String(bytes, at + 4, 4, Charsets.US_ASCII)
                    val body = at + 8
                    if (len < 0 || body + len > bytes.size) throw IOException("cut-off PNG")
                    when (name) {
                        "IHDR" -> {
                            width = int(bytes, body)
                            height = int(bytes, body + 4)
                            depth = bytes[body + 8].toInt() and 0xFF
                            type = bytes[body + 9].toInt() and 0xFF
                            if (bytes[body + 12].toInt() != 0) throw IOException("interlaced PNG")
                        }
                        "PLTE" -> palette = IntArray(len / 3) { k ->
                            val p = body + k * 3
                            (0xFF shl 24) or ((bytes[p].toInt() and 0xFF) shl 16) or ((bytes[p + 1].toInt() and 0xFF) shl 8) or (bytes[p + 2].toInt() and 0xFF)
                        }
                        "tRNS" -> alphas = bytes.copyOfRange(body, body + len)
                        "IDAT" -> data.write(bytes, body, len)
                        "IEND" -> break
                    }
                    at = body + len + 4
                }
                if (depth != 8 || width <= 0 || height <= 0) throw IOException("unsupported PNG")
                val channels = when (type) { 0 -> 1; 2 -> 3; 3 -> 1; 4 -> 2; 6 -> 4; else -> throw IOException("unsupported PNG") }
                val stride = width * channels
                val raw = ByteArray((stride + 1) * height)
                val inflater = Inflater()
                try {
                    inflater.setInput(data.toByteArray())
                    var got = 0
                    while (got < raw.size && !inflater.finished()) {
                        val k = inflater.inflate(raw, got, raw.size - got)
                        if (k == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                        got += k
                    }
                    if (got < raw.size) throw IOException("cut-off PNG")
                } finally {
                    inflater.end()
                }
                val line = ByteArray(stride)
                val prev = ByteArray(stride)
                val pixels = IntArray(width * height)
                for (y in 0 until height) {
                    val f = raw[y * (stride + 1)].toInt()
                    val off = y * (stride + 1) + 1
                    for (i in 0 until stride) {
                        val x = raw[off + i].toInt() and 0xFF
                        val a = if (i >= channels) line[i - channels].toInt() and 0xFF else 0
                        val b = prev[i].toInt() and 0xFF
                        val c = if (i >= channels) prev[i - channels].toInt() and 0xFF else 0
                        val v = when (f) {
                            0 -> x
                            1 -> x + a
                            2 -> x + b
                            3 -> x + (a + b) / 2
                            4 -> {
                                val p = a + b - c
                                val pa = kotlin.math.abs(p - a)
                                val pb = kotlin.math.abs(p - b)
                                val pc = kotlin.math.abs(p - c)
                                x + if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
                            }
                            else -> throw IOException("bad PNG filter")
                        }
                        line[i] = v.toByte()
                    }
                    for (px in 0 until width) {
                        val q = px * channels
                        fun u(k: Int) = line[q + k].toInt() and 0xFF
                        pixels[y * width + px] = when (type) {
                            0 -> (0xFF shl 24) or (u(0) * 0x010101)
                            4 -> (u(1) shl 24) or (u(0) * 0x010101)
                            2 -> (0xFF shl 24) or (u(0) shl 16) or (u(1) shl 8) or u(2)
                            6 -> (u(3) shl 24) or (u(0) shl 16) or (u(1) shl 8) or u(2)
                            else -> {
                                val idx = u(0)
                                val rgb = palette.getOrElse(idx) { 0 } and 0xFFFFFF
                                val alpha = if (idx < alphas.size) alphas[idx].toInt() and 0xFF else 0xFF
                                (alpha shl 24) or rgb
                            }
                        }
                    }
                    line.copyInto(prev)
                }
                return Png(width, height, pixels)
            }

            private fun int(b: ByteArray, at: Int) =
                ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)
        }
    }
}
