package ai.impo.client

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class GroupSetupTest {
    @Test fun pictureKeepsTheCropWithoutChangingStickerRequests() {
        val sticker = GroupPicture("impo/hello", "forest")
        val photo = sticker.copy(photo = "/9j/2Q==")
        val wire = ProtocolJson.encodeToJsonElement(GroupPicture.serializer(), photo)
        assertEquals(photo, ProtocolJson.decodeFromJsonElement(GroupPictureOrNull, wire))
        assertNotEquals(sticker, photo)
        assertFalse("photo" in ProtocolJson.encodeToJsonElement(GroupPicture.serializer(), sticker).jsonObject)
    }

    private val gameNight = """{"id":"game-night","name":"Game night","description":"Plan games.","icon":"dice-5","instructions":"Keep score.",
        "skills":[{"id":"scores","file":"Scores.md","command":"/scores","description":"Keep score."}],"googleDrive":true,
        "picture":{"sticker":"noto/1f3b2","background":"purple"},"names":["Friday games","Board game club"],"connectors":["googledrive"],
        "schedules":[{"id":"remind","title":"Game reminder","goal":"Remind everyone.","action":"notify","schedule":{"frequency":"weekly","time":"19:00","weekdays":[5]}}]}"""
    private val trip = """{"id":"trip","name":"Trip","description":"Plan it.","icon":"luggage","instructions":"Plan.","skills":[],"googleDrive":false}"""

    @Test fun aTemplateReadsItsPictureNamesAppsAndTriggers(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true).forOwner("group-1")
            server.enqueue(MockResponse().setBody("""{"templates":[$gameNight,$trip]}"""))
            val (game, older) = client.groupTemplates()
            val request = server.takeRequest()
            assertEquals("/api/v1/group-templates", request.path)
            assertNull(request.getHeader(OWNER_HEADER))
            assertEquals(GroupPicture("noto/1f3b2", "purple"), game.picture)
            assertEquals(listOf("Friday games", "Board game club"), game.names)
            assertEquals(listOf("googledrive"), game.connectors)
            assertEquals(listOf(GroupTemplateSchedule("remind", "Game reminder", "Remind everyone.", "notify", GroupTemplateWhen("weekly", "19:00", listOf(5)))),
                game.schedules)
            assertNull(older.picture)
            assertEquals(emptyList<String>(), older.names)
            assertEquals(emptyList<String>(), older.connectors)
            assertEquals(emptyList<GroupTemplateSchedule>(), older.schedules)
        }
    }

    @Test fun aMalformedNewFieldNeverFailsTheCatalog() {
        val broken = """{"id":"club","name":"Club","description":"","icon":"users","instructions":"","skills":[],"googleDrive":false,
            "picture":{"sticker":3},"names":null,"connectors":[1,2],"schedules":[{"id":"x"}]}"""
        val daily = """{"id":"daily","name":"Daily","description":"","icon":"sun","instructions":"","skills":[],"googleDrive":false,
            "picture":"oops","names":"Morning","schedules":[{"id":"am","title":"Morning","goal":"Say hi.","action":"run","schedule":{"frequency":"daily","time":"08:00"}}]}"""
        val (club, morning) = ProtocolJson.decodeFromString(GroupTemplateCatalog.serializer(), """{"templates":[$broken,$daily]}""").templates
        assertNull(club.picture)
        assertEquals(emptyList<String>(), club.names)
        assertEquals(emptyList<String>(), club.connectors)
        assertEquals(emptyList<GroupTemplateSchedule>(), club.schedules)
        assertNull(morning.picture)
        assertEquals(emptyList<String>(), morning.names)
        assertEquals(GroupTemplateWhen("daily", "08:00", emptyList()), morning.schedules.single().schedule)
    }

    @Test fun aKeptCatalogRoundTripsWithTheNewFields() {
        val templates = ProtocolJson.decodeFromString(GroupTemplateCatalog.serializer(), """{"templates":[$gameNight,$trip]}""").templates
        val kept = ProtocolJson.encodeToString(kotlinx.serialization.builtins.ListSerializer(GroupTemplate.serializer()), templates)
        assertEquals(templates, ProtocolJson.decodeFromString(kotlinx.serialization.builtins.ListSerializer(GroupTemplate.serializer()), kept))
    }

    @Test fun theBodyCarriesPictureOnlyWhenItChangesAndNameOnlyWhenSet() {
        val base = GroupSetupRequest("req-1", "game-night", personality = true, skills = listOf("scores"), schedules = listOf("remind"), timeZone = "Asia/Shanghai")
        assertEquals(Json.parseToJsonElement("""{"clientRequestId":"req-1","template":"game-night","personality":true,"skills":["scores"],
            "schedules":["remind"],"timeZone":"Asia/Shanghai"}"""), base.json())
        val set = base.copy(picture = GroupPictureUpdate.To(GroupPicture("noto/1f3b2", "purple")), name = "Friday games")
        assertEquals(buildJsonObject { put("sticker", "noto/1f3b2"); put("background", "purple") }, set.json()["picture"])
        assertEquals(JsonPrimitive("Friday games"), set.json()["name"])
        val cleared = base.copy(personality = false, skills = emptyList(), schedules = emptyList(), picture = GroupPictureUpdate.To(null))
        assertEquals(JsonNull, cleared.json()["picture"])
        assertEquals(JsonPrimitive(false), cleared.json()["personality"])
        assertEquals(JsonArray(emptyList()), cleared.json()["skills"])
        assertFalse("name" in cleared.json())
    }

    @Test fun setUpPostsToTheGroupAndReadsWhatItApplied(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true).forOwner("group-1")
            server.enqueue(MockResponse().setBody("""{"family":{"id":"group-1","name":"Friday games","role":"owner","owner":{"userId":"alice","name":"Alice"},
                "picture":{"sticker":"noto/1f3b2","background":"purple"}},"personality":true,"skills":[{"id":"scores","file":"Scores.md","added":false}],
                "schedules":[{"id":"remind","scheduleId":"s1"},{"id":"recap","error":"schedule_limit"}],"connectors":["googledrive"]}"""))
            val request = GroupSetupRequest("req-1", "game-night", true, listOf("scores"), listOf("remind", "recap"),
                GroupPictureUpdate.To(GroupPicture("noto/1f3b2", "purple")), "Friday games", "Asia/Shanghai")
            val result = client.setUpGroup(request)
            assertEquals("Friday games", result.family.name)
            assertEquals(GroupPicture("noto/1f3b2", "purple"), result.family.picture)
            assertTrue(result.personality)
            assertEquals(listOf(GroupSetupSkill("scores", "Scores.md", added = false)), result.skills)
            assertEquals(listOf(GroupSetupSchedule("remind", "s1"), GroupSetupSchedule("recap", error = "schedule_limit")), result.schedules)
            assertEquals(listOf("googledrive"), result.connectors)
            val sent = server.takeRequest()
            assertEquals("POST", sent.method)
            assertEquals("/api/v1/family/setup", sent.path)
            assertEquals("group-1", sent.getHeader(OWNER_HEADER))
            assertEquals(request.json(), Json.parseToJsonElement(sent.body.readUtf8()))
        }
    }

    @Test fun aGroupDrawsItsReadPictureThenListedThenKeptAndOnlyThenFaces() {
        val alice = LookPerson("Alice", self = true)
        val bob = LookPerson("Bob", "https://img/b")
        val hello = GroupPicture("impo/hello", "teal")
        val party = GroupPicture("noto/1f389", "pink")
        val kept = KeptSpaces().withFamily("G1", "Cedar", listOf(alice, bob)).withPicture("g1", party)
        val listed = listOf(OwnerContext("g1", "family", "Cedar", picture = hello))
        assertEquals(SwitchPicture.Sticker(party), groupLookPicture("g1", null, emptyList(), kept))
        assertEquals(SwitchPicture.Sticker(hello), groupLookPicture("g1", null, listed, kept))
        assertEquals(SwitchPicture.Faces(listOf(alice, bob)), groupLookPicture("g1", null, listOf(OwnerContext("G1", "family", "Cedar")), kept))
        assertEquals(SwitchPicture.Faces(listOf(alice)), groupLookPicture("g1", GroupRead("G1", listOf(alice), null), listed, kept))
        assertEquals(SwitchPicture.Sticker(hello), groupLookPicture("g1", GroupRead("other", listOf(alice), null), listed, kept))
        assertEquals(SwitchPicture.Sticker(party), groupLookPicture("g1", GroupRead("g1", emptyList(), party), emptyList(), KeptSpaces()))
        assertEquals(SwitchPicture.Empty, groupLookPicture("g1", GroupRead("g1", emptyList(), null), listed, kept))
        assertEquals(SwitchPicture.Empty, groupLookPicture("g2", null, emptyList(), kept))
        val people = (1..11).map { LookPerson("P$it") }
        assertEquals(SwitchPicture.Faces(people.take(9)), groupLookPicture("g3", GroupRead("g3", people, null), emptyList(), KeptSpaces()))
    }
}
