package ai.impo.client

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class AccountStreamTest {
    private val phone = "11111111-1111-4111-8111-111111111111"

    @Test fun aGroupTurnsDeviceCallIsClaimedWhileAnotherGroupIsOpen() {
        val stream = AccountStream { "phone" }
        assertEquals("each connection reads the calls queued while it was closed", AccountStreamStep(pollDevice = true),
            stream.apply(SyncEvent.Version(40), personal = false))
        assertEquals("The Smiths is open and a Chens turn queued a call for this phone", AccountStreamStep(pollDevice = true),
            stream.apply(SyncEvent.Changed(41, setOf("deviceInvocations"), "PHONE"), personal = false))
        assertEquals("another device's call", AccountStreamStep(), stream.apply(SyncEvent.Changed(42, setOf("deviceInvocations"), "laptop"), personal = false))
        assertEquals("an old notice", AccountStreamStep(), stream.apply(SyncEvent.Changed(41, setOf("deviceInvocations"), "phone"), personal = false))
        assertEquals(AccountStreamStep(pollDevice = true), stream.apply(SyncEvent.Changed(43, setOf("deviceInvocations", "mainChat"), "phone"), personal = false))
        assertEquals(43L, stream.version)
    }

    @Test fun beforeThisDeviceIsRegisteredEveryCallNoticeReads() {
        var device: String? = null
        val stream = AccountStream { device }
        stream.apply(SyncEvent.Version(1), personal = false)
        assertTrue(stream.apply(SyncEvent.Changed(2, setOf("deviceInvocations"), "laptop"), personal = false).pollDevice)
        device = "phone"
        assertFalse(stream.apply(SyncEvent.Changed(3, setOf("deviceInvocations"), "laptop"), personal = false).pollDevice)
    }

    @Test fun inPersonalTheAccountStreamIsTheOpenSpacesStream() {
        val stream = AccountStream { "phone" }
        assertEquals(AccountStreamStep(pollDevice = true, space = true), stream.apply(SyncEvent.Version(7), personal = true))
        assertEquals(AccountStreamStep(space = true), stream.apply(SyncEvent.Changed(8, setOf("mainChat", "readState", "notificationSettings")), personal = true))
        assertEquals(AccountStreamStep(pollDevice = true, space = true), stream.apply(SyncEvent.Changed(9, setOf("deviceInvocations", "tasks"), "phone"), personal = true))
        assertEquals("the space reads what changed while away", AccountStreamStep(pollDevice = true, space = true),
            stream.apply(SyncEvent.Version(12), personal = true))
    }

    @Test fun withAGroupOpenOnlyWhatIsTheSameInEverySpaceIsRead() {
        val stream = AccountStream { "phone" }
        stream.apply(SyncEvent.Version(20), personal = false)
        assertEquals(AccountStreamStep(account = SyncNotice(21, false, setOf("readState"))),
            stream.apply(SyncEvent.Changed(21, setOf("readState", "mainChat", "tasks", "today")), personal = false))
        assertEquals("Personal's own resources are read when Personal opens", AccountStreamStep(),
            stream.apply(SyncEvent.Changed(22, setOf("connectors", "profile", "profileResearch", FAMILY_RESOURCE, "deviceRecoveries")), personal = false))
        assertEquals(AccountStreamStep(account = SyncNotice(23, false, setOf("notificationSettings", FAMILY_INVITES_RESOURCE))),
            stream.apply(SyncEvent.Changed(23, setOf("notificationSettings", FAMILY_INVITES_RESOURCE)), personal = false))
        assertEquals("anything may have changed", AccountStreamStep(pollDevice = true, account = SyncNotice(24, true)),
            stream.apply(SyncEvent.Changed(24, emptySet()), personal = false))
        assertEquals(setOf("notificationSettings", "readState", FAMILY_INVITES_RESOURCE), AccountSyncResources)
    }

    @Test fun aReconnectReadsPendingCallsAndWhatChangedWhileAway() {
        val stream = AccountStream { "phone" }
        assertEquals("the first connection: the Group's own stream reads the space", AccountStreamStep(pollDevice = true),
            stream.apply(SyncEvent.Version(30), personal = false))
        assertEquals("nothing changed while away: only the pending calls", AccountStreamStep(pollDevice = true),
            stream.apply(SyncEvent.Version(30), personal = false))
        assertEquals(AccountStreamStep(pollDevice = true, account = SyncNotice(33, true)), stream.apply(SyncEvent.Version(33), personal = false))
        assertEquals("a switch to Personal starts from the stream's version", 33L, stream.version)
    }

    @Test fun personEventsAreLeftToTheCaller() {
        val stream = AccountStream { "phone" }
        stream.apply(SyncEvent.Version(5), personal = false)
        assertEquals(AccountStreamStep(), stream.apply(SyncEvent.SessionChanged("s1", "chens", 4), personal = false))
        assertEquals(AccountStreamStep(), stream.apply(SyncEvent.SessionChanged("s1"), personal = true))
        assertEquals(5L, stream.version)
    }

    @Test fun theAccountStreamCarriesTheDeviceAndAGroupsStreamDoesNot() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            repeat(2) { server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("event: version\ndata: {\"version\":1}\n\n")) }
            val account = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            assertEquals(listOf(SyncEvent.Version(1)), account.events(phone).toList())
            assertEquals(listOf(SyncEvent.Version(1)), account.forOwner("chens").events().toList())
            val personal = server.takeRequest()
            assertEquals("/api/v1/events?device=$phone&client=android", personal.path)
            assertNull(personal.getHeader(OWNER_HEADER))
            val group = server.takeRequest()
            assertEquals("two streams never share a device id", "/api/v1/events", group.path)
            assertEquals("chens", group.getHeader(OWNER_HEADER))
        } finally { server.shutdown() }
    }
}
