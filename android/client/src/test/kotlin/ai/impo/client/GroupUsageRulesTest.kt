package ai.impo.client

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant

class GroupUsageRulesTest {
    private val shared: JsonObject by lazy {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "contracts/fixtures/group-usage.json").isFile }
        Json.parseToJsonElement(File(root, "contracts/fixtures/group-usage.json").readText()).jsonObject
    }
    private fun cases(name: String) = shared.getValue(name).jsonArray.map { it.jsonObject }.also { assertTrue(name, it.isNotEmpty()) }
    private fun JsonObject.part(key: String): JsonElement? = get(key)?.takeIf { it !is JsonNull }
    private fun JsonObject.text(key: String) = part(key)?.jsonPrimitive?.content
    private fun JsonObject.flag(key: String) = getValue(key).jsonPrimitive.boolean
    private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.int
    private fun JsonObject.usage() = part("usage")?.let { ProtocolJson.decodeFromJsonElement<Usage>(it) }
    private val JsonObject.now: Instant get() = Instant.parse(text("now")!!)
    private val JsonObject.name: String get() = text("name")!!

    @Test fun receiptActionsStayInTheirSpace() {
        for (case in cases("actions")) {
            val spent = ProtocolJson.decodeFromJsonElement<SpentUsage>(case.getValue("spent"))
            assertEquals(case.name, case.flag("personal"), spent.applies(inGroup = false))
            assertEquals(case.name, case.flag("group"), spent.applies(inGroup = true))
        }
    }

    private fun first(value: JsonObject) = FirstBoost(value.getValue("times").jsonPrimitive.double, value.text("power") == "chosen")
    private fun effect(value: JsonObject): BoostEffect {
        fun what() = when (value.text("what")) {
            "both" -> BoostEffect.Regained.Both
            "power" -> BoostEffect.Regained.Power
            else -> BoostEffect.Regained.Images
        }
        return when (val kind = value.text("kind")) {
            "first" -> BoostEffect.First(first(value))
            "available" -> BoostEffect.Available(what(), value.number("left"))
            "soon" -> BoostEffect.Soon(value.number("minutes"))
            "one" -> BoostEffect.One(what(), value.number("left"), value.part("first")?.let { first(it.jsonObject) })
            "more" -> BoostEffect.More(what(), value.number("needed"), value.flag("powerOnly"))
            else -> error("unknown effect $kind")
        }
    }

    @Test fun headerAndReceiptFollowTheSharedCases() {
        for (case in cases("header")) assertEquals(case.name, case.flag("light"), GroupUsageRules.lightMode(case.usage(), case.now))
        for (case in cases("receipt")) {
            val spent = case.part("spent")?.let { ProtocolJson.decodeFromJsonElement<SpentUsage>(it) }
            assertEquals("${case.name}: read", case.flag("read"), GroupUsageRules.receiptCallsForRead(case.usage(), spent, case.now))
            assertEquals("${case.name}: note", case.flag("note"), GroupUsageRules.noteDue(spent, case.text("shownFor"), case.now))
        }
    }

    @Test fun noteAndItsLinkFollowTheSharedCases() {
        for (case in cases("note"))
            assertEquals(case.name, case.flag("shows"), GroupUsageRules.noteShows(case.text("resetsAt")!!, case.usage(), case.flag("readAfter"), case.now))
        for (case in cases("link")) {
            val mine = case.part("mine")?.let { ProtocolJson.decodeFromJsonElement<MyBoosts>(it) }
            assertEquals(case.name, case.flag("link"), GroupUsageRules.noteLinks(mine, case.text("resetsAt")!!, case.now))
        }
    }

    @Test fun boostPageFollowsTheSharedCases() {
        for (case in cases("effect")) {
            val usage = case.usage()!!
            val shown = GroupUsageRules.effect(usage, case.now)
            assertEquals(case.name, case.part("effect")?.let { effect(it.jsonObject) }, shown)
            case.part("main")?.let { assertEquals("${case.name}: main", it.jsonPrimitive.boolean, GroupUsageRules.boostIsMain(shown)) }
            val why = when (case.text("why")) { "lighter" -> UsageWhy.Lighter; "images" -> UsageWhy.Images; "noRoom" -> UsageWhy.NoRoom; else -> null }
            assertEquals("${case.name}: why", why, GroupUsageRules.why(usage, case.now))
        }
        for (case in cases("answer")) {
            val result = when (case.text("result")) { "placed" -> BoostAnswer.Placed; "changed" -> BoostAnswer.Changed; else -> BoostAnswer.Error }
            assertEquals(case.name, result, GroupUsageRules.answer(case.number("status"), case.text("code"), case.number("ownBefore"), case.text("ownAfter")?.toInt()))
        }
    }

    @Test fun onlyAnAnswerOfTheServerRulesOutThatABoostWasPlaced() {
        assertEquals(BoostAnswer.Placed, GroupUsageRules.answer(java.io.IOException("timeout"), 0, 1))
        assertEquals(BoostAnswer.Error, GroupUsageRules.answer(java.io.IOException("timeout"), 0, null))
        assertEquals(BoostAnswer.Error, GroupUsageRules.answer(ApiException(409, "no_free_boost", "All in use"), 0, 1))
    }

    @Test fun theClockLooksAgainAtTheResetAndEachMinuteBeforeIt() {
        val reset = "2026-12-21T08:00:00.000Z"
        assertEquals(Duration.ofMinutes(1), GroupUsageRules.nextLook(reset, Instant.parse("2026-12-21T07:00:00Z")))
        assertEquals(Duration.ofSeconds(20), GroupUsageRules.nextLook(reset, Instant.parse("2026-12-21T07:59:40Z")))
        assertNull(GroupUsageRules.nextLook(reset, Instant.parse(reset)))
        assertNull(GroupUsageRules.nextLook(null, Instant.parse(reset)))
    }

    @Test fun theNoteWaitsForTheCompletedReplyToItsOwnQuestion() {
        fun reply(id: String, run: String, status: String) =
            TimelineEntry<OutgoingMessage>(id, TimelineKind.Reply, ConversationMessage(id, "assistant", 2, "Hi", status), submissionId = run)
        val other = reply("other", "run-0", "completed")
        assertNull(GroupUsageRules.noteReply(listOf(other), "run-1"))
        assertNull(GroupUsageRules.noteReply(listOf(other, reply("mine", "run-1", "streaming")), "run-1"))
        assertEquals("mine", GroupUsageRules.noteReply(listOf(other, reply("mine", "run-1", "completed")), "run-1"))
    }
}
