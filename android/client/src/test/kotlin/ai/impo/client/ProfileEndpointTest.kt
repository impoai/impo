package ai.impo.client

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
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
    @Test fun aPlanThatChargesTwiceNamesTheOtherStores() {
        val plan = ProtocolJson.decodeFromString(AccountPlan.serializer(), """{"tier":"pro","store":"apple","duplicate":true,"duplicateStores":["google","stripe"]}""")
        assertEquals(listOf("google", "stripe"), plan.otherStores)
        assertEquals("apple", plan.store)
        assertEquals("an older server names no store", emptyList<String>(), ProtocolJson.decodeFromString(AccountPlan.serializer(), """{"tier":"pro","duplicate":true}""").otherStores)
        assertNull(ProtocolJson.decodeFromString(AccountPlan.serializer(), """{"tier":"pro","store":"apple"}""").otherStores)
        assertNull(AccountPlan("pro", duplicateStores = listOf("google")).otherStores)
        assertNull("a Free plan charges nothing", AccountPlan("free", duplicate = true, duplicateStores = listOf("google")).otherStores)
    }
    @Test fun webBillingReadsTheStatusAndAsksForALinkOnTheNamedRoute() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"available":false,"canManage":false}"""))
            assertEquals(WebBillingStatus(available = false), client.webBillingStatus("card"))
            assertEquals("/api/v1/subscription/card", server.takeRequest().path)
            server.enqueue(MockResponse().setBody("""{"available":true,"canManage":true,"hasSubscription":true,"price":{"amount":1999,"currency":"usd","interval":"month"},"plan":{"tier":"pro","store":"card","duplicate":true}}"""))
            val status = client.webBillingStatus("card")
            assertEquals(BillingPrice(1999, "usd", "month"), status.price)
            assertTrue(status.canManage && status.hasSubscription && status.plan!!.isPro)
            server.takeRequest()
            server.enqueue(MockResponse().setBody("""{"url":"https://pay.example/session"}"""))
            assertEquals("https://pay.example/session", client.webBillingLink("card", "checkout", buildJsonObject { put("channel", "android_apk") }))
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/subscription/card/checkout", request.path)
            assertEquals("""{"channel":"android_apk"}""", request.body.readUtf8())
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

    @Test fun onlyAnAnsweredProfileCanRequireAName() {
        assertNull(displayNameRequired(null))
        assertEquals(true, displayNameRequired(AccountProfile(onboarded = true)))
        assertEquals(true, displayNameRequired(AccountProfile(onboarded = false, displayName = "  ")))
        assertEquals(false, displayNameRequired(AccountProfile(onboarded = false, displayName = " Alice ")))
        assertNull(requiredDisplayName("   "))
        assertNull(requiredDisplayName("Ali\u0000ce"))
        assertNull(requiredDisplayName("x".repeat(101)))
        assertEquals("x".repeat(100), requiredDisplayName("  " + "x".repeat(100) + " "))
        assertEquals("Alice Smith", requiredDisplayName("  Alice Smith "))
    }

    @Test fun savingTheRequiredNamePatchesOnlyDisplayName() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"onboarded":false,"displayName":"Alice Smith"}"""))
            val profile = client.updateProfile(ProfileUpdate(displayName = requiredDisplayName(" Alice Smith ")))
            assertEquals(false, displayNameRequired(profile))
            server.takeRequest().let {
                assertEquals("PATCH", it.method)
                assertEquals("/api/v1/profile", it.path)
                assertEquals("""{"displayName":"Alice Smith"}""", it.body.readUtf8())
            }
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
            assertFalse(client.updateProfile(ProfileUpdate(displayName = "Wren")).onboarded)
            val name = server.takeRequest()
            assertEquals("PATCH", name.method)
            assertEquals(setOf("displayName"), ProtocolJson.parseToJsonElement(name.body.readUtf8()).jsonObject.keys)
            server.enqueue(MockResponse().setBody("""{"onboarded":true,"avatarIndex":6}"""))
            assertEquals(6, client.updateProfile(ProfileUpdate(onboarded = true)).avatarIndex)
            assertEquals(setOf("onboarded"), ProtocolJson.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject.keys)
            assertThrows(IllegalArgumentException::class.java) { ProfileUpdate(onboarded = false) }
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
        assertEquals("en-US", DeviceRegion.localeTag(Locale.forLanguageTag("en-US-u-fw-mon")))
        assertEquals("en-US", DeviceRegion.localeTag(Locale.forLanguageTag("en-US-u-mu-celsius")))
        assertEquals("de-DE", DeviceRegion.localeTag(Locale.forLanguageTag("de-DE-u-ca-gregory-co-phonebk-fw-mon")))
        assertEquals("zh-Hans-CN", DeviceRegion.localeTag(Locale.forLanguageTag("zh-Hans-CN-u-fw-mon")))
        assertEquals("ca-ES-valencia", DeviceRegion.localeTag(Locale.forLanguageTag("ca-ES-valencia")))
        assertEquals("en-US", DeviceRegion.localeTag(Locale.forLanguageTag("en-US-x-lvariant-posix")))
        assertEquals("en-US", DeviceRegion.localeTag(Locale("en", "US", "POSIX")))
        assertEquals("en-US", DeviceRegion.localeTag(Locale.forLanguageTag("en-US-posix")))
        assertEquals("en-US", DeviceRegion.localeTag(Locale.forLanguageTag("en-US-POSIX")))
        assertEquals("de-CH-1996", DeviceRegion.localeTag(Locale.forLanguageTag("de-CH-1996")))
        assertEquals("ca-ES-valencia", DeviceRegion.localeTag(Locale("ca", "ES", "valencia")))
        val serverLocale = Regex("^[A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,8}){0,3}$")
        listOf("en-US-u-fw-mon", "ja-JP-u-ca-japanese", "sr-Latn-RS-u-nu-latn", "de-CH-1996-u-co-phonebk").forEach {
            assertTrue(it, serverLocale.matches(DeviceRegion.localeTag(Locale.forLanguageTag(it))))
        }
    }
    @Test fun eachSpaceGetsOneAutomaticFillPerDeviceValue() {
        val fills = RegionFills()
        val zone = ProfileUpdate(locale = "en-US", timeZone = "Asia/Shanghai")
        assertEquals("a fresh Group's empty region", zone, fills.take("alice|chens", zone))
        assertNull("the next load, if the server kept another spelling or refused it", fills.take("alice|chens", zone))
        assertEquals("another Group is its own", zone, fills.take("alice|garden", zone))
        assertNull("nothing to fill", fills.take("alice|chens", null))
        val moved = ProfileUpdate(timeZone = "Asia/Tokyo")
        assertEquals("the phone's time zone changed once", moved, fills.take("alice", moved))
        assertNull(fills.take("alice", moved))
        assertEquals("and back", ProfileUpdate(timeZone = "Asia/Shanghai"), fills.take("alice", ProfileUpdate(timeZone = "Asia/Shanghai")))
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
            assertEquals(ProfileUpdate(displayName = "Wren", links = ProfileLinks(github = "a"), linksPrompted = true),
                ProfileUpdate(displayName = "Wren", links = ProfileLinks(github = "a")) + ProfileUpdate(linksPrompted = true))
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
