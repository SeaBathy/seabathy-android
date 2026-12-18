package au.opendepth.app.fishing

import org.junit.Assert.assertEquals
import org.junit.Test

class ToolMarksLayerTest {

    @Test
    fun pointWithoutIndexIsUnchanged() {
        assertEquals(
            """{"type":"Feature","geometry":{"type":"Point","coordinates":[151.3,-33.8]},""" +
                """"properties":{"colour":"#FBBF24","label":"3"}}""",
            ToolMarksLayer.point(-33.8, 151.3, "#FBBF24", "3")
        )
    }

    @Test
    fun pointCarriesItsIndexForTaps() {
        assertEquals(
            """{"type":"Feature","geometry":{"type":"Point","coordinates":[151.3,-33.8]},""" +
                """"properties":{"colour":"#FBBF24","label":"3","i":2}}""",
            ToolMarksLayer.point(-33.8, 151.3, "#FBBF24", "3", 2)
        )
    }

    @Test
    fun lineWithoutWidthIsUnchanged() {
        assertEquals(
            """{"type":"Feature","geometry":{"type":"LineString","coordinates":[[151.3,-33.8],[151.4,-33.9]]},""" +
                """"properties":{"colour":"#A78BFA","dashed":false}}""",
            ToolMarksLayer.line(listOf(-33.8 to 151.3, -33.9 to 151.4), "#A78BFA")
        )
    }

    @Test
    fun lineCarriesItsWidthAndIndex() {
        assertEquals(
            """{"type":"Feature","geometry":{"type":"LineString","coordinates":[[151.3,-33.8],[151.4,-33.9]]},""" +
                """"properties":{"colour":"#A78BFA","dashed":false,"width":3.2,"i":4}}""",
            ToolMarksLayer.line(listOf(-33.8 to 151.3, -33.9 to 151.4), "#A78BFA", width = 3.2, index = 4)
        )
        assertEquals(
            """{"type":"Feature","geometry":{"type":"LineString","coordinates":[[151.3,-33.8],[151.4,-33.9]]},""" +
                """"properties":{"colour":"#A78BFA","dashed":true,"width":1.6}}""",
            ToolMarksLayer.line(listOf(-33.8 to 151.3, -33.9 to 151.4), "#A78BFA", dashed = true, width = 1.6)
        )
    }
}
