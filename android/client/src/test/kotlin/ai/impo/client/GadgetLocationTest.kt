package ai.impo.client

import org.junit.Assert.*
import org.junit.Test

class GadgetLocationTest {
    private val city = GadgetLocation("ip", "Shenzhen", "Guangdong", "CN", 22.5, 114.1, "2026-11-24T00:00:00Z")
    @Test fun cityLineAndPinStayApproximateWhenOffline() {
        val gadget = Gadget("p", "desk", "Desk", online = false, location = city)
        assertEquals("Near Shenzhen, CN", gadget.locationLabel)
        assertTrue(city.showsPin)
        assertEquals(25_000.0, GadgetLocation.MapRadius, 0.0)
        assertNull(gadget.copy(location = null).locationLabel)
    }
    @Test fun invalidCoordinatesOrMissingCityNeverGetPins() {
        assertFalse(city.copy(latitude = 91.0).showsPin)
        assertFalse(city.copy(longitude = Double.NaN).showsPin)
        assertFalse(city.copy(city = " ").showsPin)
        assertNull(city.copy(city = "").label)
    }
}
