package ai.impo.data

import ai.impo.client.*
import ai.impo.familyError
import ai.impo.userText
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class GroupRefusalsTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val chens = "0c4c2b8b-9a11-4f53-9d1e-7b0f4d365b8a"
    private val generic = "Couldn't load this. Please try again."
    private val authorOnly = "Only the person who added this or the group owner can change it."
    private val passwordOnly = "Only the person who saved this login can see or change its password."
    private val ownerOnly = "Only the group owner, Sam, can change Impo's settings in this group."
    private val transferFirst = "Make another member the group owner before you leave, or delete the group."
    private val member = Account("alice", "Alice", null, "https://api.impo.ai", false, "s1", ActiveContext(chens, "The Chens", "member"))

    private fun MockWebServer.refuse(status: Int, code: String, message: String) =
        enqueue(MockResponse().setResponseCode(status).setBody("""{"error":{"code":"$code","message":"$message","retryable":false}}"""))
    private fun MockWebServer.groupClient() = ImpoClient(url("/").toString(), StaticTokenProvider("t", "alice"), true, owner = chens)
    private suspend fun refusal(block: suspend () -> Unit): ApiException =
        runCatching { block() }.exceptionOrNull() as? ApiException ?: throw AssertionError("The server's refusal must reach the caller")

    @Test fun aRefusedTriggerDeleteKeepsTheTriggerHereAndInTheDeviceCopy() = runBlocking {
        MockWebServer().use { server ->
            server.refuse(403, "author_only", authorOnly)
            var done = false
            val failure = refusal { server.groupClient().deleteScheduledTask("8f2c1e6a-trigger", "r1"); done = true }
            assertFalse("done and the list read run only after the server deleted it", done)
            assertEquals("author_only", failure.code)
            assertEquals(authorOnly, failure.userText(generic))

            val trigger = ScheduledTask("8f2c1e6a-trigger", "Bins out", "Remind everyone", "notify", TaskSchedule(timeZone = "UTC"), true, "r1", null,
                "2026-12-05T08:00:00Z", "2026-12-05T08:00:00Z")
            val shown = AppState(account = member, schedules = listOf(trigger), schedulesLoaded = true)
            val refused = shown.copy(errors = shown.errors + ("scheduleSave" to failure.userText(generic)))
            assertEquals("the refusal adds only its text", SpaceLists.of(shown), SpaceLists.of(refused))
            val root = kotlin.io.path.createTempDirectory("group-refusals").toFile().also { it.deleteOnExit() }
            val key = SpaceListKey.of(member)
            SpaceListMemory(root).apply { keep(key, SpaceLists.of(refused)); persist(key) }
            val next = SpaceListMemory(root).apply { load(key) }
            assertEquals("the device copy still holds the Trigger with its old values", listOf(trigger), next.restore(key, AppState(account = member)).schedules)
        }
    }

    @Test fun aRefusedDisconnectKeepsTheConnectionConnected() = runBlocking {
        MockWebServer().use { server ->
            server.refuse(403, "author_only", authorOnly)
            val failure = refusal { server.groupClient().disconnectConnector("gmail") }
            assertEquals(authorOnly, failure.userText(generic))
            server.refuse(403, "author_only", authorOnly)
            assertEquals("a custom connection too", authorOnly, refusal { server.groupClient().deleteCustomConnector("c-1", 3) }.userText(generic))

            val tools = KeptAccountTools().withConnectors(member.dataKey, ConnectorShelf(listOf(Connector("gmail", "Gmail", "connected")), expired = 0))
            val shown = KeptToolRules.state(AppState(account = member), tools.space(member.dataKey))
            val refused = shown.copy(errors = shown.errors + ("connectorsSave" to failure.userText(generic)))
            assertEquals("connected", refused.connectors.single().status)
        }
    }

    @Test fun aRefusedSavedLoginReadOrDeleteShowsTheServerText() = runBlocking {
        MockWebServer().use { server ->
            server.refuse(403, "author_only", passwordOnly)
            assertEquals(passwordOnly, refusal { server.groupClient().vaultLogin("login-1") }.userText(generic))
            server.refuse(403, "author_only", authorOnly)
            var done = false
            val failure = refusal { server.groupClient().deleteVaultLogin("login-1"); done = true }
            assertFalse("the login list is read again only after a delete", done)
            assertEquals(authorOnly, failure.userText(generic))
        }
    }

    @Test fun aRefusedTodaySwitchKeepsTheServerValue() = runBlocking {
        MockWebServer().use { server ->
            server.refuse(403, "family_owner_only", ownerOnly)
            val failure = refusal { server.groupClient().updateBriefSettings(BriefSettings(false)) }
            assertEquals(ownerOnly, failure.userText(generic))
            val shown = AppState(account = member, briefSettings = BriefSettings(true))
            assertEquals("the switch shows only the server's value", BriefSettings(true), shown.copy(errors = shown.errors + ("briefSettings" to failure.userText(generic))).briefSettings)
        }
    }

    @Test fun theOwnersLeaveGetsTheTransferTextAndNothingAfterIt() = runBlocking {
        MockWebServer().use { server ->
            server.refuse(409, "family_owner_cannot_leave", transferFirst)
            var done = false
            val failure = refusal { server.groupClient().leaveFamily(); done = true }
            assertFalse("done, closing the Group and the switch to Personal run only after the server's left", done)
            assertEquals(transferFirst, familyError(failure, hasPersonal = true))
            val alice = FamilyPerson("alice", "Alice", self = true)
            assertFalse("the owner is never offered Leave", FamilyRules.canLeave(Family(chens, "The Chens", "owner", alice, members = 2)))
            assertTrue(FamilyRules.canLeave(Family(chens, "The Chens", "member", FamilyPerson("sam", "Sam"), members = 2)))
        }
    }
}
