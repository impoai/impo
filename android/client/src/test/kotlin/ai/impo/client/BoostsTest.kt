package ai.impo.client

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class BoostsTest {
    private val person = """{"userId":"bob","name":"Bob","imageUrl":null,"self":false}"""
    private val me = """{"userId":"alice","name":"Alice","imageUrl":null,"self":true}"""

    @Test fun groupBoostsReadPostAndStopUseTheContractRoutes(): Unit = runBlocking {
        MockWebServer().use { server ->
            val group = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true, owner = "group-1")
            val mine = """{"total":2,"free":1,"placed":[{"id":"b1","ownerId":"group-1","name":"Weekend","picture":null,"since":"2026-12-14T08:00:00.000Z","endsAt":null}]}"""
            server.enqueue(MockResponse().setBody("""{"boosts":[{"id":"b1","person":$me,"since":"2026-12-14T08:00:00.000Z","endsAt":null}],"mine":$mine}"""))
            val read = group.familyBoosts()
            assertEquals(1, read.boosts.size)
            assertEquals(1, read.mine.free)
            assertTrue(read.mine.placed.single().stoppable)
            server.takeRequest().let {
                assertEquals("GET", it.method)
                assertEquals("/api/v1/family/boosts", it.path)
                assertEquals("group-1", it.getHeader(OWNER_HEADER))
            }
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"boosts":[],"mine":{"total":2,"free":0,"placed":[]}}"""))
            assertEquals(0, group.boostFamily().mine.free)
            server.takeRequest().let {
                assertEquals("POST", it.method)
                assertEquals("/api/v1/family/boosts", it.path)
                assertEquals("{}", it.body.readUtf8())
            }
            server.enqueue(MockResponse().setBody("""{"mine":$mine}"""))
            assertEquals(2, group.myBoosts().total)
            server.takeRequest().let {
                assertEquals("/api/v1/boosts", it.path)
                assertNull(it.getHeader(OWNER_HEADER))
            }
            server.enqueue(MockResponse().setBody("""{"mine":{"total":2,"free":1,"placed":[{"id":"b1","ownerId":"group-1","name":"Weekend","picture":null,"since":"2026-12-14T08:00:00.000Z","endsAt":"2026-12-21T00:00:00.000Z"}]}}"""))
            assertFalse(group.stopBoost("b1").placed.single().stoppable)
            server.takeRequest().let {
                assertEquals("DELETE", it.method)
                assertEquals("/api/v1/boosts/b1", it.path)
                assertNull(it.getHeader(OWNER_HEADER))
            }
        }
    }

    @Test fun aBoostOnAnotherGroupMovesHereAndShowsWhereItGoes(): Unit = runBlocking {
        MockWebServer().use { server ->
            val group = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true, owner = "group-2")
            server.enqueue(MockResponse().setBody("""{"boosts":[],"mine":{"total":2,"free":0,"placed":[{"id":"b1","ownerId":"group-1","name":"Weekend","picture":null,"since":"2026-12-14T08:00:00.000Z","endsAt":"2026-12-28T00:00:00.000Z","next":{"id":"b9","ownerId":"GROUP-2","name":"Trip"}},{"id":"b2","ownerId":"group-2","name":"Trip","picture":null,"since":"2026-12-14T08:00:00.000Z","endsAt":null}]}}"""))
            val mine = group.moveBoost("b1").mine
            server.takeRequest().let {
                assertEquals("POST", it.method)
                assertEquals("/api/v1/family/boosts/move", it.path)
                assertEquals("group-2", it.getHeader(OWNER_HEADER))
                assertEquals("""{"boostId":"b1"}""", it.body.readUtf8())
            }
            assertEquals(listOf("b1"), BoostRules.movable(mine, "group-2").map { it.id })
            assertEquals("b9", BoostRules.coming(mine, "group-2")?.next?.id)
            assertNull(BoostRules.coming(mine, "group-1"))
        }
    }

    @Test fun aConfirmedBoostCarriesTheNumbersThePersonSaw(): Unit = runBlocking {
        MockWebServer().use { server ->
            val group = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true, owner = "group-1")
            val outlook = BoostOutlook(false, BoostOutlook.Works(false, true), BoostOutlook.Next(true, true, 1, 4.0), 0)
            val seen = Usage(3, "2026-12-21T00:00:00.000Z", 0, outlook)
            assertNull("an older server takes no expected", ExpectedBoosts.of(seen.copy(boostOutlook = null)))
            server.enqueue(MockResponse().setResponseCode(409).setBody("""{"error":{"code":"boost_changed","message":"This group just changed."}}"""))
            assertEquals("boost_changed", runCatching { group.boostFamily(ExpectedBoosts.of(seen)) }.exceptionOrNull().let { (it as ApiException).code })
            assertEquals("""{"expected":{"boosts":0,"resetsAt":"2026-12-21T00:00:00.000Z"}}""", server.takeRequest().body.readUtf8())
        }
    }

    @Test fun refusalsKeepTheirContractCodes(): Unit = runBlocking {
        MockWebServer().use { server ->
            val group = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true, owner = "group-1")
            server.enqueue(MockResponse().setResponseCode(402).setBody("""{"error":{"code":"subscription_required","message":"Pro"}}"""))
            assertEquals("subscription_required", runCatching { group.boostFamily() }.exceptionOrNull().let { (it as ApiException).code })
            server.enqueue(MockResponse().setResponseCode(409).setBody("""{"error":{"code":"no_free_boost","message":"All your Boosts are in use."}}"""))
            assertEquals("no_free_boost", runCatching { group.boostFamily() }.exceptionOrNull().let { (it as ApiException).code })
        }
    }

    @Test fun boostersGroupEachPersonAndOfferFollowsMyBoosts() {
        val boosts = listOf(
            Boost("b1", FamilyPerson("bob", "Bob", null, false), "2026-12-01T00:00:00.000Z", "2026-12-21T00:00:00.000Z"),
            Boost("b2", FamilyPerson("BOB", "Bob", null, false), "2026-12-02T00:00:00.000Z", null),
            Boost("b3", FamilyPerson("alice", "Alice", null, true), "2026-12-03T00:00:00.000Z", "2026-12-21T00:00:00.000Z"),
        )
        val boosters = BoostRules.boosters(boosts)
        assertEquals(listOf(2, 1), boosters.map { it.count })
        assertNull(boosters[0].endsAt)
        assertEquals("2026-12-21T00:00:00.000Z", boosters[1].endsAt)

        assertEquals(BoostRules.Offer.Paywall, BoostRules.offer(MyBoosts()))
        assertEquals(BoostRules.Offer.Boost(1, 2), BoostRules.offer(MyBoosts(2, 1, emptyList())))
        val placed = listOf(PlacedBoost("b1", "g1", "One", null, "2026-12-01T00:00:00.000Z", null),
            PlacedBoost("b2", "g2", null, null, "2026-12-01T00:00:00.000Z", "2026-12-21T00:00:00.000Z"))
        assertEquals(BoostRules.Offer.AllInUse(placed), BoostRules.offer(MyBoosts(2, 0, placed)))
        assertEquals(listOf("b1"), BoostRules.stoppable(MyBoosts(2, 0, placed), "G1").map { it.id })
        assertTrue(BoostRules.stoppable(MyBoosts(2, 0, placed), "g2").isEmpty())
    }
}
