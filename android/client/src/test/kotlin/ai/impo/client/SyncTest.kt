package ai.impo.client

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SyncTest {
    private val wire = ": keepalive\n\nevent: version\ndata: {\"version\":124}\n\n: keepalive\n\n" +
        "event: changed\ndata: {\"version\":125,\"resources\":[\"today\",\"readState\"]}\n\n" +
        "event: changed\ndata: {\"version\":126,\"resources\":[\"deviceInvocations\"],\"deviceId\":\"phone\"}\n\n"

    private fun events(bytes: ByteArray, parser: SseMessageParser = SseMessageParser()) = parser.feed(bytes).mapNotNull(::decodeSyncEvent)

    @Test fun namedEventsParseAcrossEverySplitAndLineEnding() {
        val expected = listOf(SyncEvent.Version(124), SyncEvent.Changed(125, setOf("today", "readState")),
            SyncEvent.Changed(126, setOf("deviceInvocations"), "phone"))
        for (ending in listOf("\n", "\r\n", "\r")) {
            val bytes = wire.replace("\n", ending).toByteArray()
            for (split in 0..bytes.size) {
                val parser = SseMessageParser()
                assertEquals(expected, events(bytes.copyOfRange(0, split), parser) + events(bytes.copyOfRange(split, bytes.size), parser))
            }
        }
    }
    @Test fun keepalivesAndUnknownEventsYieldNothing() {
        assertEquals(emptyList<SyncEvent>(), events(": keepalive\n\nevent: later\ndata: {}\n\ndata: {\"version\":1}\n\n".toByteArray()))
        assertEquals(SyncEvent.Changed(3, setOf("conversation:abc-def")),
            decodeSyncEvent(SseMessage("changed", """{"version":3,"resources":["conversation:ABC-DEF"],"later":true}""")))
        assertThrows(ProtocolException::class.java) { decodeSyncEvent(SseMessage("version", """{"version":"1"}""")) }
        assertThrows(ProtocolException::class.java) { decodeSyncEvent(SseMessage("changed", """{"version":1}""")) }
        assertThrows(ProtocolException::class.java) { SseMessageParser(8).feed("data: 123456789\n\n".toByteArray()) }
    }

    @Test fun versionRefreshesEverythingOnlyWhenItMoved() {
        val tracker = SyncTracker { null }
        assertEquals(SyncNotice(5, all = true), tracker.apply(SyncEvent.Version(5)))
        // A reconnect with nothing new refetches nothing.
        assertNull(tracker.apply(SyncEvent.Version(5)))
        assertEquals(SyncNotice(9, all = true), tracker.apply(SyncEvent.Version(9)))
        assertEquals(9L, tracker.lastVersion)
    }
    @Test fun changedNamesResourcesAndOldNoticesAreDropped() {
        val tracker = SyncTracker { null }
        tracker.apply(SyncEvent.Version(10))
        assertNull(tracker.apply(SyncEvent.Changed(10, setOf("today"))))
        assertEquals(SyncNotice(11, all = false, setOf("today")), tracker.apply(SyncEvent.Changed(11, setOf("today"))))
        assertEquals(SyncNotice(12, all = true), tracker.apply(SyncEvent.Changed(12, emptySet())))
        assertNull(tracker.apply(SyncEvent.Changed(11, setOf("tasks"))))
    }
    @Test fun deviceNoticesForAnotherDeviceAreIgnored() {
        var device: String? = "mine"
        val tracker = SyncTracker { device }
        tracker.apply(SyncEvent.Version(1))
        assertNull(tracker.apply(SyncEvent.Changed(2, setOf("deviceInvocations"), "other")))
        assertEquals(setOf("mainChat"), tracker.apply(SyncEvent.Changed(3, setOf("deviceRecoveries", "mainChat"), "other"))!!.resources)
        assertEquals(setOf("deviceInvocations"), tracker.apply(SyncEvent.Changed(4, setOf("deviceInvocations"), "MINE"))!!.resources)
        // Before this device is registered it cannot tell, so it reads (and registers).
        device = null
        assertEquals(setOf("deviceInvocations"), tracker.apply(SyncEvent.Changed(5, setOf("deviceInvocations"), "other"))!!.resources)
        assertEquals(5L, tracker.lastVersion)
    }

    @Test fun planRefreshesShownAndMarksTheRestStale() {
        val shown = setOf("today", "readState", "conversation:t1")
        assertEquals(SyncPlan(setOf("today"), setOf("memories")), planSync(SyncNotice(4, false, setOf("today", "memories")), shown))
        val all = planSync(SyncNotice(4, true), shown)
        assertEquals(shown, all.refresh)
        assertEquals(SyncResources - shown, all.stale)
        // An answer already read at the notice's version (or newer) shows the change.
        assertEquals(setOf("today", "conversation:t1"), planSync(SyncNotice(4, true), shown, mapOf("readState" to 4L, "today" to 3L)).refresh)
    }
    @Test fun noticesMergeIntoOne() {
        assertEquals(SyncNotice(3, false, setOf("a", "b")), SyncNotice(2, false, setOf("a")) + SyncNotice(3, false, setOf("b")))
        assertEquals("everything up to 1, and a up to 3", SyncNotice(1, true, newer = mapOf("a" to 3L)), SyncNotice(3, false, setOf("a")) + SyncNotice(1, true))
        assertEquals("a change the notice for everything already covers", SyncNotice(4, true), SyncNotice(4, true) + SyncNotice(2, false, setOf("a")))
        assertEquals(SyncNotice(5, true, newer = mapOf("a" to 7L)), SyncNotice(3, true, newer = mapOf("a" to 7L, "b" to 4L)) + SyncNotice(5, true))
        assertEquals(SyncNotice(5, true, newer = mapOf("a" to 8L)), SyncNotice(5, true, newer = mapOf("a" to 6L)) + SyncNotice(8, false, setOf("a")))
    }
    @Test fun aWriteInTheFirstVersionsWindowReadsOnlyWhatItChanged() {
        val shown = setOf("profile", "readState", "mainChat", "family", "tasks", "connectors")
        val switchReads = mapOf("profile" to 5L, "readState" to 5L, "mainChat" to 5L, "family" to 5L)
        val first = SyncTracker { "phone" }
        val merged = first.apply(SyncEvent.Version(5))!! + first.apply(SyncEvent.Changed(6, setOf("profile")))!!
        val plan = planSync(merged, shown, switchReads)
        assertEquals("the lists the switch did not read, and the written profile", setOf("tasks", "connectors", "profile"), plan.refresh)
        assertEquals(SyncResources - shown, plan.stale)
        assertEquals("the same notice seen apart reads the same", plan.refresh,
            planSync(SyncNotice(5, true), shown, switchReads).refresh + planSync(SyncNotice(6, false, setOf("profile")), shown, switchReads).refresh)
        assertEquals("a write to what is not on screen marks it stale", setOf("conversation:t9") + (SyncResources - shown),
            planSync(SyncNotice(5, true, newer = mapOf("conversation:t9" to 6L)), shown, switchReads).stale)
    }
    @Test fun noticesWithin250msAreHandledAsOneRefetch() = runTest {
        val input = MutableSharedFlow<SyncNotice>()
        val out = mutableListOf<SyncNotice>()
        val job = launch { input.coalesced(250).toList(out) }
        runCurrent()
        input.emit(SyncNotice(1, false, setOf("today")))
        advanceTimeBy(100); input.emit(SyncNotice(2, false, setOf("readState")))
        advanceTimeBy(100); input.emit(SyncNotice(3, false, setOf("tasks")))
        advanceTimeBy(49); runCurrent()
        assertTrue(out.isEmpty())
        advanceTimeBy(2); runCurrent()
        assertEquals(listOf(SyncNotice(3, false, setOf("today", "readState", "tasks"))), out)
        advanceTimeBy(1_000); input.emit(SyncNotice(4, false, setOf("gadgets")))
        advanceTimeBy(251); runCurrent()
        assertEquals(SyncNotice(4, false, setOf("gadgets")), out.last())
        assertEquals(2, out.size)
        job.cancel()
    }

    @Test fun reconnectBacksOffToThirtySeconds() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), (0..6).map(::syncReconnectDelayMillis))
    }
    @Test fun streamReconnectsWithBackoffAndResetsAfterAnEvent() = runTest {
        val waits = mutableListOf<Long>()
        var opens = 0
        val seen = mutableListOf<SyncEvent>()
        val connections = mutableListOf<Boolean>()
        val job = launch {
            runSyncStream(open = {
                opens++
                flow { if (opens == 3) { emit(SyncEvent.Version(7)) }; throw java.io.IOException("broken") }
            }, onEvent = { seen += it }, wait = { waits += it; if (waits.size == 4) throw CancellationException("done") },
                onConnected = { connections += it })
        }
        job.join()
        assertEquals(listOf(SyncEvent.Version(7)), seen)
        assertEquals(listOf(false, false, true, false, false), connections)
        // Fails twice (1 s, 2 s), then a connection delivered an event, so the count starts over.
        assertEquals(listOf(1_000L, 2_000L, 1_000L, 2_000L), waits)
    }

    @Test fun personEventsDecodeAndCarryNoVersion() {
        assertEquals(SyncEvent.SessionChanged("s1", "o1", 41), decodeSyncEvent(SseMessage("readState", """{"sessionId":"s1","ownerId":"o1","lastReadSeq":41}""")))
        assertEquals("an item arrived or the person began to follow: no cursor", SyncEvent.SessionChanged("s1", "o1"),
            decodeSyncEvent(SseMessage("readState", """{"sessionId":"s1","ownerId":"o1","later":true}""")))
        assertThrows(ProtocolException::class.java) { decodeSyncEvent(SseMessage("readState", """{"ownerId":"o1"}""")) }
        assertNull("a notice is for Desktop only, so the phone ignores it", decodeSyncEvent(SseMessage("notice",
            """{"eventId":"e1","sessionId":"s1","ownerId":"o1","category":"tasks","targetId":"t1","title":"Failed: Research today's AI news","body":"The travel service is unavailable.","failed":true}""")))
        val tracker = SyncTracker { null }
        tracker.apply(SyncEvent.Version(5))
        assertNull(tracker.apply(SyncEvent.SessionChanged("s1")))
        assertEquals(5L, tracker.lastVersion)
    }

    @Test fun presenceIsAPersonEventWithoutAnOwnerVersionOrARefresh() {
        val event = SyncEvent.PresenceChanged(MemberPresence("u2", true))
        assertEquals(event, decodeSyncEvent(SseMessage("presence", """{"userId":"u2","online":true}""")))
        for (bad in listOf("{}", """{"online":true}""", """{"userId":"u2"}""", """{"userId":"u2","online":"false"}""")) {
            assertThrows(ProtocolException::class.java) { decodeSyncEvent(SseMessage("presence", bad)) }
        }
        val tracker = SyncTracker { null }
        tracker.apply(SyncEvent.Version(8))
        assertNull(tracker.apply(event))
        assertEquals(8L, tracker.lastVersion)
        val stream = AccountStream { "phone" }
        assertEquals(AccountStreamStep(), stream.apply(event, personal = false))
        assertEquals(AccountStreamStep(), stream.apply(event, personal = true))
    }

    @Test fun onlyAGroupClientCanReadItsMembersPresence() = runBlocking {
        MockWebServer().use { server ->
            val personal = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            val group = "2830a732-7980-42e9-9e09-c9c44a87aaa3"
            assertTrue(runCatching { personal.groupPresence() }.exceptionOrNull() is IllegalArgumentException)
            server.enqueue(MockResponse().setBody("""{"people":[{"userId":"u2","online":false},{"userId":"u3","online":true}]}"""))
            assertEquals(listOf(MemberPresence("u2", false), MemberPresence("u3", true)), personal.forOwner(group).groupPresence())
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/api/v1/family/presence", request.path)
            assertEquals(group, request.getHeader(OWNER_HEADER))
        }
    }

    @Test fun eventsStreamSendsItsDeviceAndStartsWithVersion() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(wire))
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            assertEquals(3, client.events("11111111-1111-4111-8111-111111111111").toList().size)
            val request = server.takeRequest()
            assertEquals("/api/v1/events?device=11111111-1111-4111-8111-111111111111&client=android", request.path)
            assertEquals("text/event-stream", request.getHeader("Accept"))
            assertEquals("Bearer token", request.getHeader("Authorization"))

            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("event: changed\ndata: {\"version\":2,\"resources\":[]}\n\n"))
            assertThrows(ProtocolException::class.java) { runBlocking { client.events().toList() } }
            assertEquals("/api/v1/events", server.takeRequest().path)
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"code":"events_unavailable","message":"Updates are reconnecting.","retryable":true}}"""))
            assertEquals(503, (runCatching { client.events().toList() }.exceptionOrNull() as ApiException).statusCode)
        } finally { server.shutdown() }
    }
    @Test fun eventsStreamOutlivesTheNormalReadTimeout() {
        // Keepalives come every 25 s; the stream's read timeout must allow two of them to be late.
        assertTrue(SYNC_READ_TIMEOUT_SECONDS >= 60)
    }
    @Test fun firstPageReadsReportTheirDataVersion() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            val answered = mutableMapOf<String, Long>()
            client.onDataVersion = { resource, version -> answered[resource] = version }
            server.enqueue(MockResponse().setHeader("Impo-Data-Version", "41").setBody("""{"tasks":[]}"""))
            client.tasks()
            server.enqueue(MockResponse().setHeader("Impo-Data-Version", "42").setBody("""{"tasks":[]}"""))
            client.tasks(echoNoteId = "note")
            server.enqueue(MockResponse().setBody("""{"schedules":[]}"""))
            client.scheduledTasks()
            assertEquals(mapOf("tasks" to 41L), answered)
        } finally { server.shutdown() }
    }
    @Test fun readsMapToTheirResources() {
        assertEquals("today", syncResourceForRead(listOf("today", "briefs"), mapOf("limit" to "10")))
        assertNull(syncResourceForRead(listOf("today", "briefs"), mapOf("cursor" to "c")))
        assertEquals("mainChat", syncResourceForRead(listOf("conversation"), mapOf("afterSequence" to "3")))
        assertNull(syncResourceForRead(listOf("conversation"), mapOf("beforeSequence" to "3")))
        assertEquals("the newest page is a first page", "mainChat", syncResourceForRead(listOf("conversation"), mapOf("beforeSequence" to NEWEST_SEQUENCE.toString(), "limit" to "30")))
        assertEquals(conversationResource("abc"), syncResourceForRead(listOf("tasks", "abc", "conversation"), mapOf("beforeSequence" to NEWEST_SEQUENCE.toString())))
        assertNull(syncResourceForRead(listOf("tasks", "abc", "conversation"), mapOf("beforeSequence" to "12")))
        assertEquals("conversation:abc", syncResourceForRead(listOf("tasks", "ABC", "conversation"), emptyMap()))
        assertNull(syncResourceForRead(listOf("listening", "sessions"), emptyMap()))
        assertEquals(conversationResource("ABC"), "conversation:abc")
    }
}
