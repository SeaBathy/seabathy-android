package au.opendepth.app.geotiff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A grid smaller than its file keeps each cell's shallowest depth (a one-pixel
 * shoal survives), single-strip files with TIFF's "whole image" RowsPerStrip
 * read in full, and PixelIsPoint files are placed as GDAL places them.
 */
class GeoTiffShoalAndPlacementTest {

    @get:Rule
    val folder = TemporaryFolder()

    // A 200 x 100 survey at 0.005 deg, read into a 50 x 25 grid (4 x 4 source pixels a cell).
    // The shoal pixel (101, 51) is not under any cell centre, so one pixel per cell misses it.
    private val shoalCol = 101
    private val shoalRow = 51
    private val shoalLng = 147.0 + (shoalCol + 0.5) * 0.005
    private val shoalLat = -18.0 - (shoalRow + 0.5) * 0.005

    private fun survey(name: String, value: (Int, Int) -> Float) = SyntheticGeoTiff.write(
        file = folder.newFile(name),
        width = 200,
        height = 100,
        originX = 147.0,
        originY = -18.0,
        pixelSizeX = 0.005,
        pixelSizeY = 0.005,
        sample = value
    )

    @Test
    fun `a one-pixel shoal survives a grid smaller than the file`() {
        val file = survey("shoal.tif") { c, r -> if (c == shoalCol && r == shoalRow) -2f else -15f }
        val result = GeoTiffReader.read(file, maxDimension = 50) as GeoTiffReader.Result.Depth
        assertEquals(50, result.grid.cols)
        assertFalse(result.positiveDownConverted)
        assertEquals(-2.0, result.grid.sampleMetres(shoalLat, shoalLng)!!, 1e-6)
        assertEquals(-2.0, result.grid.shallowestMetres, 1e-6)
        assertEquals(-15.0, result.grid.deepestMetres, 1e-6)
        // Away from the shoal the seabed is as it was.
        assertEquals(-15.0, result.grid.sampleMetres(-18.05, 147.05)!!, 1e-6)
    }

    @Test
    fun `positive-down soundings keep their shallowest value too`() {
        val file = survey("soundings.tif") { c, r -> if (c == shoalCol && r == shoalRow) 2f else 15f }
        val result = GeoTiffReader.read(file, maxDimension = 50) as GeoTiffReader.Result.Depth
        assertTrue(result.positiveDownConverted)
        assertEquals(-2.0, result.grid.sampleMetres(shoalLat, shoalLng)!!, 1e-6)
        assertEquals(-2.0, result.grid.shallowestMetres, 1e-6)
        assertEquals(-15.0, result.grid.deepestMetres, 1e-6)
    }

    @Test
    fun `a single strip marked whole-image reads every row`() {
        val width = 20
        val height = 30
        val file = PredictorEncodedGeoTiff.writeFloat32(
            file = folder.newFile("one-strip.tif"),
            width = width,
            height = height,
            originX = 147.0,
            originY = -18.0,
            pixelSizeX = 0.01,
            pixelSizeY = 0.01,
            rowsPerStripTag = -1   // 0xFFFFFFFF, TIFF's default
        ) { column, row -> -(row * width + column + 1).toFloat() }

        val result = GeoTiffReader.read(file) as GeoTiffReader.Result.Depth
        assertEquals(width * height, result.grid.coveredCells)
        // The last row, middle of its last pixel.
        val lat = -18.0 - (height - 0.5) * 0.01
        val lng = 147.0 + (width - 0.5) * 0.01
        assertEquals(-(width * height).toDouble(), result.grid.sampleMetres(lat, lng)!!, 1e-4)
    }

    @Test
    fun `a PixelIsPoint file sits half a pixel north-west of the same file marked PixelIsArea`() {
        fun write(name: String, keys: List<Int>) = SyntheticGeoTiff.write(
            file = folder.newFile(name),
            width = 10,
            height = 10,
            originX = 147.0,
            originY = -18.0,
            pixelSizeX = 0.01,
            pixelSizeY = 0.01,
            geoKeys = keys
        ) { column, _ -> -(column + 1).toFloat() }

        val area = GeoTiffReader.read(write("area.tif", SyntheticGeoTiff.geographicKeys(4326)))
        val point = GeoTiffReader.read(
            write(
                "point.tif",
                listOf(1, 1, 0, 3) + listOf(1024, 0, 1, 2) + listOf(1025, 0, 1, 2) + listOf(2048, 0, 1, 4326)
            )
        )
        assertEquals(147.0, area.bounds.west, 1e-9)
        assertEquals(-18.0, area.bounds.north, 1e-9)
        assertEquals(147.0 - 0.005, point.bounds.west, 1e-9)
        assertEquals(-18.0 + 0.005, point.bounds.north, 1e-9)
        assertEquals(area.bounds.east - 0.005, point.bounds.east, 1e-9)
        assertEquals(area.bounds.south + 0.005, point.bounds.south, 1e-9)
    }
}
