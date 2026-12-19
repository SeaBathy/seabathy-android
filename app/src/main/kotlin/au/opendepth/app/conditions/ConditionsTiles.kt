package au.opendepth.app.conditions

import au.opendepth.app.model.GeoBounds
import au.opendepth.app.terrain.TerrainDrape
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.floor

/**
 * The sea conditions' colours as map tiles (web Mercator, `z/x/y` from the top left), for
 * laying over the 3D seabed: the same colours as the map's picture ([ConditionsPicture]),
 * worked out for one tile at a time. Clear outside the area, on land (by the sea mask) and
 * where there's no value. Pure: the caller encodes the pixels.
 */
object ConditionsTiles {
    const val SIZE = 256
    /** The 3D view asks for tiles from here (a whole area is a few pixels below it)... */
    const val MIN_ZOOM = 3
    /** ...to here: about 150 m a pixel, finer than any sea forecast. The page stretches it further in. */
    const val MAX_ZOOM = 10

    private const val HOUR_MS = 3_600_000L
    private const val DAY_MS = 86_400_000L

    /** A tile's bounds: south, west, north, east. */
    fun tileBounds(z: Int, x: Int, y: Int): DoubleArray {
        val n = (1 shl z).toDouble()
        val west = x / n * 360 - 180
        val east = (x + 1) / n * 360 - 180
        val north = ConditionsPicture.latitudeOf(PI - 2 * PI * y / n)
        val south = ConditionsPicture.latitudeOf(PI - 2 * PI * (y + 1) / n)
        return doubleArrayOf(south, west, north, east)
    }

    /**
     * The pixels of a tile that the area reaches, [left] to [right] and [top] to [bottom]
     * (ends excluded), and their outer edges on the map, for a sea mask of just that part
     * ([width] by [height], rows even in Mercator, as [Coastline.mask] makes them).
     */
    class Window(
        val left: Int, val top: Int, val right: Int, val bottom: Int,
        val south: Double, val west: Double, val north: Double, val east: Double
    ) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    /** The part of tile [z]/[x]/[y] that [a] covers, or null when it misses the area. */
    fun window(a: ConditionsArea, z: Int, x: Int, y: Int, size: Int = SIZE): Window? {
        val b = tileBounds(z, x, y)
        val s = b[0]
        val w = b[1]
        val n = b[2]
        val e = b[3]
        if (a.east <= w || a.west >= e || a.north <= s || a.south >= n) return null
        val yTop = ConditionsPicture.mercatorY(n)
        val mapHeight = yTop - ConditionsPicture.mercatorY(s)
        fun px(lng: Double) = (lng - w) / (e - w) * size
        fun py(lat: Double) = (yTop - ConditionsPicture.mercatorY(lat)) / mapHeight * size
        val left = floor(px(a.west)).toInt().coerceIn(0, size)
        val right = ceil(px(a.east)).toInt().coerceIn(0, size)
        val top = floor(py(a.north)).toInt().coerceIn(0, size)
        val bottom = ceil(py(a.south)).toInt().coerceIn(0, size)
        if (right <= left || bottom <= top) return null
        return Window(
            left, top, right, bottom,
            south = ConditionsPicture.latitudeOf(yTop - bottom.toDouble() / size * mapHeight),
            west = w + left.toDouble() / size * (e - w),
            north = ConditionsPicture.latitudeOf(yTop - top.toDouble() / size * mapHeight),
            east = w + right.toDouble() / size * (e - w)
        )
    }

    /**
     * Tile [z]/[x]/[y] of [a]'s colours, [size] pixels a side: each pixel's middle read by
     * [sampler] and coloured by [scale] (dimmed outside [band], as on the map). [seaMask]:
     * how much of each pixel of the area's [window] is sea, 0 to 255; land is left clear and
     * the shore soft. Null when nothing of the tile is coloured.
     */
    fun render(
        a: ConditionsArea, z: Int, x: Int, y: Int, scale: ColourScale, sampler: ConditionsPicture.Sampler,
        band: ClosedFloatingPointRange<Double>? = null, seaMask: ByteArray? = null, size: Int = SIZE
    ): ConditionsPicture.Pixels? {
        val win = window(a, z, x, y, size) ?: return null
        if (seaMask != null && seaMask.size < win.width * win.height) return null
        val bounds = tileBounds(z, x, y)
        val west = bounds[1]
        val widthDeg = bounds[3] - bounds[1]
        val yTop = ConditionsPicture.mercatorY(bounds[2])
        val mapHeight = yTop - ConditionsPicture.mercatorY(bounds[0])
        val argb = IntArray(size * size)
        var any = false
        for (py in win.top until win.bottom) {
            val lat = ConditionsPicture.latitudeOf(yTop - (py + 0.5) / size * mapHeight)
            if (lat < a.south || lat > a.north) continue
            for (px in win.left until win.right) {
                val lng = west + (px + 0.5) / size * widthDeg
                if (lng < a.west || lng > a.east) continue
                val sea = seaMask?.let { it[(py - win.top) * win.width + (px - win.left)].toInt() and 0xFF } ?: 255
                if (sea == 0) continue
                val value = sampler.at(lat, lng).toDouble()
                var colour = scale.colour(value)
                if (colour == 0) continue
                if (band != null && value !in band) colour = ConditionsPicture.dim(colour)
                if (sea < 255) {
                    val alpha = ((colour ushr 24) * sea + 127) / 255
                    if (alpha == 0) continue
                    colour = (alpha shl 24) or (colour and 0xFFFFFF)
                }
                argb[py * size + px] = colour
                any = true
            }
        }
        return if (any) ConditionsPicture.Pixels(size, size, argb) else null
    }

    /**
     * What a drape of [choice] is named by: the hour it shows for a forecast map, the
     * satellite's day for one that doesn't change with the time ([satelliteDate]); the hourly
     * passes by their newest hour, as a new look the same day is a new map.
     */
    fun hourKey(choice: ColourChoice, time: Long, satelliteDate: Long?): String = when {
        choice.forecast || satelliteDate == null -> "h${Math.floorDiv(time, HOUR_MS)}"
        choice == ColourChoice.SEA_TEMP_HOURLY -> "p${Math.floorDiv(satelliteDate, HOUR_MS)}"
        else -> "d${Math.floorDiv(satelliteDate, DAY_MS)}"
    }

    /** The 3D view's id for the sea layer [choice] at [hourKey]: a new time is a new map there. */
    fun drapeId(choice: ColourChoice, hourKey: String): String = "sea-${choice.name}-$hourKey"

    /** The Map list's name: "Current speed, Tue 14:00". */
    fun label(choice: ColourChoice, whenText: String): String = "${choice.label}, $whenText"

    /**
     * The 3D view's map of [choice] over [a] at [time] ([satelliteDate] for a satellite map,
     * [whenText] its time or day as shown): drawn on the phone tile by tile ([readTile]), only
     * over the area, never offered for saving offline (it isn't a tile link), credited with
     * [attribution].
     */
    fun drape(
        a: ConditionsArea, choice: ColourChoice, time: Long, satelliteDate: Long?, whenText: String, attribution: String,
        readTile: (z: Int, x: Int, y: Int) -> ByteArray?
    ): TerrainDrape = TerrainDrape(
        id = drapeId(choice, hourKey(choice, time, satelliteDate)),
        label = label(choice, whenText),
        minZoom = MIN_ZOOM,
        maxZoom = MAX_ZOOM,
        group = TerrainDrape.Group.LAYER,
        attribution = attribution,
        bounds = GeoBounds(a.west, a.south, a.east, a.north),
        readTile = readTile
    )
}
