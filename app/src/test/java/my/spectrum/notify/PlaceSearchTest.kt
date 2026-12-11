package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** R9: Photon's answer read into places with a kind, an area and a point (a recorded answer for "mid valley"). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PlaceSearchTest {
    private val json = javaClass.classLoader!!.getResource("photon_mid_valley.json").readText()

    @Test fun readsNamesKindsAreasAndPoints() {
        val found = PlaceSearch.parsePhoton(json)
        assertTrue(found.isNotEmpty())
        val mall = found.first { it.name == "Mid Valley Megamall" }
        assertEquals("Shopping mall", mall.kind)
        assertTrue(mall.area, "Kuala Lumpur" in mall.area)
        assertEquals(3.1176, mall.lat, 0.01); assertEquals(101.677, mall.lng, 0.01)
        assertTrue(found.all { it.name.isNotBlank() })
    }

    @Test fun kindWords() {
        assertEquals("Train station", PlaceSearch.kindWord("railway", "station"))
        assertEquals("Bus stop", PlaceSearch.kindWord("highway", "bus_stop"))
        assertEquals("Fast food", PlaceSearch.kindWord("amenity", "fast_food"))
    }
}
