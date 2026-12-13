package au.opendepth.app.gdal

import au.opendepth.app.geotiff.MapProjection
import au.opendepth.app.model.GeoBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Packs a cell's column and row into one exactly representable float. */
private const val CODE = 1000

/**
 * A survey's depths put on a true north-up latitude/longitude grid for 3D
 * and shared charts: a UTM/MGA survey's own pixels are turned against
 * latitude and longitude, and a south-up raster runs the other way, so
 * labelling them with a latitude/longitude box put cells hundreds of metres
 * off (or upside down).
 */
class LatLngGridWindowFix162Test {

    private class Raster(
        val projection: MapProjection,
        val transform: GdalDepthImporter.GdalAffineTransform,
        val width: Int,
        val height: Int
    ) {
        fun toPixel(lat: Double, lng: Double): DoubleArray {
            val projected = projection.forward(lat, lng)
            return transform.toPixel(projected[0], projected[1])
        }

        /** Its latitude/longitude box, from points round its edge, as GdalDepthImporter works it out. */
        fun bounds(): GeoBounds {
            var west = Double.POSITIVE_INFINITY
            var east = Double.NEGATIVE_INFINITY
            var south = Double.POSITIVE_INFINITY
            var north = Double.NEGATIVE_INFINITY
            val steps = 64
            for (step in 0..steps) {
                val alongX = width.toDouble() * step / steps
                val alongY = height.toDouble() * step / steps
                for ((col, row) in listOf(alongX to 0.0, alongX to height.toDouble(), 0.0 to alongY, width.toDouble() to alongY)) {
                    val projected = transform.toProjected(col, row)
                    val latLng = projection.inverse(projected[0], projected[1])!!
                    west = min(west, latLng[1]); east = max(east, latLng[1])
                    south = min(south, latLng[0]); north = max(north, latLng[0])
                }
            }
            return GeoBounds(west, south, east, north)
        }

        /** Each cell holds its own place, so a resampled value says which cell it came from. */
        fun cellCode(col: Int, row: Int): Float = (row * CODE + col).toFloat()

        /** The window as GDAL reads it: nearest cell, thinned to [window]'s read size. */
        fun read(window: LatLngGridWindow): FloatArray = FloatArray(window.readWidth * window.readHeight) { k ->
            val c = k % window.readWidth
            val r = k / window.readWidth
            val col = window.sourceX + floor((c + 0.5) * window.sourceWidth / window.readWidth).toInt()
            val row = window.sourceY + floor((r + 0.5) * window.sourceHeight / window.readHeight).toInt()
            cellCode(col, row)
        }
    }

    /**
     * A 37 km square survey in GDA94/MGA zone 55 at 100 m, centred on 20.3 S
     * 149 E: two degrees from the zone's central meridian, so it is turned
     * about 0.7 degrees against north.
     */
    private fun mgaSurvey(): Raster {
        val projection = MapProjection.fromProjectedCode(28355)!!
        val centre = projection.forward(-20.3, 149.0)
        val cells = 370
        val transform = GdalDepthImporter.GdalAffineTransform(
            doubleArrayOf(centre[0] - cells * 50.0, 100.0, 0.0, centre[1] + cells * 50.0, 0.0, -100.0)
        )
        return Raster(projection, transform, cells, cells)
    }

    private fun centreOf(window: LatLngGridWindow, col: Int, row: Int): Pair<Double, Double> {
        val b = window.bounds
        val lat = b.north - (row + 0.5) / window.rows * (b.north - b.south)
        val lng = b.west + (col + 0.5) / window.cols * (b.east - b.west)
        return lat to lng
    }

    @Test
    fun `every cell of a UTM survey's grid holds the survey cell really under it`() {
        val survey = mgaSurvey()
        val window = LatLngGridWindow.plan(survey.bounds(), 2048, survey.width, survey.height, survey::toPixel)
        assertNotNull(window)
        window!!
        // Never finer than the survey: about one grid cell to a survey cell.
        assertTrue("cols ${window.cols}", window.cols in 370..380)
        assertTrue("rows ${window.rows}", window.rows in 370..380)

        val values = window.resample(survey.read(window), survey.width, survey.height)
        var checked = 0
        for (row in 0 until window.rows) {
            for (col in 0 until window.cols) {
                val (lat, lng) = centreOf(window, col, row)
                val exact = survey.toPixel(lat, lng)
                val value = values[row * window.cols + col]
                val inside = exact[0] in 1.0..(survey.width - 1.0) && exact[1] in 1.0..(survey.height - 1.0)
                val outside = exact[0] !in -1.0..(survey.width + 1.0) || exact[1] !in -1.0..(survey.height + 1.0)
                if (outside) assertTrue("at $col,$row", value.isNaN())
                if (!inside) continue
                assertTrue("at $col,$row", !value.isNaN())
                val code = value.toInt()
                // The cell read is the one the cell's centre falls in (to well under a cell).
                assertEquals("column at $col,$row", exact[0], code % CODE + 0.5, 0.55)
                assertEquals("row at $col,$row", exact[1], code / CODE + 0.5, 0.55)
                checked++
            }
        }
        assertTrue(checked > 300 * 300)
    }

    @Test
    fun `a thinned UTM grid still puts each cell within one read cell of where it lies`() {
        val survey = mgaSurvey()
        val window = LatLngGridWindow.plan(survey.bounds(), 50, survey.width, survey.height, survey::toPixel)!!
        assertTrue(max(window.cols, window.rows) <= 50)
        assertTrue(window.readWidth < window.sourceWidth)

        val values = window.resample(survey.read(window), survey.width, survey.height)
        val readCellCols = window.sourceWidth.toDouble() / window.readWidth
        val readCellRows = window.sourceHeight.toDouble() / window.readHeight
        for (row in 0 until window.rows) {
            for (col in 0 until window.cols) {
                val value = values[row * window.cols + col]
                if (value.isNaN()) continue
                val (lat, lng) = centreOf(window, col, row)
                val exact = survey.toPixel(lat, lng)
                val code = value.toInt()
                assertTrue("column at $col,$row", abs(code % CODE + 0.5 - exact[0]) <= readCellCols)
                assertTrue("row at $col,$row", abs(code / CODE + 0.5 - exact[1]) <= readCellRows)
            }
        }
    }

    @Test
    fun `a south-up raster comes out with its north row first`() {
        // Ten by eight cells of 0.01 degrees, row 0 along the southern edge.
        val transform = GdalDepthImporter.GdalAffineTransform(doubleArrayOf(149.0, 0.01, 0.0, -20.5, 0.0, 0.01))
        val raster = Raster(MapProjection.Geographic, transform, 10, 8)
        val area = GeoBounds(149.0, -20.5, 149.1, -20.42)
        val window = LatLngGridWindow.plan(area, 2048, 10, 8, raster::toPixel)!!
        assertEquals(10, window.cols)
        assertEquals(8, window.rows)

        val values = window.resample(raster.read(window), 10, 8)
        for (row in 0 until 8) {
            for (col in 0 until 10) assertEquals("at $col,$row", raster.cellCode(col, 7 - row), values[row * 10 + col])
        }
    }

    @Test
    fun `a north-up geographic raster comes out cell for cell`() {
        val transform = GdalDepthImporter.GdalAffineTransform(doubleArrayOf(149.0, 0.01, 0.0, -20.42, 0.0, -0.01))
        val raster = Raster(MapProjection.Geographic, transform, 37, 21)
        val window = LatLngGridWindow.plan(raster.bounds(), 2048, 37, 21, raster::toPixel)!!
        assertEquals(37, window.cols)
        assertEquals(21, window.rows)

        val values = window.resample(raster.read(window), 37, 21)
        for (row in 0 until 21) {
            for (col in 0 until 37) assertEquals("at $col,$row", raster.cellCode(col, row), values[row * 37 + col])
        }
    }

    @Test
    fun `an area beside the survey has no grid`() {
        val survey = mgaSurvey()
        val b = survey.bounds()
        val beside = GeoBounds(b.east + 0.1, b.south, b.east + 0.3, b.north)
        assertNull(LatLngGridWindow.plan(beside, 2048, survey.width, survey.height, survey::toPixel))
    }
}
