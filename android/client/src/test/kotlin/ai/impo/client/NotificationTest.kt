package ai.impo.client

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.UUID

class NotificationTest {
    @Test fun settingsAndRegistrationUseOwnedRoutesAndExplicitNullToken() = runBlocking {
        MockWebServer().use { server ->
            var language = "zh-CN"
            val api = ImpoClient(server.url("/instant").toString(), StaticTokenProvider("alice", "alice"), true, language = { language })
            server.enqueue(MockResponse().setBody("""{"chat":true,"tasks":false,"brief":true}"""))
            assertFalse(api.updateNotificationPreference("tasks", false).tasks)
            val patch = server.takeRequest()
            assertEquals("PATCH", patch.method)
            assertEquals("/instant/api/v1/notifications/settings", patch.path)
            assertEquals("Bearer alice", patch.getHeader("Authorization"))
            assertEquals("zh-CN", patch.getHeader("Accept-Language"))
            assertEquals(buildJsonObject { put("tasks", false) }, ProtocolJson.parseToJsonElement(patch.body.readUtf8()))
            val installation = UUID.randomUUID().toString(); val secret = UUID.randomUUID().toString(); val registration = UUID.randomUUID().toString()
            server.enqueue(MockResponse().setBody("""{"registrationId":"$registration"}"""))
            assertEquals(registration, api.registerPush(installation, secret, 2, registration, null, false).registrationId)
            val request = server.takeRequest(); val body = ProtocolJson.parseToJsonElement(request.body.readUtf8()).jsonObject
            assertEquals("PUT", request.method)
            assertEquals("/instant/api/v1/notifications/installations/$installation", request.path)
            assertEquals(JsonNull, body["token"])
            assertFalse("presence is the device's, reported on its own route", "foreground" in body)
            assertEquals(JsonPrimitive("android"), body["platform"])
            assertEquals(JsonPrimitive("zh-CN"), body["language"])
            assertEquals("zh-CN", request.getHeader("Accept-Language"))
            language = "zh-TW"
            server.enqueue(MockResponse().setBody("""{"registrationId":"$registration"}"""))
            api.forOwner("group").personal().registerPush(installation, secret, 3, registration, null, false)
            val changed = server.takeRequest()
            val changedBody = ProtocolJson.parseToJsonElement(changed.body.readUtf8()).jsonObject
            assertEquals("zh-TW", changed.getHeader("Accept-Language"))
            assertEquals(JsonPrimitive("zh-TW"), changedBody["language"])
            assertEquals(JsonPrimitive(3), changedBody["revision"])
            server.enqueue(MockResponse().setBody("""{"revoked":true}"""))
            api.revokePush(installation, secret, 4, registration)
            val revoke = server.takeRequest()
            assertEquals("DELETE", revoke.method)
            assertEquals(setOf("installationSecret", "revision", "registrationId"), ProtocolJson.parseToJsonElement(revoke.body.readUtf8()).jsonObject.keys)
            server.enqueue(MockResponse().setBody("{}")); server.enqueue(MockResponse().setBody("{}"))
            api.reportPresence(installation, Presence(true, "c1"))
            val viewing = server.takeRequest()
            assertEquals("PUT", viewing.method); assertEquals("/instant/api/v1/presence/$installation", viewing.path)
            assertEquals("""{"active":true,"viewing":{"sessionId":"c1"}}""", viewing.body.readUtf8())
            api.reportPresence(installation, Presence.of(false, "c1"))
            assertEquals("a device that is not active views nothing", """{"active":false,"viewing":null}""", server.takeRequest().body.readUtf8())
        }
    }
    @Test fun pushRoutesRejectWrongAccountExpiredAndMalformedMessages() {
        val registration = UUID.randomUUID().toString()
        val data = mapOf("version" to "1", "eventId" to UUID.randomUUID().toString(), "registrationId" to registration,
            "targetId" to UUID.randomUUID().toString(), "category" to "tasks", "expiresAt" to "2026-10-01T01:00:00.000Z")
        val route = checkNotNull(PushRoute.parse(data))
        assertTrue(route.isCurrent(registration, Instant.parse("2026-10-01T00:00:00Z")))
        assertFalse(route.isCurrent(UUID.randomUUID().toString(), Instant.parse("2026-10-01T00:00:00Z")))
        assertFalse(route.isCurrent(registration, Instant.parse("2026-10-01T01:00:00Z")))
        assertEquals("brief", PushRoute.parse(data + ("category" to "brief"))?.category)
        assertEquals("reminders", PushRoute.parse(data + ("category" to "reminders"))?.category)
        assertTrue(NotificationPreferences.showsInForeground("reminders"))
        assertFalse(NotificationPreferences.showsInForeground("scheduledTasks"))
        assertEquals("impo_reminders_v2", NotificationChannels.id("reminders"))
        // contracts/gadget-sharing.md, Notifications: its own setting and channel, and a banner while open.
        assertEquals("gadgets", PushRoute.parse(data + ("category" to "gadgets"))?.category)
        assertTrue(NotificationPreferences.showsInForeground("gadgets"))
        assertEquals("impo_gadgets_v2", NotificationChannels.id("gadgets"))
        assertFalse(NotificationPreferences().setting("gadgets", false).enabled("gadgets"))
        for ((key, value) in listOf("version" to "2", "category" to "unknown", "category" to "echo", "targetId" to "1-1-1-1-1", "expiresAt" to "invalid"))
            assertNull(PushRoute.parse(data + (key to value)))
    }

    @Test fun aDataMessageIsAnAlertABadgeOrAClearByItsType() {
        val registration = UUID.randomUUID().toString(); val event = UUID.randomUUID().toString(); val session = UUID.randomUUID().toString()
        val alert = mapOf("version" to "1", "eventId" to event, "registrationId" to registration, "targetId" to UUID.randomUUID().toString(), "category" to "tasks",
            "expiresAt" to "2026-10-01T01:00:00.000Z", "ownerId" to UUID.randomUUID().toString(), "sessionId" to session.uppercase(),
            "title" to " Research today's AI news ", "body" to "The result.", "appBadge" to "3")
        val parsed = PushMessage.parse(alert, registration) as PushMessage.Alert
        assertEquals("Research today's AI news", parsed.title); assertEquals("The result.", parsed.body); assertEquals(3, parsed.appBadge)
        assertEquals("a session alert's tag is its session, so a newer one replaces the older", session, parsed.route.tag)
        assertEquals(AlertDestination("tasks", alert.getValue("targetId"), alert.getValue("ownerId"), alert.getValue("eventId")), parsed.route.destination)
        assertEquals("the route survives the tap intent", parsed.route, ProtocolJson.decodeFromString<PushRoute>(ProtocolJson.encodeToString(PushRoute.serializer(), parsed.route)))
        assertEquals("another alert keeps one notification per event", event, (PushMessage.parse(alert + ("category" to "reminders"), registration) as PushMessage.Alert).route.tag)
        assertNull("only session alerts have a session", PushRoute.parse(alert + ("category" to "brief"))!!.sessionId)
        assertEquals("without its session it keeps its event's tag", event, PushRoute.parse(alert - "sessionId")!!.tag)
        assertEquals(event, PushRoute.parse(alert + ("sessionId" to "not-a-uuid"))!!.tag)
        assertNull("the server owns the copy: nothing is substituted", PushMessage.parse(alert + ("body" to " "), registration))
        assertNull(PushMessage.parse(alert - "title", registration))
        assertNull(PushMessage.parse(alert + ("version" to "2"), registration))
        assertNull((PushMessage.parse(alert - "appBadge", registration) as PushMessage.Alert).appBadge)
        val badge = mapOf("version" to "1", "type" to "badge", "appBadge" to "0", "registrationId" to registration)
        assertEquals(PushMessage.Badge(0), PushMessage.parse(badge, registration))
        assertNull("another registration", PushMessage.parse(badge + ("registrationId" to "x"), registration))
        assertNull(PushMessage.parse(badge + ("appBadge" to "-1"), registration))
        assertNull("the old field is gone", PushMessage.parse(badge - "appBadge" + ("todayUnread" to "2"), registration))
        val clear = mapOf("version" to "1", "type" to "clear", "sessionId" to session, "registrationId" to registration)
        assertEquals(PushMessage.Clear(session), PushMessage.parse(clear, registration))
        assertNull("another registration", PushMessage.parse(clear + ("registrationId" to "x"), registration))
        assertNull(PushMessage.parse(clear + ("sessionId" to "not-a-uuid"), registration))
        assertNull(PushMessage.parse(clear - "sessionId", registration))
        assertNull(PushMessage.parse(clear + ("version" to "2"), registration))
        assertNull("a type this app does not know", PushMessage.parse(clear + ("type" to "later"), registration))
    }

    @Test fun backgroundBadgesIgnoreLegacyTotalsAndDoNotMultiplyTheCountPerChat() {
        val scoped = mapOf("registrationId" to "mine", "badgeScope" to "mainChat", "appBadge" to "1")
        assertNull(backgroundMainChatBadge(scoped - "badgeScope" + ("appBadge" to "14"), "mine", false))
        assertNull(backgroundMainChatBadge(scoped, "other", false))
        assertNull(backgroundMainChatBadge(scoped - "registrationId", null, false))
        assertNull(backgroundMainChatBadge(scoped, "mine", true))
        assertEquals(1, backgroundMainChatBadge(scoped, "mine", false))
        assertEquals(0, backgroundMainChatBadge(scoped + ("appBadge" to "0"), "mine", false))
        val first = ShownAlert("a", 1, NotificationChannels.id("chat"))
        val second = ShownAlert("b", 2, NotificationChannels.id("chat"))
        val alerts = listOf(first, second, first, ShownAlert("c", 3, NotificationChannels.id("tasks")))
        assertEquals(mapOf(first to 4, second to 1), chatBadgeNumbers(5, alerts))
        assertEquals(mapOf(first to 1, second to 0), chatBadgeNumbers(1, alerts))
        assertEquals(mapOf(second to 5), chatBadgeNumbers(5, alerts.filterNot { it == first }))
        for (count in 1..15) assertEquals(count, chatBadgeNumbers(count, alerts).values.sum())
        assertTrue(chatBadgeNumbers(0, alerts).isEmpty())
        assertEquals(0, ReadState(appBadge = 0).badge(SessionReads(), null))
    }

    @Test fun aClearRemovesOnlyThatSessionsNotificationsAndABadgeOfZeroTheCountedOnes() {
        val a = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"; val b = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
        val shown = listOf(ShownAlert(a, a.hashCode(), "impo_chat_v3"), ShownAlert(b, b.hashCode(), "impo_tasks_v4"), ShownAlert("e1", 1, "impo_brief_v2"),
            ShownAlert("e2", 2, "impo_reminders_v2"), ShownAlert(a, 7, "impo_gadgets_v2"), ShownAlert(null, 9, "rewind"))
        assertEquals("ids match in any case", listOf(shown[0]), alertsOfSession(shown, a.uppercase()))
        assertEquals(listOf(shown[1]), alertsOfSession(shown, b))
        assertEquals(emptyList<ShownAlert>(), alertsOfSession(shown, "cccccccc-cccc-4ccc-8ccc-cccccccccccc"))
        assertEquals("Only Main Chat can carry an app badge", shown.take(1), badgedAlerts(shown))
        assertEquals("a clear that never arrived: nothing is unread in that session any more", listOf(shown[1]),
            staleSessionAlerts(shown, listOf(SessionUnread(a), SessionUnread(b, unread = false))))
        assertEquals(shown.take(2), staleSessionAlerts(shown, emptyList()))
        assertEquals("a list at its limit may leave sessions out", emptyList<ShownAlert>(),
            staleSessionAlerts(shown, List(READ_STATE_SESSIONS) { SessionUnread("s$it") }))
    }
}
