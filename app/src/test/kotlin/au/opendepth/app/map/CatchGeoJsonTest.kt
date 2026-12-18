package au.opendepth.app.map

import au.opendepth.app.model.Catch
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test

class CatchGeoJsonTest {

    @Test
    fun `each catch is a point with its id, badge and species`() {
        val json = CatchGeoJson.build(
            listOf(
                Catch(id = "a", takenMillis = 1L, lat = -33.85, lng = 151.25, species = "Snapper \"big\"", kept = true),
                Catch(id = "b", takenMillis = 2L, lat = -42.88, lng = 147.33, kept = false),
                Catch(id = "c", takenMillis = 3L, lat = Double.NaN, lng = 147.33)
            )
        )
        val features = JsonParser.parseString(json).asJsonObject.getAsJsonArray("features")
        assertEquals(2, features.size())
        val a = features[0].asJsonObject
        assertEquals(151.25, a.getAsJsonObject("geometry").getAsJsonArray("coordinates")[0].asDouble, 0.0)
        val props = a.getAsJsonObject("properties")
        assertEquals("a", props.get(CatchGeoJson.ID).asString)
        assertEquals(CatchGeoJson.ICON_KEPT, props.get(CatchGeoJson.ICON).asString)
        assertEquals("Snapper \"big\"", props.get(CatchGeoJson.LABEL).asString)
        val b = features[1].asJsonObject.getAsJsonObject("properties")
        assertEquals(CatchGeoJson.ICON_RELEASED, b.get(CatchGeoJson.ICON).asString)
        assertEquals("", b.get(CatchGeoJson.LABEL).asString)
    }
}
