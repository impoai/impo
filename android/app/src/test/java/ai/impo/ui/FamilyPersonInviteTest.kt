package ai.impo.ui

import ai.impo.TestAppCatalog
import ai.impo.client.InviteContact
import ai.impo.data.PhoneNumbers
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule

class FamilyPersonInviteTest {
    @get:Rule val translations: TestRule = TestAppCatalog()

    @Test fun emailAndPhoneUseTheSameField() {
        assertEquals(InviteContact.Email("123alice@example.com"), PersonInviteInput.parse(" 123Alice@Example.COM ", "US"))
        assertNull(PersonInviteInput.parse("alice@example", "US"))
        assertNull(PersonInviteInput.parse("a b@example.com", "US"))
        assertNull(PersonInviteInput.parse("1-800-FLOWERS", "US"))
        assertNull(PersonInviteInput.parse("555", "US"))
        assertNull(PersonInviteInput.parse("   ", "US"))
        assertNull(PersonInviteInput.parse("650\t253 0000", "US"))
        assertTrue(PersonInviteInput.showsCountry(""))
        assertTrue(PersonInviteInput.showsCountry("(415) 555"))
        assertFalse(PersonInviteInput.showsCountry("alice"))
        assertFalse(PersonInviteInput.showsCountry("+86 138"))
    }

    @Test fun theCountryComesFromTheDeviceRegionThenTheInterfaceLanguage() {
        val china = PersonInviteInput.region(null, Locale.forLanguageTag("zh-CN"))
        assertEquals("CN", china)
        assertEquals(86, PhoneNumbers.country(china).dialCode)
        assertEquals("CN", PersonInviteInput.region("cn", Locale.US))
        assertEquals("TW", PersonInviteInput.region("", Locale.forLanguageTag("zh-TW")))
        assertEquals("GB", PersonInviteInput.region("GB", Locale.forLanguageTag("zh-CN")))
        assertEquals("US", PersonInviteInput.region(null, Locale.ENGLISH))
    }

    @Test fun phoneNumbersBecomeE164FromTheCountryOrTheirOwnPrefix() {
        assertEquals(InviteContact.Phone("+8613800138000"), PersonInviteInput.parse("138 0013 8000", "CN"))
        assertEquals(InviteContact.Phone("+16502530000"), PersonInviteInput.parse("(650) 253-0000", "US"))
        assertEquals(InviteContact.Phone("+8613800138000"), PersonInviteInput.parse("+86 138 0013 8000", "US"))
        assertNull(PersonInviteInput.parse("+86 +138 0013 8000", "US"))
        assertEquals("+86 138 0013 8000", PersonInviteInput.spoken("+8613800138000"))
        assertEquals("+1 650 253 0000", PersonInviteInput.spoken("+16502530000"))
    }
}
