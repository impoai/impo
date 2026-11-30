package ai.impo.data

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNumbersTest {
    @Test fun countriesCarryFlagAndCallingCode() {
        val us = PhoneNumbers.country("US", Locale.US)
        assertEquals("🇺🇸 +1", us.label)
        assertEquals("United States", us.name)
        assertEquals(44, PhoneNumbers.country("GB", Locale.US).dialCode)
        assertTrue(PhoneNumbers.countries(Locale.US).size > 200)
    }

    @Test fun defaultRegionFallsBackToUnitedStates() {
        assertEquals("CA", PhoneNumbers.defaultRegion("ca"))
        assertEquals("CN", PhoneNumbers.defaultRegion("CN"))
        assertEquals("US", PhoneNumbers.defaultRegion(null))
        assertEquals("US", PhoneNumbers.defaultRegion("XX"))
    }

    @Test fun searchMatchesNameIsoAndCallingCode() {
        val gb = PhoneNumbers.country("GB", Locale.US)
        assertTrue(PhoneNumbers.matches(gb, "king"))
        assertTrue(PhoneNumbers.matches(gb, "gb"))
        assertTrue(PhoneNumbers.matches(gb, "+44"))
        assertFalse(PhoneNumbers.matches(gb, "france"))
    }

    @Test fun searchRanksNamePrefixFirst() {
        val countries = PhoneNumbers.countries(Locale.US)
        val found = PhoneNumbers.search(countries, "ca")
        assertTrue(found.first().name.lowercase().startsWith("ca"))
        assertTrue(found.any { it.region == "CA" })
        assertTrue(PhoneNumbers.search(countries, "zzzz").isEmpty())
    }

    @Test fun formatsAsTyped() {
        assertEquals("(415) 555-0100", PhoneNumbers.formatNational("US", "4155550100"))
        assertEquals("415", PhoneNumbers.formatNational("US", "415"))
        assertTrue(PhoneNumbers.example("US").isNotEmpty())
    }

    @Test fun onlyValidNumbersBecomeE164() {
        assertEquals("+14155550100", PhoneNumbers.e164("US", "4155550100"))
        assertNull(PhoneNumbers.e164("US", "415555"))
        assertEquals("+442079460958", PhoneNumbers.e164("GB", "02079460958"))
    }

    @Test fun pastedInternationalNumberPicksItsCountry() {
        assertEquals("GB" to "02079460958", PhoneNumbers.splitInternational("+44 20 7946 0958", "US"))
        assertEquals("GB" to "07400123456", PhoneNumbers.splitInternational("+44 7400 123456", "US"))
        assertEquals("07400 123456", PhoneNumbers.formatNational("GB", "07400123456"))
        assertEquals("7400 123456", PhoneNumbers.formatNational("GB", "7400123456"))
        assertEquals("+447400123456", PhoneNumbers.e164("GB", "7400123456"))
        assertEquals("GB" to "7400", PhoneNumbers.splitInternational("+44 7400", "US"))
        assertEquals("CA" to "6135550100", PhoneNumbers.splitInternational("+1 613 555 0100", "US"))
        assertEquals("US" to "", PhoneNumbers.splitInternational("+1", "US"))
        assertNull(PhoneNumbers.splitInternational("+", "US"))
    }

    @Test fun displaysForTheCodeStep() {
        assertEquals("🇺🇸 +1 415 555 0100", PhoneNumbers.display("+14155550100"))
        assertEquals("🇬🇧 +44 20 7946 0958", PhoneNumbers.display("+442079460958"))
    }
}
