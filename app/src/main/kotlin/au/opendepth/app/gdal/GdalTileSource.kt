package au.opendepth.app.gdal

import au.opendepth.app.diagnostics.ResourceTracker
import android.content.Context
import android.graphics.Bitmap
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.geotiff.DepthGrid
import au.opendepth.app.geotiff.DepthGridRenderer
import au.opendepth.app.geotiff.DepthHistogram
import au.opendepth.app.geotiff.DepthSource
import au.opendepth.app.geotiff.GeoTiffReader
import au.opendepth.app.geotiff.MapProjection
import au.opendepth.app.geotiff.SeabedSlope
import au.opendepth.app.geotiff.ShallowWater
import au.opendepth.app.model.DepthRampSettings
import au.opendepth.app.model.GeoBounds
import au.opendepth.app.tiles.WebMercatorTiles
import org.gdal.gdal.Band
import org.gdal.gdal.Dataset
import org.gdal.gdalconst.gdalconstConstants
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.Semaphore
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sinh

/**
 * A big GeoTIFF served through GDAL: tiles are drawn when
 * [au.opendepth.app.tiles.LocalTileServer] asks for them and cached, so
 * nothing is built up front and full detail is kept.
 *
 * Keeps one GDAL [Dataset] open until [close]. GDAL isn't safe for parallel
 * calls on one dataset, so native calls go through [lock]; cached tiles
 * don't need it. Native code, so not covered by the JVM tests.
 */
class GdalTileSource private constructor(
    private val dataset: Dataset,
    private val info: GdalDepthImporter.RasterInfo,
    private val cache: GdalTileCache,
    /**
     * Each colour tile's depths, as read from the file: a depth-range or
     * palette change re-colours from these instead of reading the (often
     * huge, compressed) survey again, which took minutes at high quality.
     */
    private val valuesCache: GdalTileCache,
    /** The shallow-water mark the tiles already in [cache] were drawn with; see [cacheShallowMetres]. */
    cachedShallowMetres: Double = 0.0,
    /** Opens another handle on the same file, for reading tiles in parallel; null = primary only. */
    private val openReader: (() -> Dataset)? = null
) : DepthSource, AutoCloseable {

    private val lock = Any()
    private val timing = TileTiming()

    /**
     * Extra handles on the file, one per parallel tile read. One GDAL
     * dataset can't be read from two threads at once, so with a single
     * handle every tile waited for the one before it; a few handles let
     * tiles decode on several cores (the approach tile servers like
     * TiTiler take). Opened on demand, closed with the source.
     */
    private class Reader(val dataset: Dataset, val band: Band)
    private val idleReaders = ConcurrentLinkedDeque<Reader>()
    private val allReaders = mutableListOf<Reader>()
    private val readerSlots = Semaphore(READERS)

    /**
     * A handle of its own for [sampleMetres], under [pointLock]: the depth
     * under the boat (SHALLOW AHEAD) and the depth readout must not wait
     * behind a whole-survey read on [lock] ([readArea], [previewGrid]), which
     * can take a minute on a big survey without overviews. Opened on first
     * use, closed with the source. Lock order, where both are held: [lock]
     * then [pointLock].
     */
    private val pointLock = Any()
    /** Guarded by [pointLock]. */
    private var pointReader: Reader? = null
    /** Guarded by [pointLock]: set once opening [pointReader] failed, so it isn't tried at every fix. */
    private var pointReaderFailed = false

    /**
     * Guards the colour tile cache ([cache], [cacheRamp], [colourCacheBypassed])
     * separately from [lock]: a colour change clears the cache, and that must
     * not wait behind a multi-second GDAL read of a huge survey (it froze the
     * colours panel). Lock order, where both are held: [lock] then this.
     */
    private val cacheLock = Any()

    /**
     * Depths of recently rendered tiles, so a colour change only repaints
     * them instead of reading the whole visible area from the file again.
     * Bounded by bytes, shared between every open survey; see [VALUE_CACHE_BYTES].
     */
    private val valueCache = LinkedHashMap<String, FloatArray>(32, 0.75f, true)

    private fun cachePut(key: String, array: FloatArray) = synchronized(valueCache) {
        valueCache.put(key, array)?.let { valueCacheBytes -= it.size * 4L }
        valueCacheBytes += array.size * 4L
        // Two or three big surveys at once mustn't each take the whole
        // budget: that ran the app out of memory.
        val budget = VALUE_CACHE_BYTES / openSources.get().coerceAtLeast(1)
        val oldest = valueCache.entries.iterator()
        while (valueCacheBytes > budget && oldest.hasNext()) {
            val entry = oldest.next()
            if (entry.key == key) break
            valueCacheBytes -= entry.value.size * 4L
            oldest.remove()
        }
    }

    /** Guarded by [valueCache]. */
    private var valueCacheBytes = 0L

    /**
     * Written under [lock]; volatile so the lock-free cache reads can bail out
     * once closed — a tile request can still hold this source after [close].
     */
    @Volatile
    private var closed = false

    /** True once [close] has run: every read from then on comes back empty. */
    val isClosed: Boolean get() = closed

    /**
     * Guarded by [cacheLock]: the ramp every tile in [cache] was rendered with,
     * set by [clearCache]. Null until the first ramp change, when the cache
     * holds tiles from the layer's saved ramp, which is still current.
     */
    private var cacheRamp: DepthRampSettings? = null

    /**
     * Guarded by [cacheLock]: the shallow-water mark (see [ShallowWater]) every
     * tile in [cache] was drawn with. The cache file records it too, so tiles
     * striped for another depth are never served after a restart.
     */
    private var cacheShallowMetres: Double = cachedShallowMetres

    @Volatile
    private var cachedPreview: DepthGrid? = null

    init {
        openSources.incrementAndGet()
    }
    @Volatile
    private var cachedHistogram: DepthHistogram? = null

    /**
     * Edge length, in pixels, of the depth-colour tiles this source renders.
     * MapLibre shows each tile at 256dp whatever its pixel size, so on a 3x
     * screen a 256px tile stretches every pixel over 3x3 screen pixels;
     * bigger tiles carry more of the survey's real detail. Set from the
     * GeoTIFF quality setting (see [setColourTileSize]).
     */
    @Volatile
    var colourTileSize: Int = defaultColourTileSize
        private set

    override val bounds: GeoBounds get() = info.bounds
    override val shallowestMetres: Double = info.shallowestMetres
    override val deepestMetres: Double = info.deepestMetres
    override val hasData: Boolean get() = shallowestMetres.isFinite() && deepestMetres.isFinite()

    /**
     * Changes when the file behind this layer does (see [sourceFingerprint]):
     * in the tile URL, so MapLibre's own cache doesn't keep old tiles either.
     */
    var sourceStamp: Int = 0
        private set

    val projectionLabel: String get() = info.projection.label
    val nativeWidth: Int get() = info.width
    val nativeHeight: Int get() = info.height

    /** The zoom past which a screen pixel is smaller than a survey cell: zooming further shows no more detail. */
    val nativeMaxZoom: Int = run {
        val centerLatRadians = Math.toRadians((info.bounds.north + info.bounds.south) / 2.0)
        val geographic = info.projection is MapProjection.Geographic
        val pixelWidthMetres = abs(info.transform.pixelWidth) * if (geographic) DEGREE_METRES * cos(centerLatRadians) else 1.0
        val pixelHeightMetres = abs(info.transform.pixelHeight) * if (geographic) DEGREE_METRES else 1.0
        val sourceMetresPerPixel = min(pixelWidthMetres, pixelHeightMetres)
        val zoom = WebMercatorTiles.nativeMaxZoomForGroundResolution(sourceMetresPerPixel)
        DiagnosticLog.log(
            TAG,
            "native max zoom resolved: sourceMetresPerPixel=$sourceMetresPerPixel zoom=$zoom " +
                "(nativeWidth=$nativeWidth nativeHeight=$nativeHeight projection=$projectionLabel)"
        )
        zoom
    }

    /**
     * PNG bytes for tile (z, x, y) — from cache if already generated, else rendered now and cached. Null if this
     * tile does not overlap [bounds] at all. Water shallower than [shallowMetres] gets red stripes (0 for none).
     */
    fun renderTile(
        z: Int,
        x: Int,
        y: Int,
        ramp: DepthRampSettings,
        shallowMetres: Double = ShallowWater.markMetres
    ): ByteArray? {
        if (colourCacheUsable) readCached(cache, z, x, y)?.let { return it }
        if (closed) return null

        val size = colourTileSize
        val tileBoundsWgs84 = WebMercatorTiles.tileBounds(z, x, y) ?: return null

        val t0 = System.nanoTime()
        val valueKey = "$size/$z/$x/$y"
        val values = tileValues(z, x, y, size) ?: return null
        // A tile with no survey in it (at the edges): skip colouring and encoding.
        if (values.all { it.isNaN() }) return emptyPng(size)

        val grid = DepthGrid(
            bounds = tileBoundsWgs84,
            cols = size,
            rows = size,
            values = values,
            shallowestMetres = shallowestMetres,
            deepestMetres = deepestMetres,
            coveredCells = values.count { !it.isNaN() }
        )
        val t1 = System.nanoTime()
        // Shading depends only on the depths, its strength and where its
        // light comes from, so a colour change reuses it and just repaints.
        val shadeKey = shadeKey(valueKey, ramp)
        val shade = synchronized(valueCache) { valueCache[shadeKey] }
            ?: DepthGridRenderer.shadeFor(grid, ramp)?.also { cachePut(shadeKey, it) }
        // Slopes depend only on the depths, so a change of the angle drawn red reuses them too.
        val slopes = if (!ramp.colourBySlope) {
            null
        } else {
            val slopeKey = "$valueKey/slope"
            synchronized(valueCache) { valueCache[slopeKey] }
                ?: tileSlopes(z, x, y, size, grid).also { cachePut(slopeKey, it) }
        }
        // A kept picture and pixel array, painted over in full, rather than new ones for every tile.
        val target = DepthGridRenderer.borrowTarget(size, size)
        val t2: Long
        val png = try {
            val bitmap = DepthGridRenderer.render(
                grid, ramp,
                target = target,
                shade = shade,
                slopes = slopes,
                shallowMetres = shallowMetres,
                stripePeriod = ShallowWater.tilePeriod(size),
                mapTile = true
            )
            t2 = System.nanoTime()
            encodePng(bitmap)
        } finally {
            DepthGridRenderer.giveBack(target)
        }
        timing.add(t1 - t0, t2 - t1, System.nanoTime() - t2, size)

        synchronized(cacheLock) {
            // A render that started before the ramp last changed is still
            // served (its request URL carries the old ramp), but not cached:
            // the cache must only ever hold tiles in the current colours.
            // Likewise for a render that started before the tile size changed,
            // or before the shallow-water mark did.
            if (!closed && colourCacheUsable && size == colourTileSize &&
                (cacheRamp == null || cacheRamp == ramp) && shallowMetres == cacheShallowMetres
            ) {
                writeCached(cache, z, x, y, png)
            }
        }
        return png
    }

    /**
     * The seabed's slope at each pixel of tile (z, x, y), in degrees, from
     * its depths in [grid]. Zoomed in past the survey's own detail a survey
     * cell fills two or three tile pixels, and a slope taken from one pixel
     * to the next reads flat inside each cell and too steep along its edges.
     * There it is measured across whole survey cells instead; see
     * [SeabedSlope.degreesByCell].
     */
    private fun tileSlopes(z: Int, x: Int, y: Int, size: Int, grid: DepthGrid): FloatArray {
        val window = tileWindowFor(z, x, y, size)
        if (window == null || !window.repeatsCells(size)) return DepthGridRenderer.slopesOf(grid)
        return window.slopesByCell(
            grid.values, size, nativeWidth, nativeHeight,
            DepthGridRenderer.cellWidthMetres(grid), DepthGridRenderer.cellHeightMetres(grid)
        )
    }

    /**
     * The depths tile (z, x, y) is drawn from, [size] to a side, north row
     * first: from memory, else from [valuesCache], else read from the file
     * (and then kept in both). Null where the tile misses the survey, or
     * once closed.
     */
    private fun tileValues(z: Int, x: Int, y: Int, size: Int): FloatArray? {
        val window = tileWindowFor(z, x, y, size) ?: return null
        val valueKey = "$size/$z/$x/$y"
        return synchronized(valueCache) { valueCache[valueKey] }
            ?: readStoredValues(z, x, y, size)?.also { cachePut(valueKey, it) }
            ?: (readTileValues(window, size) ?: return null).also {
                cachePut(valueKey, it)
                storeValues(z, x, y, size, it)
            }
    }

    /**
     * The depths of tile (z, x, y), [size] to a side, north row first, NaN
     * where there are none: the very ones its colours are drawn from, so
     * contour lines traced from them sit where the colours change. Mostly
     * already in memory or in the tile cache, as the map has just drawn the
     * tile. Null where the tile misses the survey, or once closed. Can read
     * the file: call off the main thread.
     */
    fun tileDepths(z: Int, x: Int, y: Int, size: Int = colourTileSize): FloatArray? {
        if (closed) return null
        return tileValues(z, x, y, size)
    }

    /**
     * How many of the survey's own cells span tile (z, x, y) across: fewer
     * than [size] once zoomed in past its detail, when each cell fills
     * several tile pixels. Null where the tile misses the survey.
     */
    fun cellsAcrossTile(z: Int, x: Int, y: Int, size: Int = colourTileSize): Double? =
        tileWindowFor(z, x, y, size)?.cellsAcross

    /** The depth at [lat]/[lng] read straight from the file (the nearest cell), whatever the tiles show. */
    override fun sampleMetres(lat: Double, lng: Double): Double? {
        if (!bounds.contains(lat, lng)) return null
        val projected = info.projection.forward(lat, lng)
        val pixel = info.transform.toPixel(projected[0], projected[1])
        val col = pixel[0].toInt()
        val row = pixel[1].toInt()
        if (col !in 0 until nativeWidth || row !in 0 until nativeHeight) return null

        // Through its own handle where there is one, so it never waits for [lock].
        synchronized(pointLock) {
            if (closed) return null
            val reader = pointReaderLocked()
            if (reader != null) return readPoint(reader.band, col, row)
        }
        synchronized(lock) {
            if (closed) return null
            return readPoint(info.band, col, row)
        }
    }

    /** The depth in cell ([col], [row]) of [band], or null for none. Called under the lock that guards [band]. */
    private fun readPoint(band: Band, col: Int, row: Int): Double? {
        val buffer = FloatArray(1)
        val result = band.ReadRaster(col, row, 1, 1, 1, 1, gdalconstConstants.GDT_Float32, buffer)
        if (result != gdalconstConstants.CE_None) return null

        val raw = buffer[0]
        if (GdalDepthImporter.isNoData(raw, info.noData)) return null
        return (if (info.positiveDown) -raw else raw).toDouble()
    }

    /** [pointReader], opened now if need be; null if it can't be. Called under [pointLock], not closed. */
    private fun pointReaderLocked(): Reader? {
        pointReader?.let { return it }
        if (pointReaderFailed) return null
        val open = openReader ?: return null
        return runCatching {
            val dataset = open()
            val band = dataset.GetRasterBand(1) ?: run {
                dataset.delete()
                ResourceTracker.gdalDatasetClosed()
                error("no band")
            }
            Reader(dataset, band)
        }.onFailure {
            pointReaderFailed = true
            DiagnosticLog.logError(TAG, "depth point reader FAILED; reading through the main handle", it)
        }.getOrNull()?.also { pointReader = it }
    }

    /**
     * Depths over [area] in one windowed GDAL read, at the survey's own
     * resolution or coarser (at most [maxDim] cells along the longer side) —
     * never finer, so the 3D view interpolates real cells instead of
     * repeating each one in steps. The returned grid's bounds are those of
     * the whole source pixels actually read, or for a survey resampled onto
     * latitude/longitude (see [pixelsAreLatLng]) the part of [area] inside
     * [bounds]. Null when [area] misses the raster or the source is closed.
     */
    fun readArea(area: GeoBounds, maxDim: Int): DepthGrid? {
        if (!pixelsAreLatLng) {
            val part = GeoBounds(
                west = max(area.west, bounds.west),
                south = max(area.south, bounds.south),
                east = min(area.east, bounds.east),
                north = min(area.north, bounds.north)
            )
            if (part.east <= part.west || part.north <= part.south) return null
            return readResampled(part, maxDim)
        }
        var minCol = Double.POSITIVE_INFINITY
        var maxCol = Double.NEGATIVE_INFINITY
        var minRow = Double.POSITIVE_INFINITY
        var maxRow = Double.NEGATIVE_INFINITY
        for ((lat, lng) in listOf(area.north to area.west, area.north to area.east, area.south to area.west, area.south to area.east)) {
            val projected = info.projection.forward(lat, lng)
            val pixel = info.transform.toPixel(projected[0], projected[1])
            minCol = min(minCol, pixel[0]); maxCol = max(maxCol, pixel[0])
            minRow = min(minRow, pixel[1]); maxRow = max(maxRow, pixel[1])
        }
        val x0 = floor(minCol).toInt().coerceIn(0, nativeWidth - 1)
        val y0 = floor(minRow).toInt().coerceIn(0, nativeHeight - 1)
        val x1 = ceil(maxCol).toInt().coerceIn(x0 + 1, nativeWidth)
        val y1 = ceil(maxRow).toInt().coerceIn(y0 + 1, nativeHeight)
        val width = x1 - x0
        val height = y1 - y0
        if (width < 2 || height < 2) return null

        val scale = min(1.0, maxDim.toDouble() / max(width, height))
        val outWidth = max(2, (width * scale).roundToInt())
        val outHeight = max(2, (height * scale).roundToInt())
        val values = synchronized(lock) {
            if (closed) return null
            GdalDepthImporter.readDecimatedWindow(
                band = info.band,
                sourceXOffset = x0,
                sourceYOffset = y0,
                sourceXSize = width,
                sourceYSize = height,
                outWidth = outWidth,
                outHeight = outHeight,
                noData = info.noData,
                positiveDown = info.positiveDown
            )
        }

        // Geographic bounds of the pixel window that was read.
        var west = Double.POSITIVE_INFINITY
        var east = Double.NEGATIVE_INFINITY
        var south = Double.POSITIVE_INFINITY
        var north = Double.NEGATIVE_INFINITY
        for ((col, row) in listOf(x0 to y0, x1 to y0, x0 to y1, x1 to y1)) {
            val projected = info.transform.toProjected(col.toDouble(), row.toDouble())
            val latLng = info.projection.inverse(projected[0], projected[1]) ?: return null
            south = min(south, latLng[0]); north = max(north, latLng[0])
            west = min(west, latLng[1]); east = max(east, latLng[1])
        }
        return DepthGrid(
            bounds = GeoBounds(west, south, east, north),
            cols = outWidth,
            rows = outHeight,
            values = values,
            shallowestMetres = shallowestMetres,
            deepestMetres = deepestMetres,
            coveredCells = values.count { !it.isNaN() }
        )
    }

    /**
     * True when the survey's own pixels already form a north-up
     * latitude/longitude grid (geographic degrees, running west to east and
     * north to south), so a window of them can be labelled with its corners.
     * Anything else (UTM/MGA, Web Mercator, a raster stored south-up) is
     * turned or stretched against latitude and longitude, and labelling its
     * pixels that way put it hundreds of metres off: [readResampled] instead.
     */
    private val pixelsAreLatLng: Boolean =
        info.projection is MapProjection.Geographic && info.transform.pixelWidth > 0.0 && info.transform.pixelHeight < 0.0

    /** The survey's (column, row), fractional, at [lat]/[lng]. */
    private fun pixelAt(lat: Double, lng: Double): DoubleArray {
        val projected = info.projection.forward(lat, lng)
        return info.transform.toPixel(projected[0], projected[1])
    }

    /**
     * Depths over [area] on a true north-up latitude/longitude grid, each
     * cell taken from where it really lies in the survey (see
     * [LatLngGridWindow]), as the map tiles are. The same detail rules as
     * [readArea]. Null when [area] misses the raster or the source is closed.
     */
    private fun readResampled(area: GeoBounds, maxDim: Int): DepthGrid? {
        val window = LatLngGridWindow.plan(area, maxDim, nativeWidth, nativeHeight) { lat, lng -> pixelAt(lat, lng) }
            ?: return null
        val decoded = synchronized(lock) {
            if (closed) return null
            GdalDepthImporter.readDecimatedWindow(
                band = info.band,
                sourceXOffset = window.sourceX,
                sourceYOffset = window.sourceY,
                sourceXSize = window.sourceWidth,
                sourceYSize = window.sourceHeight,
                outWidth = window.readWidth,
                outHeight = window.readHeight,
                noData = info.noData,
                positiveDown = info.positiveDown
            )
        }
        val values = window.resample(decoded, nativeWidth, nativeHeight)
        return DepthGrid(
            bounds = window.bounds,
            cols = window.cols,
            rows = window.rows,
            values = values,
            shallowestMetres = shallowestMetres,
            deepestMetres = deepestMetres,
            coveredCells = values.count { !it.isNaN() }
        )
    }

    /**
     * GDAL's approximate histogram (it reads overviews, or skips through the
     * file), so even a survey of several hundred MB answers in a second or two.
     */
    override fun histogram(): DepthHistogram? {
        cachedHistogram?.let { return it }
        val lo = info.rawMin
        val hi = info.rawMax
        if (!lo.isFinite() || !hi.isFinite() || hi <= lo) return null
        val buckets = IntArray(DepthHistogram.BINS)
        val ok = synchronized(lock) {
            if (closed) return null
            runCatching { info.band.GetHistogram(lo, hi, buckets, false, true) == gdalconstConstants.CE_None }
                .onFailure { DiagnosticLog.logError(TAG, "histogram FAILED", it) }
                .getOrDefault(false)
        }
        if (!ok) return null
        // Depths are negative down; a positive-down survey's bins run the other way.
        val counts = LongArray(buckets.size) { i -> buckets[if (info.positiveDown) buckets.size - 1 - i else i].toLong() }
        val histogram = if (info.positiveDown) DepthHistogram(-hi, -lo, counts) else DepthHistogram(lo, hi, counts)
        return histogram.takeUnless { it.isEmpty }?.also { cachedHistogram = it }
    }

    /** A capped-resolution overview: for the layer panel's auto-fit ramp and a cheap first render, not the tiles the map shows. */
    override fun previewGrid(): DepthGrid {
        cachedPreview?.let { return it }
        synchronized(lock) {
            cachedPreview?.let { return it }
            check(!closed) { "GDAL tile source is closed" }

            // A projected or south-up survey is put on a true latitude/longitude grid.
            if (!pixelsAreLatLng) {
                readResampled(bounds, GeoTiffReader.DEFAULT_MAX_DIMENSION)?.let { grid ->
                    cachedPreview = grid
                    return grid
                }
            }

            val longestEdge = max(nativeWidth, nativeHeight)
            val scale = if (longestEdge <= GeoTiffReader.DEFAULT_MAX_DIMENSION) {
                1.0
            } else {
                GeoTiffReader.DEFAULT_MAX_DIMENSION.toDouble() / longestEdge
            }
            val cols = (nativeWidth * scale).toInt().coerceAtLeast(1)
            val rows = (nativeHeight * scale).toInt().coerceAtLeast(1)

            val values = GdalDepthImporter.readDecimatedWindow(
                band = info.band,
                sourceXOffset = 0,
                sourceYOffset = 0,
                sourceXSize = nativeWidth,
                sourceYSize = nativeHeight,
                outWidth = cols,
                outHeight = rows,
                noData = info.noData,
                positiveDown = info.positiveDown
            )
            val grid = DepthGrid(
                bounds = bounds,
                cols = cols,
                rows = rows,
                values = values,
                shallowestMetres = shallowestMetres,
                deepestMetres = deepestMetres,
                coveredCells = values.count { !it.isNaN() }
            )
            cachedPreview = grid
            return grid
        }
    }

    /**
     * Drops every cached colour tile; from now on only tiles rendered with
     * [ramp], and striped for [shallowMetres], are cached.
     */
    fun clearCache(ramp: DepthRampSettings, shallowMetres: Double = ShallowWater.markMetres) {
        synchronized(cacheLock) {
            if (closed) return
            cacheRamp = ramp
            cacheShallowMetres = shallowMetres
            try {
                cache.clear()
                cache.setContentKey(colourCacheKey(colourTileSize, shallowMetres))
            } catch (error: Exception) {
                // A full disk here must not crash the app. The stale-colour tiles left
                // behind are never served again this session.
                colourCacheBypassed = true
                DiagnosticLog.logError(TAG, "colour tile cache clear FAILED; bypassing it this session", error)
            }
        }
    }

    /**
     * Switches the depth-colour tile size and drops every cached colour tile,
     * which were rendered at the old size. The caller re-attaches the layer
     * with a URL carrying the new size, so MapLibre refetches as well.
     */
    fun setColourTileSize(size: Int) {
        synchronized(cacheLock) {
            if (size == colourTileSize) return
            colourTileSize = size
            try {
                cache.clear()
                cache.setContentKey(colourCacheKey(size, cacheShallowMetres))
                valuesCache.clear()
                valuesCache.setContentKey(valuesCacheKey(size))
            } catch (error: Exception) {
                colourCacheBypassed = true
                DiagnosticLog.logError(TAG, "colour tile cache clear FAILED after size change; bypassing it this session", error)
            }
        }
    }

    /** A tile's depths from [valuesCache], if they were stored at this tile size. */
    private fun readStoredValues(z: Int, x: Int, y: Int, size: Int): FloatArray? {
        if (size != colourTileSize) return null
        val bytes = runCatching { readCached(valuesCache, z, x, y) }.getOrNull() ?: return null
        return TileValueCodec.decode(bytes, size * size)
    }

    private fun storeValues(z: Int, x: Int, y: Int, size: Int, values: FloatArray) {
        val bytes = TileValueCodec.encode(values)
        synchronized(cacheLock) {
            if (!closed && size == colourTileSize) writeCached(valuesCache, z, x, y, bytes)
        }
    }

    /** Set once [clearCache] fails: [cache] may hold tiles in old colours, so it is neither read nor written. */
    @Volatile
    private var colourCacheBypassed = false

    /** Set by [setColourCaching]: [cache] is neither read nor written while the colours follow the screen. */
    @Volatile
    private var colourCachingOff = false

    private val colourCacheUsable: Boolean get() = !colourCacheBypassed && !colourCachingOff

    /**
     * Turns the colour tile cache on disk off (while the layer's colours
     * or light follow the screen, and change every few pans: emptying and
     * filling it each time would wear the storage, and on a big survey
     * take longer than drawing) or back on. Depths and shading are still
     * kept in memory and in [valuesCache], so a change of colours only
     * repaints. Turn it back on only straight after [clearCache], as
     * what it holds is from before it was turned off.
     */
    fun setColourCaching(on: Boolean) {
        synchronized(cacheLock) { colourCachingOff = !on }
    }

    /**
     * Cache hits stay off [lock] so they never wait behind a slow GDAL read;
     * a read that loses the race with [close] just counts as a miss.
     */
    /**
     * Tile (z, x, y) if it is already in the colour cache, else null: read
     * without waiting for a turn to render (see LocalTileServer), so tiles
     * drawn before don't queue behind slow new ones.
     */
    fun cachedTile(z: Int, x: Int, y: Int): ByteArray? =
        if (!colourCacheUsable) null else readCached(cache, z, x, y)

    private fun readCached(store: GdalTileCache, z: Int, x: Int, y: Int): ByteArray? {
        if (closed) return null
        return try {
            store.readTile(z, x, y)
        } catch (error: IllegalStateException) {
            if (closed) null else throw error
        }
    }

    /**
     * Caching is best-effort: a tile that rendered fine is still served when
     * the write fails (a full disk — SQLiteFullException — or a cache file
     * deleted underneath it). Logged once per source so a full disk does not
     * also flood the log. Called under [lock].
     */
    private fun writeCached(store: GdalTileCache, z: Int, x: Int, y: Int, png: ByteArray) {
        try {
            store.writeTile(z, x, y, png)
        } catch (error: Exception) {
            if (!cacheWriteFailureLogged) {
                cacheWriteFailureLogged = true
                DiagnosticLog.logError(TAG, "tile cache write FAILED (tiles still served, not cached)", error)
            }
        }
    }

    /** Guarded by [cacheLock] (colour tiles) or [lock] (elevation tiles); only ever flips to true. */
    @Volatile
    private var cacheWriteFailureLogged = false

    /** Null if the source was closed mid-request. */
    private fun readTileValues(window: TileWindow, tileSize: Int): FloatArray? {
        val values = FloatArray(tileSize * tileSize) { DepthGrid.NO_DATA }
        readerSlots.acquire()
        try {
            val reader = idleReaders.pollFirst() ?: newReader()
            if (reader != null) {
                try {
                    synchronized(reader) {
                        if (closed) return null
                        sample(read(reader.band, window), window, values, tileSize)
                    }
                } finally {
                    idleReaders.offerFirst(reader)
                }
                return values
            }
        } finally {
            readerSlots.release()
        }
        // No extra handle could be opened: read through the main one.
        synchronized(lock) {
            if (closed) return null
            sample(read(info.band, window), window, values, tileSize)
        }
        return values
    }

    private fun newReader(): Reader? {
        val open = openReader ?: return null
        synchronized(allReaders) {
            if (closed || allReaders.size >= READERS) return null
            return runCatching {
                val dataset = open()
                val band = dataset.GetRasterBand(1) ?: run {
                    dataset.delete()
                    error("no band")
                }
                Reader(dataset, band)
            }.onFailure { DiagnosticLog.logError(TAG, "extra tile reader FAILED; reading through the main handle", it) }
                .getOrNull()
                ?.also { allReaders += it }
        }
    }

    private fun read(band: Band, window: TileWindow): FloatArray =
        GdalDepthImporter.readDecimatedWindow(
            band = band,
            sourceXOffset = window.sourceX,
            sourceYOffset = window.sourceY,
            sourceXSize = window.sourceWidth,
            sourceYSize = window.sourceHeight,
            outWidth = window.readWidth,
            outHeight = window.readHeight,
            noData = info.noData,
            positiveDown = info.positiveDown
        )

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            openSources.decrementAndGet()
            // Under both locks, so no in-flight tile write can race these closes.
            // Each independently: a failing cache close must not skip the
            // native dataset release.
            synchronized(cacheLock) {
                runCatching { cache.close() }.onFailure { DiagnosticLog.logError(TAG, "colour cache close FAILED", it) }
            }
            synchronized(valueCache) {
                valueCache.clear()
                valueCacheBytes = 0
            }
            synchronized(cacheLock) {
                runCatching { valuesCache.close() }.onFailure { DiagnosticLog.logError(TAG, "values cache close FAILED", it) }
            }
            dataset.delete()
            ResourceTracker.gdalDatasetClosed()
            // Each reader is closed under its own lock, so a read in progress finishes first.
            synchronized(allReaders) {
                allReaders.forEach { reader ->
                    synchronized(reader) {
                        runCatching { reader.dataset.delete() }
                        ResourceTracker.gdalDatasetClosed()
                    }
                }
                allReaders.clear()
                idleReaders.clear()
            }
            // Likewise the point reader: a depth read in progress finishes first.
            synchronized(pointLock) {
                pointReader?.let { reader ->
                    runCatching { reader.dataset.delete() }
                    ResourceTracker.gdalDatasetClosed()
                }
                pointReader = null
            }
        }
    }

    // Tile <-> native pixel mapping -------------------------------------

    /**
     * Where tile [z]/[x]/[y] lies in the raster. A projected survey (UTM)
     * is turned a little against the web map's grid, and Mercator latitude
     * isn't linear, so each tile position is projected on its own (exactly
     * at grid nodes [SAMPLE_STEP] pixels apart, in between by interpolation)
     * rather than reading one straight rectangle: a rectangle skews every
     * tile slightly, and neighbouring tiles then don't meet.
     */
    private fun tileWindowFor(z: Int, x: Int, y: Int, tilePixels: Int): TileWindow? {
        val tiles = (1L shl z).toDouble()
        val steps = ceil(tilePixels.toDouble() / SAMPLE_STEP).toInt()
        val nodes = steps + 1
        val nodeCol = DoubleArray(nodes * nodes)
        val nodeRow = DoubleArray(nodes * nodes)
        var minCol = Double.POSITIVE_INFINITY
        var maxCol = Double.NEGATIVE_INFINITY
        var minRow = Double.POSITIVE_INFINITY
        var maxRow = Double.NEGATIVE_INFINITY
        for (j in 0 until nodes) {
            val py = min(j * SAMPLE_STEP, tilePixels).toDouble() / tilePixels
            // Web Mercator: y runs 0 (north edge of the world) to 1 (south).
            val mercator = PI * (1 - 2 * (y + py) / tiles)
            val lat = Math.toDegrees(atan(sinh(mercator)))
            for (i in 0 until nodes) {
                val px = min(i * SAMPLE_STEP, tilePixels).toDouble() / tilePixels
                val lng = (x + px) / tiles * 360.0 - 180.0
                val projected = info.projection.forward(lat, lng)
                val pixel = info.transform.toPixel(projected[0], projected[1])
                if (!pixel[0].isFinite() || !pixel[1].isFinite()) return null
                val k = j * nodes + i
                nodeCol[k] = pixel[0]
                nodeRow[k] = pixel[1]
                minCol = min(minCol, pixel[0]); maxCol = max(maxCol, pixel[0])
                minRow = min(minRow, pixel[1]); maxRow = max(maxRow, pixel[1])
            }
        }
        // Entirely outside the raster -> no tile here, let the caller 404.
        if (maxCol <= 0.0 || minCol >= nativeWidth || maxRow <= 0.0 || minRow >= nativeHeight) return null

        val sourceX = floor(minCol).toInt().coerceIn(0, nativeWidth - 1)
        val sourceY = floor(minRow).toInt().coerceIn(0, nativeHeight - 1)
        val sourceEndX = ceil(maxCol).toInt().coerceIn(sourceX + 1, nativeWidth)
        val sourceEndY = ceil(maxRow).toInt().coerceIn(sourceY + 1, nativeHeight)
        val sourceWidth = sourceEndX - sourceX
        val sourceHeight = sourceEndY - sourceY
        // Full resolution when zoomed in; when zoomed out, about one read
        // value per tile pixel (GDAL picks them, using overviews if it has them).
        val colsPerPixel = (maxCol - minCol) / tilePixels
        val rowsPerPixel = (maxRow - minRow) / tilePixels
        val readWidth = if (colsPerPixel <= 1.0) sourceWidth else ceil(sourceWidth / colsPerPixel).toInt().coerceIn(1, sourceWidth)
        val readHeight = if (rowsPerPixel <= 1.0) sourceHeight else ceil(sourceHeight / rowsPerPixel).toInt().coerceIn(1, sourceHeight)
        return TileWindow(sourceX, sourceY, sourceWidth, sourceHeight, readWidth, readHeight, nodes, nodeCol, nodeRow)
    }

    /** Fills [canvas] (a [tileSize]-square tile) from [decoded], the window as read. */
    private fun sample(decoded: FloatArray, window: TileWindow, canvas: FloatArray, tileSize: Int) {
        window.forEachPixel(tileSize, nativeWidth, nativeHeight) { pixel, cell -> canvas[pixel] = decoded[cell] }
    }

    /** A fully transparent tile of [size], encoded once. */
    private fun emptyPng(size: Int): ByteArray = synchronized(emptyTiles) {
        emptyTiles.getOrPut(size) {
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            encodePng(bitmap).also { bitmap.recycle() }
        }
    }

    private val emptyTiles = mutableMapOf<Int, ByteArray>()

    /**
     * Lossless WebP where the phone has it (Android 11+): the same pixels as
     * PNG, but several times quicker to make (measured 2–13 ms a tile against
     * PNG's 4–69 ms), which is most of the wait for a new tile after a colour
     * change. PNG on older phones. Either is read back the same by the map.
     */
    private fun encodePng(bitmap: Bitmap): ByteArray {
        val stream = ByteArrayOutputStream()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, WEBP_EFFORT, stream)
        } else {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
        return stream.toByteArray()
    }

    companion object {
        private const val TAG = "GdalTileSource"

        /** Rough metres-per-degree at the equator, scaled by cos(latitude) for longitude — plenty accurate for a max-zoom estimate. */
        private const val DEGREE_METRES = 111_320.0

        /**
         * Bumped whenever tile rendering changes (2 = relief shading baked
         * in, 3 = depths past the range take the end colours, 4 = hidden or
         * end colours as the ramp says, 6 = slope colours and the shallow-water
         * stripes, 7 = a red rim round shallow water, and slopes measured
         * across whole survey cells), so caches
         * written by an older version are emptied on open. Also in the tile
         * URLs, so MapLibre's own cache doesn't serve old tiles either.
         */
        const val RENDER_VERSION = 7

        /** Lossless WebP effort, 0–100: quality is the same at any; low is quick and still compact. */
        private const val WEBP_EFFORT = 25

        /** Parallel tile reads per layer: a core or two left for the map and the UI. */
        private val READERS = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(1, 3)

        /** Surveys open now, sharing [VALUE_CACHE_BYTES]. */
        private val openSources = java.util.concurrent.atomic.AtomicInteger()

        /**
         * Memory for [valueCache]: about a screenful of tiles at the largest
         * tile size (768 px = 2.4 MB of depths each), less on small heaps.
         */
        private val VALUE_CACHE_BYTES: Long = min(Runtime.getRuntime().maxMemory() / 8, 64L * 1024 * 1024)

        /**
         * What a colour-tile cache holds: renderer version, tile size, and the
         * shallow-water mark its tiles are striped for (to the centimetre; 0
         * for none), which is not part of a layer's own colours.
         */
        fun colourCacheKey(tilePixels: Int, shallowMetres: Double = 0.0): Int =
            RENDER_VERSION * 10_000 + tilePixels +
                (shallowMetres * 100).roundToInt().coerceIn(0, MAX_SHALLOW_KEY_CM) * 1_000_000

        /** The deepest mark offered is 20 m; this keeps a stray larger one inside an Int. */
        private const val MAX_SHALLOW_KEY_CM = 2_000

        /**
         * Where a tile's relief shading is kept in memory: its depths
         * ([valueKey]), the shading's strength and the direction its light
         * comes from, so a change of either is never drawn with the old.
         */
        fun shadeKey(valueKey: String, ramp: DepthRampSettings): String =
            "$valueKey/shade/${ramp.hillshadeExaggeration}/${ramp.lightDegrees}"

        /** What a values cache holds: its encoding and tile size (not the colours). */
        fun valuesCacheKey(tilePixels: Int): Int = TileValueCodec.VERSION * 10_000 + tilePixels

        /** Tile size new sources start with; set from the GeoTIFF quality setting at startup. */
        @Volatile
        var defaultColourTileSize: Int = WebMercatorTiles.TILE_SIZE

        /**
         * Opens a GDAL [Dataset] and resolves its raster info once, up
         * front. Fast: no tile pixels are read until tiles are asked for.
         */
        fun open(context: Context, sourcePath: String, cacheFile: File): GdalTileSource {
            val dataset = GdalDepthImporter.openDataset(context, sourcePath)
            var cache: GdalTileCache? = null
            return try {
                val statsKey = statsKeyFor(sourcePath)
                val stats = context.getSharedPreferences(STATS_PREFS, Context.MODE_PRIVATE)
                val known = statsKey?.let { key ->
                    stats.getString(key, null)?.split(',')?.mapNotNull { it.toDoubleOrNull() }
                        ?.takeIf { it.size == 2 }?.let { it[0] to it[1] }
                        // Saved by an older version with a fill value counted as a depth: count again.
                        ?.takeIf { (lo, hi) -> abs(lo) < GdalDepthImporter.SENTINEL_MAGNITUDE && abs(hi) < GdalDepthImporter.SENTINEL_MAGNITUDE }
                }
                val info = GdalDepthImporter.resolveRasterInfo(dataset, known)
                if (known == null && statsKey != null && info.rawMin.isFinite() && info.rawMax.isFinite()) {
                    stats.edit().putString(statsKey, "${info.rawMin},${info.rawMax}").apply()
                }
                // Tiles cached with stripes for another shallow-water mark are emptied here.
                val shallowMetres = ShallowWater.markMetres
                val colourCache = GdalTileCache.open(cacheFile, colourCacheKey(defaultColourTileSize, shallowMetres))
                cache = colourCache
                deleteOldElevationCache(cacheFile)
                val valuesCache = GdalTileCache.open(valuesCacheFileFor(cacheFile), valuesCacheKey(defaultColourTileSize))
                // A file replaced at the same place since its tiles were cached:
                // they hold the old survey's colours and depths, so start again.
                val fingerprint = sourceFingerprint(statsKey, info)
                val stored = runCatching { colourCache.meta(SOURCE_META) }.getOrNull()
                if (stored != fingerprint) {
                    DiagnosticLog.log(TAG, "tile caches emptied: ${if (stored == null) "no record of their file" else "the file has changed"}")
                    try {
                        colourCache.clear()
                        valuesCache.clear()
                        colourCache.setMeta(SOURCE_META, fingerprint)
                    } catch (error: Throwable) {
                        valuesCache.close()
                        throw error
                    }
                }
                GdalTileSource(dataset, info, colourCache, valuesCache, shallowMetres) { GdalDepthImporter.openDataset(context, sourcePath) }
                    .also { it.sourceStamp = fingerprint.hashCode() }
            } catch (error: Throwable) {
                // The colour cache, opened first, isn't closed by a later failure on its own.
                cache?.close()
                dataset.delete()
                ResourceTracker.gdalDatasetClosed()
                throw error
            }
        }

        private const val STATS_PREFS = "gdal_band_stats"

        /**
         * Identifies one exact version of a file: path, size and modified
         * time. A picked document read in place (`/vsiseabathyfd/<fd>/`) is
         * never a real file and its descriptor number changes every run, so
         * it is known by the file the descriptor is open on instead (device,
         * inode, size and modified time from fstat). Null when unknown.
         */
        private fun statsKeyFor(path: String): String? {
            descriptorOf(path)?.let { fd -> return descriptorStatsKey(fd) }
            val file = File(path)
            if (!file.isFile) return null
            return "${file.absolutePath}|${file.length()}|${file.lastModified()}"
        }

        /** The descriptor number in a `/vsiseabathyfd/<fd>/...` path, or null for any other path. */
        internal fun descriptorOf(path: String): Int? {
            val prefix = "/vsiseabathyfd/"
            if (!path.startsWith(prefix)) return null
            return path.removePrefix(prefix).substringBefore('/').toIntOrNull()?.takeIf { it >= 0 }
        }

        private fun descriptorStatsKey(fd: Int): String? = runCatching {
            // A duplicate of the descriptor, so closing it leaves the open document alone.
            android.os.ParcelFileDescriptor.fromFd(fd).use { pfd ->
                val st = android.system.Os.fstat(pfd.fileDescriptor)
                if (st.st_size <= 0L) null else "fd|${st.st_dev}|${st.st_ino}|${st.st_size}|${st.st_mtime}"
            }
        }.onFailure { DiagnosticLog.logError(TAG, "fstat of a picked file FAILED; statistics not cached", it) }
            .getOrNull()

        /**
         * What the tile caches were drawn from: the file's version (see
         * [statsKeyFor]) where known, and the raster's own size, placing and
         * depth range, which also change when a file is replaced.
         */
        internal fun sourceFingerprint(statsKey: String?, info: GdalDepthImporter.RasterInfo): String =
            sourceFingerprint(
                statsKey, info.width, info.height,
                doubleArrayOf(info.transform.originX, info.transform.pixelWidth, info.transform.originY, info.transform.pixelHeight),
                info.rawMin, info.rawMax
            )

        internal fun sourceFingerprint(
            statsKey: String?,
            width: Int,
            height: Int,
            transform: DoubleArray,
            rawMin: Double,
            rawMax: Double
        ): String = listOf(
            statsKey ?: "?", "${width}x$height", transform.joinToString(","), "$rawMin,$rawMax"
        ).joinToString("|")

        /** The colour cache's record of the [sourceFingerprint] its tiles (and the values cache's) came from. */
        private const val SOURCE_META = "source"

        /**
         * Older builds also cached elevation tiles for a MapLibre
         * hillshade layer, next to [cacheFile] as `.dem`. The shading has
         * been baked into the colour tiles since, so that file is only space.
         */
        private fun deleteOldElevationCache(cacheFile: File) {
            listOf("", "-journal", "-wal", "-shm").forEach { File(cacheFile.parentFile, cacheFile.name + ".dem" + it).delete() }
        }

        /** The stored tile depths, likewise next to [cacheFile]. */
        fun valuesCacheFileFor(cacheFile: File): File = File(cacheFile.parentFile, cacheFile.name + ".values")
    }
}

/** Tile pixels between exactly projected points; in between is interpolated (well under a pixel off). */
internal const val SAMPLE_STEP = 16

/**
 * The part of the raster a tile needs ([sourceX]..+[sourceWidth] native
 * pixels, read at [readWidth] x [readHeight]) and, every [SAMPLE_STEP]
 * output pixels, the exact native pixel each tile position falls on.
 * Plain sums, so it is unit-tested on the JVM.
 */
internal class TileWindow(
    val sourceX: Int,
    val sourceY: Int,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val readWidth: Int,
    val readHeight: Int,
    /** Grid nodes per side. */
    val nodes: Int,
    val nodeCol: DoubleArray,
    val nodeRow: DoubleArray
) {
    /** Cells as read for each native pixel: 1 at full detail, less when the read is thinned. */
    val scaleX: Double = readWidth.toDouble() / sourceWidth
    val scaleY: Double = readHeight.toDouble() / sourceHeight

    /** How many cells, as read, the tile is across and down its middle (along its own lines, if the survey is turned). */
    val cellsAcross: Double
    val cellsDown: Double

    init {
        val middle = (nodes - 1) / 2
        cellsAcross = cellsBetween(middle * nodes, middle * nodes + nodes - 1)
        cellsDown = cellsBetween(middle, (nodes - 1) * nodes + middle)
    }

    private fun cellsBetween(a: Int, b: Int): Double =
        hypot((nodeCol[b] - nodeCol[a]) * scaleX, (nodeRow[b] - nodeRow[a]) * scaleY)

    /**
     * True when a [tileSize]-square tile is drawn closer in than the survey
     * is fine: a cell then fills more than one tile pixel, and neighbouring
     * pixels repeat it.
     */
    fun repeatsCells(tileSize: Int): Boolean = cellsAcross < tileSize || cellsDown < tileSize

    /**
     * Which cell of the window as read each pixel of a [tileSize]-square
     * tile shows: [onPixel] is given the pixel's place in the tile and the
     * cell's in the window, for every pixel that falls on the raster
     * ([nativeWidth] by [nativeHeight]).
     */
    inline fun forEachPixel(tileSize: Int, nativeWidth: Int, nativeHeight: Int, onPixel: (pixel: Int, cell: Int) -> Unit) {
        val n = nodes
        for (row in 0 until tileSize) {
            val fy = (row + 0.5) / SAMPLE_STEP
            val j = floor(fy).toInt().coerceIn(0, n - 2)
            val ty = fy - j
            for (col in 0 until tileSize) {
                val fx = (col + 0.5) / SAMPLE_STEP
                val i = floor(fx).toInt().coerceIn(0, n - 2)
                val tx = fx - i
                val a = j * n + i
                val b = a + 1
                val c = a + n
                val d = c + 1
                val nativeCol = (nodeCol[a] * (1 - tx) + nodeCol[b] * tx) * (1 - ty) +
                    (nodeCol[c] * (1 - tx) + nodeCol[d] * tx) * ty
                val nativeRow = (nodeRow[a] * (1 - tx) + nodeRow[b] * tx) * (1 - ty) +
                    (nodeRow[c] * (1 - tx) + nodeRow[d] * tx) * ty
                if (nativeCol < 0.0 || nativeRow < 0.0 || nativeCol >= nativeWidth || nativeRow >= nativeHeight) continue
                val readCol = floor((nativeCol - sourceX) * scaleX).toInt()
                val readRow = floor((nativeRow - sourceY) * scaleY).toInt()
                if (readCol !in 0 until readWidth || readRow !in 0 until readHeight) continue
                onPixel(row * tileSize + col, readRow * readWidth + readCol)
            }
        }
    }

    /**
     * The seabed's slope at each pixel of a [tileSize]-square tile whose
     * depths are [values], measured from survey cell to survey cell; see
     * [SeabedSlope.degreesByCell]. [pixelX]/[pixelY] are a tile pixel's size
     * on the ground in metres: a cell's is that times the pixels it fills,
     * whatever units the survey itself is in.
     */
    fun slopesByCell(
        values: FloatArray,
        tileSize: Int,
        nativeWidth: Int,
        nativeHeight: Int,
        pixelX: Double,
        pixelY: Double
    ): FloatArray {
        val cellOf = IntArray(tileSize * tileSize) { SeabedSlope.NO_CELL }
        forEachPixel(tileSize, nativeWidth, nativeHeight) { pixel, cell -> cellOf[pixel] = cell }
        return SeabedSlope.degreesByCell(
            values, cellOf, readWidth, readHeight,
            cellX = pixelX * tileSize / cellsAcross,
            cellY = pixelY * tileSize / cellsDown
        )
    }
}

/** Average time per rendered tile (read, colour, encode), logged every [EVERY] tiles. */
internal class TileTiming {
    private var count = 0
    private var readNs = 0L
    private var renderNs = 0L
    private var encodeNs = 0L

    @Synchronized
    fun add(read: Long, render: Long, encode: Long, size: Int) {
        count++
        readNs += read; renderNs += render; encodeNs += encode
        if (count == EVERY) {
            DiagnosticLog.log(
                "GdalTileSource",
                "tile timing ${size}px avg over $EVERY: read=${readNs / count / 1_000_000}ms " +
                    "colour=${renderNs / count / 1_000_000}ms encode=${encodeNs / count / 1_000_000}ms"
            )
            count = 0; readNs = 0; renderNs = 0; encodeNs = 0
        }
    }

    private companion object {
        const val EVERY = 40
    }
}
