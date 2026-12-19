package au.opendepth.app.conditions

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.Inflater
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * Reading values from the E.U. Copernicus Marine Service's open map tiles (no login): a layer
 * asked for in a plain grey scale, whose shade gives the value back. Shared by water clarity
 * ([CopernicusClarity]), chlorophyll ([CopernicusChlorophyll]) and the ocean model's sea level ([CopernicusModel]).
 */
object CopernicusTiles {
    const val HOST = "wmts.marine.copernicus.eu"

    /**
     * Tiles asked for at once: the service is easily overloaded. Across the whole app, not only
     * within one [fetchTiles]: the pictures are fetched side by side (sea level and both current
     * parts of the model, chlorophyll and water clarity), each with its own few at once, so the
     * service is reached through [shared].
     */
    const val TILES_AT_ONCE = 3

    /** Tiles being fetched from the service right now, by every reader in the app. */
    private val inFlight = java.util.concurrent.Semaphore(TILES_AT_ONCE, true)

    /**
     * [fetch] with every tile of the app's own going through one gate: at most [TILES_AT_ONCE]
     * asked for at once, whichever picture or client asks. The pauses while the service is busy
     * ([fetchPatiently]) are taken outside it, so a waiting tile doesn't hold up the others.
     */
    fun shared(fetch: (String) -> ByteArray): (String) -> ByteArray = { url ->
        inFlight.acquire()
        try {
            fetch(url)
        } finally {
            inFlight.release()
        }
    }

    /**
     * Times a tile is asked for while the service says it's busy (500, 502, 503), and the first pause
     * between, doubled each time (3, 6 and 12 seconds): in December 2026 it often was, for a few seconds.
     */
    private const val BUSY_ATTEMPTS = 4
    const val BUSY_PAUSE_MS = 3_000L

    /** Tiles are 256 pixels a side: a picture claiming far more is broken, and isn't given the memory. */
    private const val MAX_PNG_SIDE = 1024
    const val TILE = 256
    private const val DAY_MS = 86_400_000L

    /** A tile's address: [layer] in [style], for the UTC day [dayMillis] falls in. */
    fun tileUrl(layer: String, style: String, z: Int, x: Int, y: Int, dayMillis: Long): String {
        val day = java.time.Instant.ofEpochMilli(dayMillis).toString().substring(0, 10)
        return "https://$HOST/teroWmts?SERVICE=WMTS&VERSION=1.0.0&REQUEST=GetTile&FORMAT=image/png" +
            "&LAYER=$layer&STYLE=${style.replace(":", "%3A").replace(",", "%2C").replace("/", "%2F")}" +
            "&TILEMATRIXSET=EPSG:3857&TILEMATRIX=$z&TILEROW=$y&TILECOL=$x&TIME=${day}T00:00:00.000Z"
    }

    fun tileX(lng: Double, z: Int): Double = (lng + 180.0) / 360.0 * (1 shl z)

    fun tileY(lat: Double, z: Int): Double {
        val l = lat.coerceIn(-85.0, 85.0)
        return (1 - asinh(tan(Math.toRadians(l))) / PI) / 2 * (1 shl z)
    }

    /** The finest zoom, at most [maxZoom], whose tiles over the area number at most [maxTiles]. */
    fun zoomFor(south: Double, west: Double, north: Double, east: Double, maxZoom: Int, maxTiles: Int): Int {
        for (z in maxZoom downTo 0) {
            val nx = floor(tileX(east, z)).toInt() - floor(tileX(west, z)).toInt() + 1
            val ny = floor(tileY(south, z)).toInt() - floor(tileY(north, z)).toInt() + 1
            if (nx * ny <= maxTiles) return z
        }
        return 0
    }

    /** The tiles over an area at zoom [z]: columns [x0]..[x1], rows [y0]..[y1] (north first). */
    class Span(val z: Int, val x0: Int, val x1: Int, val y0: Int, val y1: Int) {
        val count: Int get() = (x1 - x0 + 1) * (y1 - y0 + 1)

        /** Every tile, the first ([x0], [y0]) first. */
        fun tiles(): List<Pair<Int, Int>> = buildList { for (y in y0..y1) for (x in x0..x1) add(x to y) }

        companion object {
            fun over(south: Double, west: Double, north: Double, east: Double, maxZoom: Int, maxTiles: Int): Span {
                val z = zoomFor(south, west, north, east, maxZoom, maxTiles)
                return Span(
                    z, floor(tileX(west, z)).toInt(), floor(tileX(east, z)).toInt().coerceAtMost((1 shl z) - 1),
                    floor(tileY(north, z)).toInt(), floor(tileY(south, z)).toInt().coerceAtMost((1 shl z) - 1)
                )
            }
        }
    }

    /**
     * A failure that says the server is down or swamped: it's left alone for a while
     * ([ConditionsClient.HOST_DOWN_MS]). A name that didn't look up counts (a lookup that hangs
     * would hold up every picture), but not the offline test's: that's the phone, not the server.
     * See [ConditionsClient.connectionBack] for a name that didn't look up for want of signal.
     */
    fun isHostTrouble(e: Throwable): Boolean =
        e is java.net.SocketTimeoutException || e is java.net.ConnectException ||
            (e is java.net.UnknownHostException && e !is au.opendepth.app.util.NetworkGate.OfflineTestException) ||
            e is ConditionsClient.ServiceBusyException || e is ConditionsClient.ServiceLimitException

    /** [url]'s bytes, asked for again after a pause while the service says it's busy. */
    fun fetchPatiently(url: String, fetch: (String) -> ByteArray, pause: (Long) -> Unit): ByteArray {
        var wait = BUSY_PAUSE_MS
        repeat(BUSY_ATTEMPTS - 1) {
            try {
                return fetch(url)
            } catch (e: ConditionsClient.ServiceBusyException) {
                pause(wait)
                wait *= 2
            }
        }
        return fetch(url)
    }

    fun key(x: Int, y: Int) = x.toLong() shl 32 or (y.toLong() and 0xFFFFFFFFL)

    /**
     * [span]'s tiles of [layer] in [style] for [dayMillis], but those already in [have], a few at
     * once: the service draws a tile the first time anyone asks for it, which can take a quarter of
     * a minute, so one after another could take minutes. The first tile that fails fails them all,
     * with its own error.
     */
    fun fetchTiles(
        layer: String, style: String, span: Span, dayMillis: Long,
        fetch: (String) -> ByteArray, pause: (Long) -> Unit, have: Map<Long, Png> = emptyMap()
    ): Map<Long, Png> {
        val tiles = HashMap(have)
        val rest = span.tiles().filter { (x, y) -> key(x, y) !in tiles }
        if (rest.isEmpty()) return tiles
        val pool = java.util.concurrent.Executors.newFixedThreadPool(min(TILES_AT_ONCE, rest.size)) { r ->
            Thread(r, "copernicus-tile").apply { isDaemon = true }
        }
        try {
            val pending = rest.map { (x, y) ->
                pool.submit(java.util.concurrent.Callable { Png.decode(fetchPatiently(tileUrl(layer, style, span.z, x, y, dayMillis), fetch, pause)) })
            }
            rest.forEachIndexed { k, (x, y) ->
                tiles[key(x, y)] = try {
                    pending[k].get()
                } catch (e: java.util.concurrent.ExecutionException) {
                    // The tile's own failure, as if it had been asked for here.
                    throw e.cause ?: e
                }
            }
        } finally {
            pool.shutdownNow()
        }
        return tiles
    }

    /**
     * Points every [stepDeg] degrees (wider when the area would need more than [side] a side) over
     * [south]..[north], [west]..[east].
     */
    fun gridOver(south: Double, west: Double, north: Double, east: Double, stepDeg: Double, side: Int): GeoGrid {
        val step = max(stepDeg, max(north - south, east - west) / side)
        val lats = DoubleArray(((north - south) / step).toInt() + 1) { south + it * step }
        val lngs = DoubleArray(((east - west) / step).toInt() + 1) { west + it * step }
        return GeoGrid(lats, lngs)
    }

    /**
     * [grid]'s values from [tiles] (at zoom [z]) into [into] from [offset]: each point's pixel through
     * [decode], NaN for none. True when any point had a value.
     */
    fun sample(tiles: Map<Long, Png>, z: Int, grid: GeoGrid, decode: (Int) -> Float, into: FloatArray, offset: Int = 0): Boolean {
        var any = false
        for (r in grid.lats.indices) {
            val py = tileY(grid.lats[r], z) * TILE
            val ty = floor(py / TILE).toInt()
            for (c in grid.lngs.indices) {
                val px = tileX(grid.lngs[c], z) * TILE
                val tx = floor(px / TILE).toInt()
                val tile = tiles[key(tx, ty)] ?: continue
                val i = (px - tx * TILE).toInt().coerceIn(0, tile.width - 1)
                val j = (py - ty * TILE).toInt().coerceIn(0, tile.height - 1)
                val v = decode(tile.pixels[j * tile.width + i])
                if (!v.isNaN()) {
                    into[offset + grid.index(r, c)] = v
                    any = true
                }
            }
        }
        return any
    }

    /**
     * One day's values of [layer] over the area: its tiles at the finest zoom up to [maxZoom] with
     * at most [maxTiles], read onto [grid] through [decode] (NaN where it gives none, and where
     * the tiles are clear: land). Null when no point had a value.
     */
    fun read(
        layer: String, style: String, dayMillis: Long, grid: GeoGrid, maxZoom: Int, maxTiles: Int,
        decode: (Int) -> Float, fetch: (String) -> ByteArray, pause: (Long) -> Unit
    ): FloatArray? {
        val span = Span.over(grid.south, grid.west, grid.north, grid.east, maxZoom, maxTiles)
        val tiles = fetchTiles(layer, style, span, dayMillis, fetch, pause)
        val values = FloatArray(grid.size) { Float.NaN }
        return values.takeIf { sample(tiles, span.z, grid, decode, it) }
    }

    /** The start of the UTC day [millis] falls in. */
    fun dayOf(millis: Long): Long = Math.floorDiv(millis, DAY_MS) * DAY_MS

    /** One day's picture: the start of its UTC [day], and its [values] on [grid]. */
    class DayPicture(val day: Long, val grid: GeoGrid, val values: FloatArray)

    /**
     * The newest day of a daily [layer] over the area, a cell ([stepDeg]) wider each side: the
     * points every [stepDeg] (at most [side] a side), each from its pixel through [decode], NaN
     * for land and no data. Looks back from yesterday (UTC) up to [daysBack] days, on the area's
     * first tile. [what] names it in the errors.
     *
     * Each picture is a whole day's mean, so today's is never out yet and isn't asked for. Only a
     * refusal ([ConditionsClient.ServiceRefusedException], the service's 400) means the day isn't
     * out: anything else (a server down or busy, no connection, a broken answer) would be the same
     * for every day, or would pass over a day that is out, so it fails the picture at once. A
     * server busy for a moment is asked again after a pause ([fetchPatiently]).
     */
    fun newest(
        layer: String, style: String, south: Double, west: Double, north: Double, east: Double, now: Long,
        daysBack: Int, stepDeg: Double, side: Int, maxZoom: Int, maxTiles: Int, what: String,
        decode: (Int) -> Float, fetch: (String) -> ByteArray, pause: (Long) -> Unit
    ): DayPicture {
        val s = (south - stepDeg).coerceAtLeast(-85.0)
        val n = (north + stepDeg).coerceAtMost(85.0)
        val w = (west - stepDeg).coerceAtLeast(-180.0)
        val e = (east + stepDeg).coerceAtMost(180.0)
        val span = Span.over(s, w, n, e, maxZoom, maxTiles)
        val today = dayOf(now)
        var day = -1L
        var first: Png? = null
        var refusal: IOException? = null
        for (back in 1..daysBack) {
            val d = today - back * DAY_MS
            try {
                first = Png.decode(fetchPatiently(tileUrl(layer, style, span.z, span.x0, span.y0, d), fetch, pause))
                day = d
                break
            } catch (e: ConditionsClient.ServiceRefusedException) {
                refusal = e
            }
        }
        if (first == null) throw refusal ?: IOException("Copernicus has no $what for the last $daysBack days")
        val tiles = fetchTiles(layer, style, span, day, fetch, pause, mapOf(key(span.x0, span.y0) to first))
        val grid = gridOver(s, w, n, e, stepDeg, side)
        val values = FloatArray(grid.size) { Float.NaN }
        if (!sample(tiles, span.z, grid, decode, values)) throw ConditionsClient.NoDataException("Copernicus has no $what here (land)")
        return DayPicture(day, grid, values)
    }

    /**
     * A PNG as ARGB pixels: 8-bit grey, grey and alpha, RGB, RGBA or palette, not interlaced.
     * One it can't read is an [IOException], whatever is wrong with it.
     */
    class Png(val width: Int, val height: Int, val pixels: IntArray) {
        companion object {
            fun decode(bytes: ByteArray): Png = try {
                read(bytes)
            } catch (e: java.util.zip.DataFormatException) {
                throw IOException("bad PNG data", e)
            } catch (e: IndexOutOfBoundsException) {
                throw IOException("bad PNG", e)
            }

            private fun read(bytes: ByteArray): Png {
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
                    if (len < 0 || len > bytes.size - body) throw IOException("cut-off PNG")
                    when (name) {
                        "IHDR" -> {
                            if (len < 13) throw IOException("bad PNG header")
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
                if (depth != 8 || width !in 1..MAX_PNG_SIDE || height !in 1..MAX_PNG_SIDE) throw IOException("unsupported PNG")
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

    /** The mean of a pixel's red, green and blue; null when it's clear (land, no data). */
    fun grey(argb: Int): Double? {
        if ((argb ushr 24) < 128) return null
        return (((argb shr 16) and 0xFF) + ((argb shr 8) and 0xFF) + (argb and 0xFF)) / 3.0
    }
}
