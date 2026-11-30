package ai.impo.data

import ai.impo.client.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.flow.*
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class AccountProfileSessionTest {
    private class Preferences : ProfilePreferences {
        val values = mutableMapOf<String, ProfileCache>()
        override suspend fun read(account: String) = values[account] ?: ProfileCache()
        override suspend fun update(account: String, change: (ProfileCache) -> ProfileCache): ProfileCache =
            change(read(account)).also { values[account] = it }
    }
    private class Api : ProfileApi {
        var profile = AccountProfile(false)
        var readFailure: Exception? = null
        var loseProfileResponse = false
        /** Most tests model an account already in line with this device, so loads send no language or region PATCH. */
        var matchDevice = true
        var afterGet: suspend () -> Unit = {}
        var afterUpdate: suspend () -> Unit = {}
        var beforeUpdate: (ProfileUpdate) -> Unit = {}
        /** A server without profile links rejects the whole patch, like production before the feature. */
        var withoutLinks = false
        /** Reject the next links value with this message, as the server does for an invalid handle. */
        var rejectLinks: String? = null
        val patches = mutableListOf<ProfileUpdate>()
        val locations = mutableListOf<BriefLocation?>()
        var reads = 0
        override suspend fun get(): AccountProfile {
            reads++
            val snapshot = served()
            afterGet()
            readFailure?.let { throw it }
            return snapshot
        }
        override suspend fun update(value: ProfileUpdate): AccountProfile {
            beforeUpdate(value)
            patches += value
            if (withoutLinks && (value.links != null || value.linksPrompted != null)) throw ApiException(400, "invalid_request", "Unsupported profile field")
            rejectLinks?.takeIf { value.links != null }?.let { rejectLinks = null; throw ApiException(400, "invalid_request", it) }
            profile = profile.copy(onboarded = profile.onboarded || value.onboarded == true,
                aiConsent = value.aiConsent ?: profile.aiConsent,
                model = value.model.let { if (it != null) it.id else profile.model },
                customInstructions = value.customInstructions ?: profile.customInstructions,
                displayName = value.displayName?.ifEmpty { null } ?: profile.displayName.takeIf { value.displayName == null },
                assistantName = value.assistantName ?: profile.assistantName, avatarIndex = value.avatarIndex ?: profile.avatarIndex, mode = value.mode ?: profile.mode,
                languages = value.languages ?: profile.languages, locale = value.locale ?: profile.locale, localeAuto = value.localeAuto ?: profile.localeAuto,
                timeZone = value.timeZone ?: profile.timeZone, timeZoneAuto = value.timeZoneAuto ?: profile.timeZoneAuto,
                links = if (withoutLinks) null else value.links ?: profile.links ?: ProfileLinks(),
                linksPrompted = if (withoutLinks) null else (value.linksPrompted ?: profile.linksPrompted ?: false) || value.links?.isEmpty == false)
            afterUpdate()
            if (loseProfileResponse) { loseProfileResponse = false; throw IOException("Response was lost") }
            return served()
        }
        private fun served() = if (!matchDevice) profile else DeviceRegion.current().let { device ->
            profile.copy(languages = profile.languages.ifEmpty { listOf(SpokenLanguages.match(device.language)) },
                locale = if (profile.localeAuto) device.locale else profile.locale, timeZone = if (profile.timeZoneAuto) device.timeZone else profile.timeZone)
        }
        override suspend fun updateLocation(location: BriefLocation?): AccountProfile {
            locations += location
            profile = profile.copy(location = location)
            return served()
        }
        val consents = mutableListOf<Boolean>()
        override suspend fun setAiConsent(allow: Boolean): AccountProfile {
            consents += allow
            profile = profile.copy(aiConsent = allow)
            return served()
        }
        val speechInputs = mutableListOf<String>()
        var failSpeechInput = false
        override suspend fun setSpeechInput(value: String): AccountProfile {
            if (failSpeechInput) throw IOException("offline")
            speechInputs += value
            profile = profile.copy(speechInput = value)
            return served()
        }
        val photoConsents = mutableListOf<Boolean>()
        var failPhotoConsent = false
        override suspend fun setPhotoConsent(allow: Boolean): AccountProfile {
            if (failPhotoConsent) throw IOException("offline")
            photoConsents += allow
            profile = profile.copy(photoConsent = allow)
            return served()
        }
    }

    @Test fun speechInputIsSavedAtOnceAndUnknownOnAnOlderServer() = runTest {
        val api = Api().apply { profile = AccountProfile(true, speechInput = SpeechInput.GEMINI) }
        val first = AccountProfileSession("alice", Preferences(), api, { true })
        first.restore()
        assertEquals(SpeechInput.GEMINI, first.state.value.settings.speechInput)
        api.failSpeechInput = true
        assertEquals("a failed save keeps the old choice", SPEECH_INPUT_SAVE_FAILED, first.setSpeechInput(SpeechInput.DOUBAO))
        assertEquals(SpeechInput.GEMINI, first.state.value.settings.speechInput)
        assertNull("the page shows the failure; the app-wide banner does not", first.state.value.error)
        api.failSpeechInput = false
        assertNull(first.setSpeechInput(SpeechInput.DOUBAO))
        assertEquals(listOf(SpeechInput.DOUBAO), api.speechInputs)
        assertEquals(SpeechInput.DOUBAO, first.state.value.settings.speechInput)
        assertNull(first.state.value.error)
        assertTrue("the choice is never queued as a profile edit", api.patches.none { it != ProfileUpdate() })
        api.profile = AccountProfile(true)
        val olderServer = AccountProfileSession("bob", Preferences(), api, { true })
        olderServer.restore()
        assertNull("no field: no row", olderServer.state.value.settings.speechInput)
        api.profile = AccountProfile(true, speechInput = "whisper")
        val unknown = AccountProfileSession("carol", Preferences(), api, { true })
        unknown.restore()
        assertNull("an unknown service: no row", unknown.state.value.settings.speechInput)
    }

    @Test fun photoConsentIsThePersonsAndIsAskedOnlyUntilTheServerHasIt() = runTest {
        val api = Api().apply { profile = AccountProfile(true, photoConsent = false) }
        val first = AccountProfileSession("alice", Preferences(), api, { true })
        first.restore()
        assertEquals(false, first.state.value.settings.photoConsent)
        api.failPhotoConsent = true
        assertFalse("a failed save keeps asking", first.setPhotoConsent(true))
        assertEquals(false, first.state.value.settings.photoConsent)
        api.failPhotoConsent = false
        assertTrue(first.setPhotoConsent(true))
        assertEquals(listOf(true), api.photoConsents)
        assertEquals(true, first.state.value.settings.photoConsent)
        assertTrue("consent is never queued as a profile edit", api.patches.none { it != ProfileUpdate() })
        val secondDevice = AccountProfileSession("alice", Preferences(), api, { true })
        secondDevice.restore()
        assertEquals("no device asks again", true, secondDevice.state.value.settings.photoConsent)
        api.profile = AccountProfile(true)
        val olderServer = AccountProfileSession("bob", Preferences(), api, { true })
        olderServer.restore()
        assertNull("unknown: no prompt", olderServer.state.value.settings.photoConsent)
    }

    @Test fun aiConsentIsTheAccountsAndARefusalShowsTheDisclosureAgain() = runTest {
        val preferences = Preferences()
        val api = Api().apply { profile = AccountProfile(true, aiConsent = false) }
        val first = AccountProfileSession("alice", preferences, api, { true })
        first.restore()
        assertEquals(false, first.state.value.settings.aiConsent)
        assertTrue(first.setAiConsent(true))
        assertEquals(listOf(true), api.consents)
        assertEquals(true, first.state.value.settings.aiConsent)
        assertTrue("consent is never queued as a profile edit", api.patches.none { it != ProfileUpdate() })
        val secondDevice = AccountProfileSession("alice", Preferences(), api, { true })
        secondDevice.restore()
        assertEquals(true, secondDevice.state.value.settings.aiConsent)
        secondDevice.aiConsentRequired()
        assertEquals(false, secondDevice.state.value.settings.aiConsent)
        secondDevice.restore()
        assertEquals("the next profile load has the last word", true, secondDevice.state.value.settings.aiConsent)
        assertTrue(first.setAiConsent(false))
        assertEquals(false, first.state.value.settings.aiConsent)
    }
    @Test fun personalSetupCommitsConsentAndCompletionInOneRequestWithoutOverwritingAvatar() = runTest {
        val api = Api().apply { profile = AccountProfile(false, assistantName = "Old name", avatarIndex = 2, aiConsent = false) }
        val session = AccountProfileSession("alice", Preferences(), api, { true })
        session.restore()

        assertTrue(session.completeOnboarding(true))

        assertEquals(ProfileUpdate(aiConsent = true, onboarded = true, linksPrompted = true), api.patches.single())
        assertTrue(session.state.value.settings.onboarded)
        assertEquals(true, session.state.value.settings.aiConsent)
        assertEquals(true, session.state.value.settings.linksPrompted)
        assertEquals("impo", session.state.value.settings.assistantName)
        assertEquals(2, session.state.value.settings.avatar)
    }

    @Test fun modelModeSyncsAcrossDevicesAndRetriesWithoutOverwritingOtherProfileFields() = runTest {
        val preferences = Preferences()
        val api = Api().apply { profile = AccountProfile(true, assistantName = "Robin", mode = "Power") }
        val first = AccountProfileSession("alice", preferences, api, { true })
        first.restore()
        assertEquals("Power", first.state.value.settings.mode)
        api.loseProfileResponse = true
        assertFalse(first.save(first.state.value.settings.copy(mode = "Balanced")))
        assertEquals(ProfileUpdate(mode = "Balanced"), preferences.read("alice").pending)
        val reopened = AccountProfileSession("alice", preferences, api, { true })
        reopened.restore()
        assertEquals("Balanced", reopened.state.value.settings.mode)
        assertNull(preferences.read("alice").pending)
        assertEquals("impo", reopened.state.value.settings.assistantName)
        val secondDevice = AccountProfileSession("alice", Preferences(), api, { true })
        secondDevice.restore()
        assertEquals("Balanced", secondDevice.state.value.settings.mode)
        val other = AccountProfileSession("bob", preferences, Api(), { true })
        other.restore()
        assertEquals("Balanced", other.state.value.settings.mode)
    }

    @Test fun customInstructionsSurviveLostResponsesSyncAndClearWithoutCrossingAccounts() = runTest {
        val preferences = Preferences()
        val api = Api().apply { profile = AccountProfile(true, customInstructions = "") }
        val first = AccountProfileSession("alice", preferences, api, { true })
        first.restore()
        api.loseProfileResponse = true
        assertFalse(first.saveRegion(ProfileUpdate(customInstructions = "Be precise.")))
        assertEquals("Be precise.", preferences.read("alice").pending?.customInstructions)
        val reopened = AccountProfileSession("alice", preferences, api, { true })
        reopened.restore()
        assertNull(preferences.read("alice").pending)
        val second = AccountProfileSession("alice", Preferences(), api, { true })
        second.restore()
        assertEquals("Be precise.", second.state.value.settings.customInstructions)
        assertTrue(second.saveRegion(ProfileUpdate(customInstructions = "")))
        reopened.restore()
        assertEquals("", reopened.state.value.settings.customInstructions)
        val bob = AccountProfileSession("bob", preferences, Api(), { true })
        bob.restore()
        assertNull(bob.state.value.settings.customInstructions)
    }

    @Test fun serverAccountIdComesFromTheProfileOfTheCurrentLoginOnly() = runTest {
        val api = Api().apply { profile = AccountProfile(true, accountId = "6f1c2e0a-0000-4000-8000-000000000001") }
        val session = AccountProfileSession("user_clerk", Preferences(), api, { true })
        assertNull(session.serverAccountId.value)
        session.restore()
        assertEquals("6f1c2e0a-0000-4000-8000-000000000001", session.serverAccountId.value)
        // The login changes while the profile request is in flight.
        var current = true
        api.afterGet = { current = false }
        val stale = AccountProfileSession("user_clerk", Preferences(), api, { current })
        runCatching { stale.restore() }
        assertNull(stale.serverAccountId.value)
        val older = AccountProfileSession("user_clerk", Preferences(), Api(), { true })
        older.restore()
        assertNull(older.serverAccountId.value)
    }

    @Test fun returningAccountRestoresItsServerProfileAndKeepsDevicePermissionsLocal() = runTest {
        val preferences = Preferences()
        preferences.values["alice"] = ProfileCache(UserSettings(wifiOnly = true, calendarEnabled = true, contactsEnabled = true))
        val api = Api().apply { profile = AccountProfile(true, "Alex", "Robin", 1) }
        val session = AccountProfileSession("alice", preferences, api, { true })
        session.restore()
        assertTrue(session.state.value.loaded)
        assertEquals(UserSettings("Alex", 1, onboarded = true, wifiOnly = true, calendarEnabled = true, contactsEnabled = true, familyChat = false), session.state.value.settings.withoutRegion())
        assertEquals(session.state.value.settings, preferences.read("alice").settings)
        val other = AccountProfileSession("bob", preferences, Api(), { true })
        other.restore()
        assertEquals(UserSettings(familyChat = false), other.state.value.settings.withoutRegion())
        assertFalse(other.state.value.settings.onboarded)
        assertNotEquals(accountScope("alice"), accountScope("bob"))
    }

    @Test fun outageDoesNotTurnAnUnknownReturningAccountIntoNewOnboarding() = runTest {
        val preferences = Preferences()
        val api = Api().apply { readFailure = IOException("Offline") }
        val freshInstall = AccountProfileSession("alice", preferences, api, { true })
        freshInstall.restore()
        assertFalse(freshInstall.state.value.loaded)
        assertEquals("Offline", freshInstall.state.value.error)
        preferences.values["alice"] = ProfileCache(UserSettings(onboarded = true))
        val cached = AccountProfileSession("alice", preferences, api, { true })
        cached.restore()
        assertTrue(cached.state.value.loaded)
        assertEquals("impo", cached.state.value.settings.assistantName)
        api.readFailure = null
        api.profile = AccountProfile(true, assistantName = "Restored")
        freshInstall.restore()
        assertTrue(freshInstall.state.value.loaded)
        assertNull(freshInstall.state.value.error)
        assertEquals("impo", freshInstall.state.value.settings.assistantName)
    }

    @Test fun acceptedProfileWithLostResponseReplaysExactDurableEditAfterRestart() = runTest {
        val preferences = Preferences()
        val api = Api().apply { loseProfileResponse = true }
        val first = AccountProfileSession("alice", preferences, api, { true })
        api.beforeUpdate = { patch -> assertEquals(patch, preferences.values["alice"]?.pending) }
        assertFalse(first.save(UserSettings("Alex", 2, onboarded = true, healthEnabled = true)))
        val saved = preferences.read("alice")
        assertTrue(saved.settings.onboarded)
        assertEquals("Alex", saved.pending?.displayName)
        assertNotNull(saved.pending)
        val reopened = AccountProfileSession("alice", preferences, api, { true })
        reopened.restore()
        assertEquals(2, api.patches.size)
        assertEquals(api.patches[0], api.patches[1])
        assertNull(preferences.read("alice").pending)
        assertEquals("Alex", api.profile.displayName)
        assertEquals("impo", reopened.state.value.settings.assistantName)
        assertTrue(reopened.state.value.settings.healthEnabled)
        assertNull(reopened.state.value.error)
    }

    @Test fun displayNameTravelsInTheProfilePatchAndRetriesAfterALostResponse() = runTest {
        val preferences = Preferences()
        val api = Api().apply { profile = AccountProfile(true, displayName = "Previous") }
        val session = AccountProfileSession("alice", preferences, api, { true })
        session.restore()
        api.loseProfileResponse = true
        assertFalse(session.save(session.state.value.settings.copy(displayName = "Alex")))
        assertEquals(ProfileUpdate(displayName = "Alex"), api.patches.single())
        assertEquals("Alex", preferences.read("alice").pending?.displayName)
        val reopened = AccountProfileSession("alice", preferences, api, { true })
        reopened.restore()
        assertEquals(api.patches[0], api.patches[1])
        assertEquals("Alex", reopened.state.value.settings.displayName)
        assertNull(preferences.read("alice").pending)
    }

    @Test fun linksCarryAChangedNameInTheSameRequest() = runTest {
        val preferences = Preferences()
        val api = Api().apply { profile = AccountProfile(true, displayName = "Alex", links = ProfileLinks(), linksPrompted = true) }
        val session = AccountProfileSession("alice", preferences, api, { true })
        session.restore()
        assertTrue(session.saveLinks(ProfileLinks(github = "alex"), name = " Alex "))
        assertNull("An unchanged name is not sent", api.patches.last().displayName)
        assertTrue(session.saveLinks(ProfileLinks(github = "alex"), name = "Alex Chen"))
        assertEquals(ProfileUpdate(links = ProfileLinks(github = "alex"), linksPrompted = true, displayName = "Alex Chen"), api.patches.last())
        assertEquals("Alex Chen", session.state.value.settings.displayName)
    }

    @Test fun cityIsSavedAndRemovedOnTheProfile() = runTest {
        val preferences = Preferences()
        val api = Api().apply { profile = AccountProfile(true) }
        val session = AccountProfileSession("alice", preferences, api, { true })
        session.restore()
        val city = BriefLocation("Shanghai", "China", "2026-10-25T00:00:00.000Z", "manual")
        assertTrue(session.saveLocation(city))
        assertEquals(city, session.state.value.settings.location)
        assertEquals(city, preferences.read("alice").settings.location)
        assertTrue(session.saveLocation(null))
        assertEquals(listOf(city, null), api.locations)
        assertNull(session.state.value.settings.location)
        assertTrue(api.patches.isEmpty())
    }

    @Test fun firstLoadSendsDeviceLanguageAndRegionInOnePatchAndKeepsChosenValues() = runTest {
        val preferences = Preferences()
        val api = Api().apply { matchDevice = false; profile = AccountProfile(true) }
        val london = DeviceRegion(Locale.forLanguageTag("zh-Hant-HK"), "en-GB", "Europe/London")
        val session = AccountProfileSession("alice", preferences, api, { true }, device = { london })
        session.restore()
        assertEquals(ProfileUpdate(languages = listOf("zh-TW"), locale = "en-GB", timeZone = "Europe/London"), api.patches.single())
        assertEquals(listOf("zh-TW"), session.state.value.settings.languages)
        assertEquals("Europe/London", session.state.value.settings.timeZone)
        assertNull(preferences.read("alice").pending)
        // A chosen zone and format stay put when the device moves; an unchanged account sends nothing.
        assertTrue(session.saveRegion(ProfileUpdate(timeZone = "Asia/Tokyo", timeZoneAuto = false)))
        assertTrue(session.saveRegion(ProfileUpdate(locale = "ja-JP", localeAuto = false)))
        val travelling = AccountProfileSession("alice", preferences, api, { true }, device = { london.copy(locale = "fr-FR", timeZone = "Europe/Paris") })
        travelling.restore()
        assertEquals(3, api.patches.size)
        assertEquals("Asia/Tokyo", travelling.state.value.settings.timeZone)
        assertEquals("ja-JP", travelling.state.value.settings.locale)
        assertTrue(travelling.saveRegion(ProfileUpdate(timeZone = "Europe/Paris", timeZoneAuto = true)))
        assertEquals(ProfileUpdate(timeZone = "Europe/Paris", timeZoneAuto = true), api.patches.last())
        assertTrue(travelling.state.value.settings.timeZoneAuto)
    }

    @Test fun regionEditIsSavedBeforeThePatchAndReplaysAfterALostResponse() = runTest {
        val preferences = Preferences()
        val api = Api().apply { profile = AccountProfile(true) }
        val session = AccountProfileSession("alice", preferences, api, { true })
        session.restore()
        api.loseProfileResponse = true
        api.beforeUpdate = { patch -> assertEquals(patch, preferences.values["alice"]?.pending) }
        assertFalse(session.saveRegion(ProfileUpdate(languages = listOf("ja-JP", "en-US"))))
        assertEquals("last acknowledged languages stay visible", session.state.value.settings.languages, preferences.read("alice").settings.languages)
        assertNotEquals(listOf("ja-JP", "en-US"), session.state.value.settings.languages)
        assertEquals(ProfileUpdate(languages = listOf("ja-JP", "en-US")), preferences.read("alice").pending)
        // A later name edit folds into the same pending PATCH instead of dropping the languages.
        api.loseProfileResponse = true
        assertFalse(session.save(session.state.value.settings.copy(displayName = "Wren")))
        api.beforeUpdate = {}
        val reopened = AccountProfileSession("alice", preferences, api, { true })
        reopened.restore()
        assertEquals(listOf("ja-JP", "en-US"), api.patches.last().languages)
        assertEquals("Wren", api.patches.last().displayName)
        assertNull(preferences.read("alice").pending)
        assertEquals(listOf("ja-JP", "en-US"), reopened.state.value.settings.languages)
    }

    @Test fun failedProfileLookupNeverSendsDeviceDefaults() = runTest {
        val api = Api().apply { matchDevice = false; readFailure = IOException("Offline") }
        val session = AccountProfileSession("alice", Preferences(), api, { true }, device = { DeviceRegion(Locale.US, "en-US", "UTC") })
        session.restore()
        assertEquals("Offline", session.state.value.error)
        assertTrue(api.patches.isEmpty())
    }

    @Test fun fullLengthRemoteNameSurvivesPreferenceEditsAndNewNamesUseServerLimit() = runTest {
        val preferences = Preferences()
        val name = "A".repeat(100)
        val api = Api().apply { profile = AccountProfile(true, displayName = name) }
        val session = AccountProfileSession("alice", preferences, api, { true })
        session.restore()
        assertTrue(session.save(session.state.value.settings.copy(wifiOnly = true)))
        assertEquals(name, preferences.read("alice").settings.displayName)
        assertTrue(api.patches.isEmpty())
        assertTrue(session.save(session.state.value.settings.copy(displayName = "B".repeat(101))))
        assertEquals("B".repeat(100), api.patches.single().displayName)
        val fallback = AccountProfileSession("bob", preferences, Api(), { true }, fallbackName = "C".repeat(101))
        fallback.restore()
        assertEquals("C".repeat(100), fallback.state.value.settings.displayName)
    }

    @Test fun profileResponseFromOldLoginCannotOverwriteSameUsersNewLogin() = runTest {
        val preferences = Preferences()
        var generation = 1
        val release = CompletableDeferred<Unit>()
        val oldApi = Api().apply {
            profile = AccountProfile(true, displayName = "Old result")
            afterGet = { withContext(NonCancellable) { release.await() } }
        }
        val old = AccountProfileSession("alice", preferences, oldApi, { generation == 1 })
        val oldJob = launch { old.restore() }
        runCurrent()
        generation = 2
        val current = AccountProfileSession("alice", preferences, Api().apply { profile = AccountProfile(true, displayName = "New session") }, { generation == 2 })
        current.restore()
        release.complete(Unit)
        oldJob.join()
        assertEquals("New session", preferences.read("alice").settings.displayName)
        assertEquals("New session", current.state.value.settings.displayName)
        assertFalse(old.state.value.loaded)
    }

    @Test fun lateAcknowledgmentCannotClearTheNewLoginPendingChanges() = runTest {
        val preferences = Preferences()
        var generation = 1
        val release = CompletableDeferred<Unit>()
        val oldApi = Api().apply { afterUpdate = { withContext(NonCancellable) { release.await() } } }
        val old = AccountProfileSession("alice", preferences, oldApi, { generation == 1 })
        val oldJob = launch { old.save(UserSettings(displayName = "First")) }
        runCurrent()
        generation = 2
        val current = AccountProfileSession("alice", preferences, Api().apply { loseProfileResponse = true }, { generation == 2 })
        assertFalse(current.save(UserSettings(displayName = "Second")))
        release.complete(Unit)
        oldJob.join()
        assertEquals("Second", preferences.read("alice").settings.displayName)
        assertEquals("Second", preferences.read("alice").pending?.displayName)
    }

    @Test fun avatarMigrationPreservesEachOldLookAndNeverReinterpretsNewCache() {
        val shared = listOf(3, 0, 1, 2, 4, 5)
        shared.forEachIndexed { old, expected ->
            val migrated = decodeProfileCache(null, """{"avatar":$old,"onboarded":true,"calendarEnabled":true}""")
            assertEquals(expected, migrated.settings.avatar)
            assertTrue(migrated.settings.onboarded)
            assertTrue(migrated.settings.calendarEnabled)
            assertEquals(migrated, decodeProfileCache(ProtocolJson.encodeToString(migrated), """{"avatar":$old}"""))
        }
        assertEquals(3, decodeProfileCache(null, "{}").settings.avatar)
        assertEquals(3, decodeProfileCache(null, null).settings.avatar)
    }

    @Test fun missingIosCustomPhotoKeepsLocalLookAndPreferenceSaveDoesNotOverwriteRemotePhoto() = runTest {
        val preferences = Preferences()
        preferences.values["alice"] = ProfileCache(UserSettings(avatar = 2, onboarded = true))
        val api = Api().apply { profile = AccountProfile(true, avatarIndex = 6) }
        val session = AccountProfileSession("alice", preferences, api, { true })
        session.restore()
        assertEquals(2, session.state.value.settings.avatar)
        assertTrue(session.save(session.state.value.settings.copy(calendarEnabled = true, contactsEnabled = true)))
        assertTrue(api.patches.isEmpty())
        assertEquals(6, api.profile.avatarIndex)
    }

    @Test fun developmentUsesRealProfileRoutesAndCanStillOpenOlderLocalBackend() = runTest {
        val api = Api().apply { profile = AccountProfile(true, assistantName = "Fixture account") }
        val session = AccountProfileSession("development", Preferences(), api, { true }, development = true)
        session.restore()
        assertEquals(1, api.reads)
        assertEquals("impo", session.state.value.settings.assistantName)
        assertTrue(session.save(session.state.value.settings.copy(displayName = "Edited")))
        assertEquals("Edited", api.patches.single().displayName)
        val unavailable = AccountProfileSession("old-server", Preferences(), Api().apply { readFailure = IOException("503") }, { true }, development = true)
        unavailable.restore()
        assertTrue(unavailable.state.value.loaded)
        assertNotNull(unavailable.state.value.error)
    }

    @Test fun onlyAReturnedReadIsThisLaunchsAnswerInReleaseAndDevelopmentBuilds() = runTest {
        for (development in listOf(true, false)) {
            val held = CompletableDeferred<Unit>()
            val api = Api().apply { profile = AccountProfile(false, family = true); afterGet = { held.await() } }
            val session = AccountProfileSession("bob", Preferences(), api, { true }, development = development)
            val aborted = launch { session.restore() }
            runCurrent()
            aborted.cancelAndJoin()
            val left = session.state.value
            assertEquals(development, left.loaded)
            assertFalse(left.busy)
            assertNull(left.error)
            assertFalse("an aborted read is not an answer (development=$development)", left.answered)

            api.afterGet = {}
            api.readFailure = IOException("503")
            session.restore()
            assertFalse("a failed read is not an answer (development=$development)", session.state.value.answered)

            api.readFailure = null
            session.restore()
            assertTrue(session.state.value.answered)
            assertTrue(session.state.value.settings.family)
            assertTrue(session.save(session.state.value.settings.copy(displayName = "Bob")))
            assertTrue("a later local edit keeps this launch's answer", session.state.value.answered)
        }
    }

    @Test fun anAbortedProfileReadNeverTakesTheOpenGroupAway() = runTest {
        val group = ActiveContext("7b0f4d36-5b8a-4f53-9d1e-0c4c2b8b9a11", "The Smiths", "member")
        for (development in listOf(true, false)) {
            val held = CompletableDeferred<Unit>()
            val api = Api().apply { profile = AccountProfile(false, family = true); afterGet = { held.await() } }
            val session = AccountProfileSession("bob-smiths", Preferences(), api, { true }, development = development)
            val first = launch { session.restore() }
            runCurrent()
            first.cancelAndJoin()
            val aborted = session.state.value
            assertFalse("the Group's empty cache says no Family (development=$development)", aborted.settings.family)
            assertFalse("the stream's second read aborted the first: not an answer (development=$development)", profileClosesFamily(group, aborted))

            val second = launch { session.restore() }
            runCurrent()
            assertFalse(profileClosesFamily(group, session.state.value))
            held.complete(Unit)
            second.join()
            assertTrue(session.state.value.answered)
            assertFalse("this launch's answer keeps the Group (development=$development)", profileClosesFamily(group, session.state.value))
        }
        val closed = AccountProfileSession("bob-smiths", Preferences(), Api().apply { profile = AccountProfile(false, family = false) }, { true }, development = true)
        closed.restore()
        assertTrue("this launch's answer with Family off takes the Group away", profileClosesFamily(group, closed.state.value))
        assertFalse("Personal is never taken away", profileClosesFamily(null, closed.state.value))
    }

    @Test fun tokenOwnerRejectsSameUserNewSessionOrEndpointBeforeAndAfterRefresh() {
        val original = Account("alice", "Alex", null, "https://api.example", false, "session-1")
        original.requireCurrent(original, "alice", "session-1")
        listOf(original.copy(sessionId = "session-2"), original.copy(id = "bob"), original.copy(baseUrl = "https://other.example")).forEach { current ->
            assertThrows(AccountChangedException::class.java) { original.requireCurrent(current, current.id, current.sessionId) }
        }
        assertThrows(AccountChangedException::class.java) { original.requireCurrent(original, "alice", "session-2") }
        assertThrows(AccountChangedException::class.java) { original.requireCurrent(null, null, null) }
    }

    @Test fun queuedPreferenceEditCannotUndoNameSavedFromTheSameUiSnapshot() = runTest {
        val preferences = Preferences()
        val release = CompletableDeferred<Unit>()
        val api = Api().apply { afterUpdate = { release.await() } }
        val session = AccountProfileSession("alice", preferences, api, { true })
        session.restore()
        val baseline = session.state.value.settings
        val nameSave = async { session.save(baseline.copy(displayName = "Wren"), baseline) }
        runCurrent()
        val permissionSave = async { session.save(baseline.copy(contactsEnabled = true), baseline) }
        runCurrent()
        assertTrue(permissionSave.isCompleted)
        assertFalse(nameSave.isCompleted)
        release.complete(Unit)
        assertTrue(nameSave.await())
        assertTrue(permissionSave.await())
        assertEquals("Wren", preferences.read("alice").settings.displayName)
        assertTrue(preferences.read("alice").settings.contactsEnabled)
        assertEquals(1, api.patches.size)
    }

    @Test fun policyRevocationDoesNotWaitForEarlierProfileNetworkAndSurvivesItsAcknowledgment() = runTest {
        val preferences = Preferences()
        preferences.values["alice"] = ProfileCache(UserSettings(onboarded = true, recordingLocation = true, contactsEnabled = true))
        val release = CompletableDeferred<Unit>()
        val api = Api().apply { profile = AccountProfile(true); afterUpdate = { release.await() } }
        val session = AccountProfileSession("alice", preferences, api, { true })
        session.restore()
        val baseline = session.state.value.settings
        val profileSave = async { session.save(baseline.copy(displayName = "Wren"), baseline) }
        runCurrent()
        assertFalse(profileSave.isCompleted)
        assertTrue(session.save(baseline.copy(contactsEnabled = false, recordingLocation = false, wifiOnly = true), baseline))
        assertFalse(session.state.value.settings.contactsEnabled)
        assertFalse(session.state.value.settings.recordingLocation)
        assertTrue(session.state.value.settings.wifiOnly)
        assertEquals("Wren", preferences.read("alice").pending?.displayName)
        release.complete(Unit)
        assertTrue(profileSave.await())
        assertFalse(preferences.read("alice").settings.contactsEnabled)
        assertFalse(session.state.value.settings.recordingLocation)
        assertTrue(session.state.value.settings.wifiOnly)
    }

    @Test fun localPrivacyPolicyChangesPublishBeforeSlowRemoteProfileAcknowledgment() = runTest {
        val preferences = Preferences()
        preferences.values["alice"] = ProfileCache(UserSettings(onboarded = true, recordingLocation = true))
        val release = CompletableDeferred<Unit>()
        val api = Api().apply { profile = AccountProfile(true); afterUpdate = { release.await() } }
        val session = AccountProfileSession("alice", preferences, api, { true })
        val observed = mutableListOf<Pair<Boolean, Boolean>>()
        val collector = backgroundScope.launch { session.state.filter { it.localLoaded }.map { it.settings.wifiOnly to it.settings.recordingLocation }.distinctUntilChanged().collect { observed += it } }
        runCurrent()
        assertTrue(observed.isEmpty()) // Placeholder defaults never change native policies.
        session.restore()
        runCurrent()
        val saving = async { session.save(session.state.value.settings.copy(displayName = "Wren", wifiOnly = true, recordingLocation = false)) }
        runCurrent()
        assertFalse(saving.isCompleted)
        assertEquals(true to false, observed.last())
        assertTrue(preferences.read("alice").settings.wifiOnly)
        assertFalse(preferences.read("alice").settings.recordingLocation)
        release.complete(Unit)
        assertTrue(saving.await())
        collector.cancel()
    }

    private fun UserSettings.withoutRegion() = copy(languages = emptyList(), locale = null, timeZone = null)

    @Test fun linksSaveToTheAccountAndAnswerThePromptOnEveryDevice() = runTest {
        val preferences = Preferences()
        val api = Api().apply { profile = AccountProfile(true, links = ProfileLinks(), linksPrompted = false) }
        val session = AccountProfileSession("alice", preferences, api, { true })
        session.restore()
        assertEquals(false, session.state.value.settings.linksPrompted)
        assertTrue(session.state.value.settings.links.isEmpty)
        api.loseProfileResponse = true
        assertFalse(session.saveLinks(ProfileLinks(github = "octocat")))
        assertEquals(ProfileLinks(github = "octocat"), session.state.value.settings.links)
        assertEquals(true, session.state.value.settings.linksPrompted)
        assertEquals(ProfileUpdate(links = ProfileLinks(github = "octocat"), linksPrompted = true), preferences.read("alice").pending)
        // The lost response is replayed exactly after a relaunch, then the account's answer is read back.
        val reopened = AccountProfileSession("alice", preferences, api, { true })
        reopened.restore()
        assertEquals(2, api.patches.size); assertEquals(api.patches[0], api.patches[1])
        assertNull(preferences.read("alice").pending)
        assertEquals(ProfileLinks(github = "octocat"), reopened.state.value.settings.links)
        val secondDevice = AccountProfileSession("alice", Preferences(), api, { true })
        secondDevice.restore()
        assertEquals(true, secondDevice.state.value.settings.linksPrompted)
        assertEquals(ProfileLinks(github = "octocat"), secondDevice.state.value.settings.links)
        // A rejected handle is dropped and reported; the account keeps what it had.
        api.rejectLinks = "github must be a GitHub username"
        assertFalse(reopened.saveLinks(ProfileLinks(github = "not a user")))
        assertEquals("github must be a GitHub username", reopened.state.value.error)
        assertNull(preferences.read("alice").pending)
    }

    @Test fun notNowIsRememberedOnTheAccountAndOnboardingLinksStepFinishesOnboarding() = runTest {
        val preferences = Preferences()
        val api = Api().apply { profile = AccountProfile(true, links = ProfileLinks(), linksPrompted = false) }
        val session = AccountProfileSession("alice", preferences, api, { true })
        session.restore()
        assertTrue(session.skipLinksPrompt())
        assertEquals(ProfileUpdate(linksPrompted = true), api.patches.last())
        assertEquals(true, session.state.value.settings.linksPrompted)
        val newAccount = AccountProfileSession("bob", Preferences(), Api().apply { profile = AccountProfile(false, linksPrompted = false) }, { true })
        newAccount.restore()
        assertFalse(newAccount.state.value.settings.onboarded)
        assertTrue(newAccount.saveLinks(ProfileLinks(website = "https://octo.dev"), finishOnboarding = true))
        assertTrue(newAccount.state.value.settings.onboarded)
        assertEquals(true, newAccount.state.value.settings.linksPrompted)
        val skipped = AccountProfileSession("carol", Preferences(), Api().apply { profile = AccountProfile(false, linksPrompted = false) }, { true })
        skipped.restore()
        assertTrue(skipped.skipLinksPrompt(finishOnboarding = true))
        assertTrue(skipped.state.value.settings.onboarded)
    }

    @Test fun serverWithoutLinksStillReceivesOnboardingAndKeepsLinksOnThisDevice() = runTest {
        val preferences = Preferences()
        val api = Api().apply { withoutLinks = true }
        val session = AccountProfileSession("alice", preferences, api, { true })
        session.restore()
        assertNull(session.state.value.settings.linksPrompted)
        assertTrue(session.saveLinks(ProfileLinks(github = "octocat"), finishOnboarding = true))
        assertEquals(2, api.patches.size)
        assertEquals(ProfileUpdate(onboarded = true, links = ProfileLinks(github = "octocat"), linksPrompted = true), api.patches[0])
        assertEquals("the rest of the patch arrives without the links", ProfileUpdate(onboarded = true), api.patches[1])
        assertTrue(api.profile.onboarded)
        assertTrue(session.state.value.settings.onboarded)
        assertEquals(ProfileLinks(github = "octocat"), session.state.value.settings.links)
        assertNull(session.state.value.error)
        assertNull(preferences.read("alice").pending)
        // Reads from that server never clear what this device knows.
        val reopened = AccountProfileSession("alice", preferences, api, { true })
        reopened.restore()
        assertEquals(ProfileLinks(github = "octocat"), reopened.state.value.settings.links)
    }
    @Test fun modelMarkWaitsForAcknowledgementAndNullClearSurvivesRestart() = runTest {
        val prefs = Preferences()
        val api = Api().apply { profile = AccountProfile(true, mode = "Power", plan = AccountPlan("pro")) }
        val session = AccountProfileSession("alice", prefs, api, { true })
        session.restore()
        val response = CompletableDeferred<Unit>()
        api.afterUpdate = { response.await() }
        val saving = async { session.saveModel("gpt-6.2-sol") }
        runCurrent()
        assertNull(session.state.value.settings.model)
        assertEquals("gpt-6.2-sol", prefs.read("alice").pending?.model?.id)
        response.complete(Unit)
        assertTrue(saving.await())
        assertEquals("gpt-6.2-sol", session.state.value.settings.model)
        api.afterUpdate = {}
        api.loseProfileResponse = true
        assertFalse(session.saveModel(null))
        assertEquals("gpt-6.2-sol", session.state.value.settings.model)
        val persisted = ProtocolJson.decodeFromString<ProfileCache>(ProtocolJson.encodeToString(prefs.read("alice")))
        assertNotNull(persisted.pending?.model)
        assertNull(persisted.pending?.model?.id)
        prefs.values["alice"] = persisted
        val reopened = AccountProfileSession("alice", prefs, api, { true })
        reopened.restore()
        assertNull(reopened.state.value.settings.model)
        assertNull(prefs.read("alice").pending)
    }

    @Test fun refusedModelDropsPaidIntentAndKeepsLastAcknowledgedChoice() = runTest {
        val prefs = Preferences()
        val api = Api().apply { profile = AccountProfile(true, mode = "Power", plan = AccountPlan("pro"), model = "gpt-6.2-sol") }
        val session = AccountProfileSession("alice", prefs, api, { true })
        session.restore()
        api.beforeUpdate = { throw ApiException(402, "subscription_required", "Pro required") }
        assertFalse(session.saveModel("claude-opus-5-5", activatePower = true))
        assertEquals("gpt-6.2-sol", session.state.value.settings.model)
        assertEquals("Balanced", session.state.value.settings.mode)
        assertFalse(session.state.value.settings.planPro)
        assertNull(prefs.read("alice").pending)
    }

    @Test fun lateModelAcknowledgementCannotChangeAnotherOwner() = runTest {
        val prefs = Preferences()
        val api = Api().apply { profile = AccountProfile(true, mode = "Power", plan = AccountPlan("pro"), model = "claude-sonnet-5-5") }
        var current = true
        val session = AccountProfileSession("alice", prefs, api, { current })
        session.restore()
        prefs.values["bob"] = ProfileCache(UserSettings(model = "gemini-4-neon"))
        api.afterUpdate = { current = false }
        val result = runCatching { session.saveModel("gpt-6.2-sol") }
        assertTrue(result.exceptionOrNull() is AccountChangedException)
        assertEquals("claude-sonnet-5-5", session.state.value.settings.model)
        assertEquals("gemini-4-neon", prefs.read("bob").settings.model)
        assertEquals("gpt-6.2-sol", prefs.read("alice").pending?.model?.id)
    }

    @Test fun mismatchedModelReadbackRetainsTheIntentAndOldMark() = runTest {
        val prefs = Preferences()
        val api = Api().apply { profile = AccountProfile(true, mode = "Power", plan = AccountPlan("pro"), model = "claude-sonnet-5-5") }
        val session = AccountProfileSession("alice", prefs, api, { true })
        session.restore()
        api.afterUpdate = { api.profile = api.profile.copy(model = "other") }
        assertFalse(session.saveModel("gpt-6.2-sol"))
        assertEquals("claude-sonnet-5-5", session.state.value.settings.model)
        assertEquals("gpt-6.2-sol", prefs.read("alice").pending?.model?.id)
        assertTrue(session.state.value.error.orEmpty().contains("not saved"))
    }

    @Test fun choicesKeepSavedValuesDuringWritesAndAfterRefusal() = runTest {
        val prefs = Preferences()
        val api = Api().apply { profile = AccountProfile(true, mode = "Balanced", avatarIndex = 3, languages = listOf("en-US"), plan = AccountPlan("pro")) }
        val session = AccountProfileSession("alice", prefs, api, { true })
        session.restore()
        api.beforeUpdate = {
            assertTrue(session.state.value.busy)
            assertEquals("Balanced", session.state.value.settings.mode)
            assertEquals(3, session.state.value.settings.avatar)
            throw ApiException(400, "invalid_request", "Choice refused")
        }
        assertFalse(session.save(session.state.value.settings.copy(mode = "Power", avatar = 2)))
        assertEquals("Balanced", session.state.value.settings.mode)
        assertEquals(3, session.state.value.settings.avatar)
        assertNull(prefs.read("alice").pending)
        assertEquals("Choice refused", session.state.value.error)
        val languages = session.state.value.settings.languages
        api.beforeUpdate = {
            assertEquals(languages, session.state.value.settings.languages)
            throw ApiException(400, "invalid_request", "Language refused")
        }
        assertFalse(session.saveRegion(ProfileUpdate(languages = listOf("ja-JP"))))
        assertEquals(languages, session.state.value.settings.languages)
        assertNull(prefs.read("alice").pending)
        api.beforeUpdate = { assertEquals(languages, session.state.value.settings.languages) }
        assertTrue(session.saveRegion(ProfileUpdate(languages = listOf("ja-JP"))))
        assertEquals(listOf("ja-JP"), session.state.value.settings.languages)
    }

}
