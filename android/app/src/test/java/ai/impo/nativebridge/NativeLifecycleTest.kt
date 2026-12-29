package ai.impo.nativebridge

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class NativeLifecycleTest {
    @Test fun disablingLocationBeforeDelayedStartupNeverRegistersUpdates() {
        var registrations = 0
        var removals = 0
        val subscription = LocationSubscription(register = { registrations += 1; true }, unregister = { removals += 1 })
        subscription.stop()
        subscription.start()
        subscription.start()
        subscription.stop()

        assertEquals(0, registrations)
        assertEquals(1, removals)
        assertFalse(subscription.active)
    }

    @Test fun disablingLocationDuringRegistrationRemovesTheCompletedSubscription() {
        val entered = CountDownLatch(1)
        val finishRegistration = CountDownLatch(1)
        val stopRequested = CountDownLatch(1)
        val platformActive = AtomicBoolean(false)
        val registrations = AtomicInteger()
        val removals = AtomicInteger()
        val subscription = LocationSubscription(register = {
            registrations.incrementAndGet()
            entered.countDown()
            check(finishRegistration.await(5, TimeUnit.SECONDS))
            platformActive.set(true)
            true
        }, unregister = { platformActive.set(false); removals.incrementAndGet(); Unit })
        val executor = Executors.newFixedThreadPool(2)
        try {
            val start = executor.submit { subscription.start() }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val stop = executor.submit { stopRequested.countDown(); subscription.stop() }
            assertTrue(stopRequested.await(5, TimeUnit.SECONDS))
            finishRegistration.countDown()
            start.get(5, TimeUnit.SECONDS)
            stop.get(5, TimeUnit.SECONDS)
            subscription.start()

            assertFalse(platformActive.get())
            assertFalse(subscription.active)
            assertEquals(1, registrations.get())
            assertEquals(1, removals.get())
        } finally {
            finishRegistration.countDown()
            executor.shutdownNow()
        }
    }
}
