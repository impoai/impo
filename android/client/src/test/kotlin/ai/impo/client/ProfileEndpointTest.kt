package ai.impo.client

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class ProfileEndpointTest {
    @Test fun customInstructionsPreserveClearAndValidateTheSharedLimit(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            for (value in listOf("Be precise.\nState uncertainty.", "")) {
                server.enqueue(MockResponse().setBody("""{"onboarded":true,"customInstructions":${kotlinx.serialization.json.JsonPrimitive(value)}}"""))
                assertEquals(value, client.updateProfile(ProfileUpdate(customInstructions = value)).customInstructions)
                val request = server.takeRequest()
                assertEquals("PATCH", request.method)
                assertEquals(setOf("customInstructions"), ProtocolJson.parseToJsonElement(request.body.readUtf8()).jsonObject.keys)
            }
            assertEquals("", (ProfileUpdate(customInstructions = "Old") + ProfileUpdate(customInstructions = "")).customInstructions)
            assertThrows(IllegalArgumentException::class.java) { ProfileUpdate(customInstructions = "a".repeat(4001)) }
            assertThrows(IllegalArgumentException::class.java) { ProfileUpdate(customInstructions = "a\u0000b") }
        }
    }
    @Test fun googlePurchaseSendsOnlyTheTokenAndReadsTheServerPlan() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"available":true,"accountId":"server-account","plan":{"tier":"free"}}"""))
            assertEquals("server-account", client.googleBillingStatus().accountId)
            assertEquals("/api/v1/subscription/google", server.takeRequest().path)
            server.enqueue(MockResponse().setBody("""{"plan":{"tier":"pro","store":"google"}}"""))
            assertEquals("google", client.submitGooglePurchase("purchase-token").store)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("Bearer token", request.getHeader("Authorization"))
            assertEquals("""{"purchaseToken":"purchase-token"}""", request.body.readUtf8())
        }
    }

    @Test fun photoConsentTravelsAloneAndReadsBack() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"onboarded":true,"photoConsent":false}"""))
            assertEquals(false, client.profile().photoConsent)
            server.takeRequest()
            server.enqueue(MockResponse().setBody("""{"onboarded":true,"photoConsent":true}"""))
            assertEquals(true, client.setPhotoConsent(true).photoConsent)
            val request = server.takeRequest()
            assertEquals("PATCH", request.method)
            assertEquals("/api/v1/profile", request.path)
            assertEquals("""{"photoConsent":true}""", request.body.readUtf8())
            server.enqueue(MockResponse().setBody("""{"onboarded":true}"""))
            assertNull("an older server says nothing", client.profile().photoConsent)
        }
    }

    @Test fun speechInputTravelsAloneAndReadsBack() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"onboarded":true,"speechInput":"gemini"}"""))
            assertEquals("gemini", client.profile().speechInput)
            server.takeRequest()
            server.enqueue(MockResponse().setBody("""{"onboarded":true,"speechInput":"doubao"}"""))
            assertEquals("doubao", client.setSpeechInput(SpeechInput.DOUBAO).speechInput)
            val request = server.takeRequest()
            assertEquals("PATCH", request.method)
            assertEquals("/api/v1/profile", request.path)
            assertEquals("""{"speechInput":"doubao"}""", request.body.readUtf8())
            assertThrows(IllegalArgumentException::class.java) { runBlocking { client.setSpeechInput("whisper") } }
            assertEquals(2, server.requestCount)
            server.enqueue(MockResponse().setBody("""{"onboarded":true}"""))
            assertNull("an older server says nothing", client.profile().speechInput)
        }
    }

    @Test fun returningProfileRestoresOptionalFieldsThroughOwnedPrefixedRoute() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"onboarded":true,"assistantName":"Robin","avatarIndex":1,"displayName":"Alex","future":true}"""))
            val client = ImpoClient(server.url("/instant").toString(), StaticTokenProvider("alice-token", "alice"), true)
            assertEquals(AccountProfile(true, "Alex", "Robin", 1), client.profile())
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/instant/api/v1/profile", request.path)
            assertEquals("Bearer alice-token", request.getHeader("Authorization"))
        }
    }
    @Test fun profilePatchOmitsReadOnlyAndUnspecifiedFieldsAndAllowsOnlyMonotonicOnboarding() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"onboarded":false,"assistantName":"Wren"}"""))
            assertFalse(client.updateProfile(ProfileUpdate(assistantName = "Wren")).onboarded)
            val name = server.takeRequest()
            assertEquals("PATCH", name.method)
            assertEquals(setOf("assistantName"), ProtocolJson.parseToJsonElement(name.body.readUtf8()).jsonObject.keys)
            server.enqueue(MockResponse().setBody("""{"onboarded":true,"avatarIndex":6}"""))
            assertEquals(6, client.updateProfile(ProfileUpdate(avatarIndex = 6, onboarded = true)).avatarIndex)
            assertEquals(setOf("avatarIndex", "onboarded"), ProtocolJson.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject.keys)
            assertThrows(IllegalArgumentException::class.java) { ProfileUpdate(onboarded = false) }
            assertThrows(IllegalArgumentException::class.java) { ProfileUpdate(assistantName = " ") }
            assertThrows(IllegalArgumentException::class.java) { ProfileUpdate(avatarIndex = 7) }
            assertEquals(2, server.requestCount)
        }
    }
    @Test fun languageAndRegionDecodeWithDefaultsAndPatchOnlyWhatIsSent() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"onboarded":true,"languages":["zh-CN","en-US"],"locale":"en-GB","localeAuto":false,"timeZone":"Asia/Shanghai","timeZoneAuto":true}"""))
            assertEquals(AccountProfile(true, languages = listOf("zh-CN", "en-US"), locale = "en-GB", localeAuto = false, timeZone = "Asia/Shanghai"), client.profile())
            server.takeRequest()
            server.enqueue(MockResponse().setBody("""{"onboarded":true,"timeZone":"Asia/Tokyo","timeZoneAuto":false}"""))
            assertEquals("Asia/Tokyo", client.updateProfile(ProfileUpdate(timeZone = "Asia/Tokyo", timeZoneAuto = false)).timeZone)
            assertEquals("""{"timeZone":"Asia/Tokyo","timeZoneAuto":false}""", server.takeRequest().body.readUtf8())
            assertEquals(AccountProfile(false), ProtocolJson.decodeFromString(AccountProfile.serializer(), """{"onboarded":false}"""))
            assertThrows(IllegalArgumentException::class.java) { ProfileUpdate(languages = emptyList()) }
            assertThrows(IllegalArgumentException::class.java) { ProfileUpdate(languages = listOf("en-US", "en-US")) }
            assertThrows(IllegalArgumentException::class.java) { ProfileUpdate(languages = listOf("en-US", "zh-CN", "ja-JP", "ko-KR")) }
            assertThrows(IllegalArgumentException::class.java) { ProfileUpdate(languages = listOf("en-GB")) }
            assertThrows(IllegalArgumentException::class.java) { ProfileUpdate(locale = "x".repeat(36)) }
            assertEquals(ProfileUpdate(mode = "Power", languages = listOf("ja-JP"), timeZone = "UTC"), ProfileUpdate(mode = "Balanced", timeZone = "UTC") + ProfileUpdate(mode = "Power", languages = listOf("ja-JP")))
        }
    }
    @Test fun deviceLanguageMapsToTheSupportedList() {
        mapOf("zh-Hant" to "zh-TW", "zh-Hant-HK" to "zh-TW", "zh-TW" to "zh-TW", "zh-HK" to "zh-TW", "zh-MO" to "zh-TW", "zh-Hans-CN" to "zh-CN", "zh-Hans-HK" to "zh-CN", "zh" to "zh-CN", "zh-SG" to "zh-CN",
            "en-GB" to "en-US", "pt-PT" to "pt-BR", "ja" to "ja-JP", "de-AT" to "de-DE", "es-MX" to "es-ES", "ko-KR" to "ko-KR", "fr-CA" to "fr-FR", "it-IT" to "en-US", "ru" to "en-US")
            .forEach { (device, expected) -> assertEquals(device, expected, SpokenLanguages.match(Locale.forLanguageTag(device))) }
    }
    @Test fun deviceSyncSendsOnePatchWithOnlyWhatDiffers() {
        val device = DeviceRegion(Locale.forLanguageTag("en-GB"), "en-GB", "Europe/London")
        assertEquals(ProfileUpdate(languages = listOf("en-US"), locale = "en-GB", timeZone = "Europe/London"), device.sync(AccountProfile(true)))
        assertNull(device.sync(AccountProfile(true, languages = listOf("ja-JP"), locale = "en-GB", timeZone = "Europe/London")))
        // Chosen values stay until the user picks Automatic again; set languages are never replaced.
        assertNull(device.sync(AccountProfile(true, languages = listOf("ja-JP"), locale = "ja-JP", localeAuto = false, timeZone = "Asia/Tokyo", timeZoneAuto = false)))
        assertEquals(ProfileUpdate(timeZone = "Europe/London"), device.sync(AccountProfile(true, languages = listOf("ja-JP"), locale = "en-GB", timeZone = "Asia/Tokyo")))
        // A Family's values are never Automatic: what is not set yet is filled once, what is set stays (iOS LanguageRegion update(for:)).
        assertEquals(ProfileUpdate(locale = "en-GB", timeZone = "Europe/London"),
            device.sync(AccountProfile(true, languages = listOf("ja-JP"), localeAuto = false, timeZoneAuto = false)))
        assertNull(device.sync(AccountProfile(true, languages = listOf("ja-JP"), locale = "fr-FR", localeAuto = false, timeZone = "Europe/Paris", timeZoneAuto = false)))
        assertEquals("en-US-u-fw-mon", DeviceRegion.localeTag(Locale.forLanguageTag("en-US-u-fw-mon")))
        assertEquals("de-DE", DeviceRegion.localeTag(Locale.forLanguageTag("de-DE-u-ca-gregory-co-phonebk-fw-mon")))
    }
    @Test fun missingProfileIsNewAccountAndUnavailableProfileIsNotTreatedAsNew() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"onboarded":false}"""))
            assertEquals(AccountProfile(false), client.profile())
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"code":"profile_unavailable","message":"Try later","retryable":true}}"""))
            try { client.profile(); fail("Profile outage must not become a new-account profile") }
            catch (expected: ApiException) { assertEquals("profile_unavailable", expected.code); assertTrue(expected.retryable) }
        }
    }

    @Test fun profileLinksDecodeAndPatchEveryKindSoClearedOnesClear() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"onboarded":true,"links":{"github":"octocat","website":"https://octo.dev"},"linksPrompted":true}"""))
            val profile = client.profile()
            assertEquals(ProfileLinks(github = "octocat", website = "https://octo.dev"), profile.links)
            assertEquals(listOf(ProfileLinks.Kind.GITHUB, ProfileLinks.Kind.WEBSITE), profile.links!!.filled)
            assertEquals("https://github.com/octocat", profile.links!!.url(ProfileLinks.Kind.GITHUB))
            assertNull(profile.links!!.url(ProfileLinks.Kind.PHONE))
            assertEquals(true, profile.linksPrompted)
            server.takeRequest()
            server.enqueue(MockResponse().setBody("""{"onboarded":true}"""))
            val legacy = client.profile()
            assertNull(legacy.links); assertNull(legacy.linksPrompted)
            server.takeRequest()
            server.enqueue(MockResponse().setBody("""{"onboarded":true,"links":{"x":"jack"},"linksPrompted":true}"""))
            client.updateProfile(ProfileUpdate(links = ProfileLinks().with(ProfileLinks.Kind.X, "  @jack ").with(ProfileLinks.Kind.PHONE, "   "), linksPrompted = true))
            val body = ProtocolJson.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals(setOf("links", "linksPrompted"), body.keys)
            val links = body["links"]!!.jsonObject
            assertEquals(setOf("github", "x", "linkedin", "instagram", "website", "phone"), links.keys)
            assertEquals("\"@jack\"", links["x"].toString())
            assertEquals("null", links["github"].toString())
            assertThrows(IllegalArgumentException::class.java) { ProfileUpdate(linksPrompted = false) }
            assertEquals(ProfileUpdate(assistantName = "Wren", links = ProfileLinks(github = "a"), linksPrompted = true),
                ProfileUpdate(assistantName = "Wren", links = ProfileLinks(github = "a")) + ProfileUpdate(linksPrompted = true))
            assertEquals(ProfileUpdate(onboarded = true), ProfileUpdate(onboarded = true, links = ProfileLinks(github = "a"), linksPrompted = true).withoutLinks)
        }
    }
    @Test fun profileResearchDecodesEveryStatusWithDefaults() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"status":"completed","found":true,"headline":"You build tools","summary":"You maintain a CLI.","facts":[{"text":"Maintains a CLI","source":"https://github.com/x"}],
                "suggestions":[{"title":"Plan a release","body":"Ships monthly","prompt":"Help me plan my next release."}],"sources":[{"title":"GitHub","url":"https://github.com/x"}],"feedPostId":"post-1","requestedAt":"2026-10-19T10:00:00.000Z","completedAt":"2026-10-19T10:03:00Z"}"""))
            val completed = client.profileResearch()
            assertEquals("/api/v1/profile/research", server.takeRequest().path)
            assertEquals(ProfileResearch.Status.COMPLETED, completed.kind); assertFalse(completed.inProgress)
            assertEquals("Help me plan my next release.", completed.suggestions.single().prompt)
            assertEquals("https://github.com/x", completed.facts.single().source)
            server.enqueue(MockResponse().setResponseCode(202).setBody("""{"status":"pending","requestedAt":"2026-10-19T10:00:00Z"}"""))
            val pending = client.requestProfileResearch()
            val request = server.takeRequest()
            assertEquals("POST", request.method); assertEquals("/api/v1/profile/research", request.path)
            assertTrue(pending.inProgress); assertEquals(emptyList<ProfileResearchSuggestion>(), pending.suggestions)
            server.enqueue(MockResponse().setBody("""{"status":"later-kind"}"""))
            assertEquals(ProfileResearch.Status.NONE, client.profileResearch().kind)
            server.takeRequest()
            server.enqueue(MockResponse().setResponseCode(409).setBody("""{"error":{"code":"profile_links_required","message":"Add at least one link to your profile first."}}"""))
            val refused = assertThrows(ApiException::class.java) { runBlocking { client.requestProfileResearch() } }
            assertEquals("profile_links_required", refused.code)
        }
    }
}
