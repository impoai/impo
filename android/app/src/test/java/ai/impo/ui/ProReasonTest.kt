package ai.impo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProReasonTest {
    @Test fun eachRouteOpensItsReason() {
        assertEquals(ProReason.BOOST, ProReason.from("boost"))
        assertEquals(ProReason.POWER, ProReason.from("power"))
        assertEquals(ProReason.REWIND, ProReason.from("rewind"))
        assertEquals(ProReason.PLAN, ProReason.from(null))
        assertEquals(ProReason.PLAN, ProReason.from("unknown"))
    }

    @Test fun onlyAPurchaseOpenedFromTheBoostPageReturnsToIt() {
        val bought = BoostPurchase.of(ProReason.BOOST, "alice|owner:group-1", "boost-page", 1_000)!!
        fun returns(account: String? = "alice|owner:group-1", page: String? = "boost-page", pro: Boolean = true, front: Boolean = true, now: Long = 61_000) =
            bought.returns(account, page, pro, front, now)
        assertTrue(returns())
        assertFalse("Free until the server says Pro", returns(pro = false))
        assertFalse("waits for the app to come back", returns(front = false))
        assertFalse("another Group", returns(account = "alice|owner:group-2"))
        assertFalse("another account", returns(account = "bob|owner:group-1"))
        assertFalse("the Boost page is not behind the paywall", returns(page = null))
        assertFalse("another visit of the Boost page", returns(page = "boost-page-2"))
        assertTrue(returns(now = 1_000 + BoostPurchase.WINDOW_MILLIS))
        assertFalse("too late", returns(now = 1_001 + BoostPurchase.WINDOW_MILLIS))
        assertFalse("the clock went back", returns(now = 999))
    }

    @Test fun otherPaywallsKeepNoReturn() {
        assertNull(BoostPurchase.of(ProReason.PLAN, "alice|owner:group-1", "boost-page", 0))
        assertNull(BoostPurchase.of(ProReason.POWER, "alice|owner:group-1", "boost-page", 0))
        assertNull("opened from Usage or Settings", BoostPurchase.of(ProReason.BOOST, "alice|owner:group-1", null, 0))
        assertNull(BoostPurchase.of(ProReason.BOOST, null, "boost-page", 0))
    }
}
