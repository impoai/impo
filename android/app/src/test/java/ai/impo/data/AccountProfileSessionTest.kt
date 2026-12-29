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
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val restoreFailed get() = ai.impo.appString(ai.impo.R.string.account_profile_session_couldnt_restore_your_account_please)
    private val signInRefused get() = ai.impo.appString(ai.impo.R.string.navigation_your_sign_in_could_not_be_restored)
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
                mode = value.mode ?: profile.mode,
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
        val rewindAudioChoices = mutableListOf<String>()
        var failRewindAudio = false
        var dropRewindAudio = false
        override suspend fun setRewindAudio(value: String): AccountProfile {
            if (failRewindAudio) throw IOException("offline")
            rewindAudioChoices += value
            if (!dropRewindAudio) profile = profile.copy(rewindAudio = value)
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

    @Test fun theRewindAudioChoiceIsUnsetUntilTheServerHoldsIt() = runTest {
        val api = Api().apply { profile = AccountProfile(true) }
        val session = AccountProfileSession("alice", Preferences(), api, { true })
        session.restore()
        assertNull("nobody chose yet", session.state.value.settings.rewindAudio)
        api.failRewindAudio = true
        assertEquals(REWIND_AUDIO_SAVE_FAILED, session.setRewindAudio(RewindAudio.KEEP))
        assertNull("a failed save leaves the choice unset", session.state.value.settings.rewindAudio)
        assertNull("the sheet shows the failure; the app-wide banner does not", session.state.value.error)
        assertFalse(session.state.value.busy)
        api.failRewindAudio = false
        api.dropRewindAudio = true
        assertEquals("a server that did not store the choice has not saved it", REWIND_AUDIO_NOT_SAVED, session.setRewindAudio(RewindAudio.KEEP))
        assertNull(session.state.value.settings.rewindAudio)
        api.dropRewindAudio = false
        assertNull(session.setRewindAudio(RewindAudio.KEEP))
        assertEquals(RewindAudio.KEEP, session.state.value.settings.rewindAudio)
        assertNull(session.setRewindAudio(RewindAudio.DELETE))
        assertEquals(RewindAudio.DELETE, session.state.value.settings.rewindAudio)
        assertEquals(listOf(RewindAudio.KEEP, RewindAudio.KEEP, RewindAudio.DELETE), api.rewindAudioChoices)
        assertTrue("the choice is never queued as a profile edit", api.patches.none { it != ProfileUpdate() })
        val nextLaunch = AccountProfileSession("alice", Preferences(), api, { true })
        nextLaunch.restore()
        assertEquals(RewindAudio.DELETE, nextLaunch.state.value.settings.rewindAudio)
        api.profile = AccountProfile(true, rewindAudio = "forever")
        val unknown = AccountProfileSession("carol", Preferences(), api, { true })
        unknown.restore()
        assertNull("an unknown value counts as no choice", unknown.state.value.settings.rewindAudio)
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
        assertEquals("Impo", session.state.value.settings.agentName)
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
        preferences.values["alice"] = ProfileCache(UserSettings(calendarEnabled = true, contactsEnabled = true))
        val api = Api().apply { profile = AccountProfile(true, "Alex", "Robin", 1) }
        val session = AccountProfileSession("alice", preferences, api, { true })
        session.restore()
        assertTrue(session.state.value.loaded)
        assertEquals(UserSettings("Alex", onboarded = true, calendarEnabled = true, contactsEnabled = true, familyChat = false), session.state.value.settings.withoutRegion())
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
        assertNull("a network failure is no error: the restore screen says Reconnecting…", freshInstall.state.value.error)
        assertTrue(freshInstall.state.value.offline)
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
        assertFalse(first.save(UserSettings("Alex", onboarded = true, healthEnabled = true)))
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

    @Test fun aGroupsEmptyRegionIsFilledOncePerDeviceValueAndNotOnEveryOpen() = runTest {
        val preferences = Preferences()
        val group = AccountProfile(true, languages = listOf("en-US"), localeAuto = false, timeZoneAuto = false)
        val api = Api().apply { matchDevice = false; profile = group; afterUpdate = { profile = group } }
        val fills = RegionFills()
        val shanghai = DeviceRegion(Locale.US, "en-US", "Asia/Shanghai")
        fun open(device: DeviceRegion = shanghai, run: RegionFills = fills) =
            AccountProfileSession("alice|chens", preferences, api, { true }, device = { device }, fills = run)
        open().restore()
        assertEquals(ProfileUpdate(locale = "en-US", timeZone = "Asia/Shanghai"), api.patches.single())
        repeat(3) { open().restore() }
        assertEquals("the server kept nothing, and the next opens still send it once", 1, api.patches.size)
        assertEquals(4, api.reads)
        open(shanghai.copy(timeZone = "Asia/Tokyo")).restore()
        assertEquals("a new device value is one new fill", ProfileUpdate(locale = "en-US", timeZone = "Asia/Tokyo"), api.patches.last())
        assertEquals(2, api.patches.size)
        api.afterUpdate = {}
        open(run = RegionFills()).restore()
        assertEquals("the next app run tries once more", 3, api.patches.size)
        open(run = RegionFills()).restore()
        assertEquals("a kept value is never sent again", 3, api.patches.size)
        assertNull(preferences.read("alice|chens").pending)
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
        assertTrue(session.state.value.offline)
        assertNull(session.state.value.error)
        assertTrue(api.patches.isEmpty())
    }

    @Test fun fullLengthRemoteNameSurvivesPreferenceEditsAndNewNamesUseServerLimit() = runTest {
        val preferences = Preferences()
        val name = "A".repeat(100)
        val api = Api().apply { profile = AccountProfile(true, displayName = name) }
        val session = AccountProfileSession("alice", preferences, api, { true })
        session.restore()
        assertTrue(session.save(session.state.value.settings.copy(recordingLocation = true)))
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

    @Test fun restoredAppearanceNeverOverridesTheBrandOrEntersTheOutbox() = runTest {
        val old = decodeProfileCache(null, """{"avatar":6,"configuredAgentName":"Old","calendarEnabled":true}""")
        assertTrue(old.settings.calendarEnabled)
        assertEquals("Impo", old.settings.agentName)
        val saved = decodeProfileCache("""{"settings":{"avatar":4,"configuredAgentName":"Old","onboarded":true},"pending":{"avatarIndex":6,"assistantName":"Old","displayName":"Alex"}}""", null)
        assertEquals(ProfileUpdate(displayName = "Alex"), saved.pending)
        for (space in listOf("alice", "alice|group")) {
            val api = Api().apply { profile = AccountProfile(true, assistantName = "Old", avatarIndex = 6) }
            val preferences = Preferences().apply { values[space] = saved }
            val session = AccountProfileSession(space, preferences, api, { true })
            session.restore()
            assertEquals("Impo", session.state.value.settings.agentName)
            assertEquals("Alex", api.profile.displayName)
            assertTrue(api.patches.all { patch ->
                val text = ProtocolJson.encodeToString(patch)
                !text.contains("assistantName") && !text.contains("avatarIndex")
            })
        }
    }

    @Test fun developmentUsesRealProfileRoutesAndCanStillOpenOlderLocalBackend() = runTest {
        val api = Api().apply { profile = AccountProfile(true, assistantName = "Fixture account") }
        val session = AccountProfileSession("development", Preferences(), api, { true }, development = true)
        session.restore()
        assertEquals(1, api.reads)
        assertEquals("impo", session.state.value.settings.assistantName)
        assertTrue(session.save(session.state.value.settings.copy(displayName = "Edited")))
        assertEquals("Edited", api.patches.single().displayName)
        for (failure in listOf(IOException("503"), ApiException(503, "unavailable", "Unavailable", retryable = true), ApiException(500, "internal_error", "x"))) {
            val unavailable = AccountProfileSession("old-server", Preferences(), Api().apply { readFailure = failure }, { true }, development = true)
            unavailable.restore()
            assertTrue("a development build still opens its local profile ($failure)", unavailable.state.value.loaded)
            assertNull("an unreachable server is no error: Reconnecting… shows ($failure)", unavailable.state.value.error)
            assertTrue(unavailable.state.value.offline)
            assertFalse(unavailable.state.value.refused)
            assertFalse(unavailable.state.value.busy)
        }
        val refused = AccountProfileSession("old-server", Preferences(), Api().apply { readFailure = ApiException(401, "unauthorized", "x") }, { true }, development = true)
        refused.restore()
        assertTrue(refused.state.value.refused)
        assertEquals("a refusal still shows Restore your account", signInRefused, refused.state.value.error)
        assertFalse(refused.state.value.offline)
        assertFalse(AppState(profileLoaded = refused.state.value.loaded, nameRequired = false, profileRefused = true).accountReady)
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
        assertTrue(session.save(baseline.copy(contactsEnabled = false, recordingLocation = false, calendarEnabled = true), baseline))
        assertFalse(session.state.value.settings.contactsEnabled)
        assertFalse(session.state.value.settings.recordingLocation)
        assertTrue(session.state.value.settings.calendarEnabled)
        assertEquals("Wren", preferences.read("alice").pending?.displayName)
        release.complete(Unit)
        assertTrue(profileSave.await())
        assertFalse(preferences.read("alice").settings.contactsEnabled)
        assertFalse(session.state.value.settings.recordingLocation)
        assertTrue(session.state.value.settings.calendarEnabled)
    }

    @Test fun localPrivacyPolicyChangesPublishBeforeSlowRemoteProfileAcknowledgment() = runTest {
        val preferences = Preferences()
        preferences.values["alice"] = ProfileCache(UserSettings(onboarded = true, recordingLocation = true))
        val release = CompletableDeferred<Unit>()
        val api = Api().apply { profile = AccountProfile(true); afterUpdate = { release.await() } }
        val session = AccountProfileSession("alice", preferences, api, { true })
        val observed = mutableListOf<Pair<Boolean, Boolean>>()
        val collector = backgroundScope.launch { session.state.filter { it.localLoaded }.map { it.settings.calendarEnabled to it.settings.recordingLocation }.distinctUntilChanged().collect { observed += it } }
        runCurrent()
        assertTrue(observed.isEmpty()) // Placeholder defaults never change native policies.
        session.restore()
        runCurrent()
        val saving = async { session.save(session.state.value.settings.copy(displayName = "Wren", calendarEnabled = true, recordingLocation = false)) }
        runCurrent()
        assertFalse(saving.isCompleted)
        assertEquals(true to false, observed.last())
        assertTrue(preferences.read("alice").settings.calendarEnabled)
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

    @Test fun linksClearedOnAnotherDeviceAreClearedHereButAWaitingEditStays() = runTest {
        val preferences = Preferences()
        val api = Api().apply { profile = AccountProfile(true, links = ProfileLinks(github = "octocat", phone = "+14155552671"), linksPrompted = true) }
        val session = AccountProfileSession("alice", preferences, api, { true })
        session.restore()
        assertEquals("octocat", session.state.value.settings.links.github)
        api.profile = api.profile.copy(links = ProfileLinks())
        session.restore()
        assertTrue(session.state.value.settings.links.isEmpty)
        assertTrue(preferences.read("alice").settings.links.isEmpty)

        api.beforeUpdate = { if (it.links != null) throw IOException("offline") }
        assertFalse(session.saveLinks(ProfileLinks(x = "octo")))
        assertTrue(session.saveLocation(null))
        assertEquals(ProfileLinks(x = "octo"), session.state.value.settings.links)
        assertEquals(ProfileLinks(x = "octo"), preferences.read("alice").pending?.links)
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
    @Test fun chineseRestoreDropsAQueuedChoiceButKeepsTheMode() = runTest {
        ai.impo.AppLocale.catalog = ai.impo.TestAppCatalog(Locale.forLanguageTag("zh-TW"))
        val prefs = Preferences()
        prefs.values["alice"] = ProfileCache(UserSettings(), pending = powerModelUpdate("kimi-k3.1-pro", activatePower = true))
        val api = Api().apply { profile = AccountProfile(true, mode = "Balanced", plan = AccountPlan("pro")) }
        val session = AccountProfileSession("alice", prefs, api, { true })
        session.restore()
        assertEquals(ProfileUpdate(mode = "Power"), api.patches.first())
        assertEquals("Power", session.state.value.settings.mode)
        assertNull(session.state.value.settings.model)
        assertNull(prefs.read("alice").pending)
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

    @Test fun refusedPowerOpensTheOfferInsteadOfAnError() = runTest {
        for (code in listOf("boost_required", "subscription_required")) {
            val api = Api().apply { profile = AccountProfile(true, mode = "Balanced", plan = AccountPlan("pro")) }
            val session = AccountProfileSession("alice", Preferences(), api, { true })
            session.restore()
            val refused = async(start = CoroutineStart.UNDISPATCHED) { session.powerRefused.first() }
            api.beforeUpdate = { throw ApiException(402, code, "Pro required") }
            assertFalse(session.save(session.state.value.settings.copy(mode = "Power")))
            runCurrent()
            assertTrue(code, refused.isCompleted)
            assertNull(code, session.state.value.error)
            assertEquals("Balanced", session.state.value.settings.mode)
        }
        val api = Api().apply { profile = AccountProfile(true, mode = "Balanced", plan = AccountPlan("pro")) }
        val session = AccountProfileSession("alice", Preferences(), api, { true })
        session.restore()
        val refused = async(start = CoroutineStart.UNDISPATCHED) { session.powerRefused.first() }
        api.beforeUpdate = { throw ApiException(400, "invalid_request", "No") }
        assertFalse(session.save(session.state.value.settings.copy(mode = "Power")))
        runCurrent()
        assertFalse(refused.isCompleted)
        assertNotNull(session.state.value.error)
        refused.cancel()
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
        val api = Api().apply { profile = AccountProfile(true, mode = "Balanced", assistantName = "Old", avatarIndex = 6, languages = listOf("en-US"), plan = AccountPlan("pro")) }
        val session = AccountProfileSession("alice", prefs, api, { true })
        session.restore()
        api.beforeUpdate = {
            assertTrue(session.state.value.busy)
            assertEquals("Balanced", session.state.value.settings.mode)
            assertEquals("impo", session.state.value.settings.assistantName)
            throw ApiException(400, "invalid_request", "Choice refused")
        }
        assertFalse(session.save(session.state.value.settings.copy(mode = "Power")))
        assertEquals("Balanced", session.state.value.settings.mode)
        assertEquals("impo", session.state.value.settings.assistantName)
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

    @Test fun anOfflineColdStartOpensFromTheKeptNameAnswerOfThatAccountOnly() = runTest {
        val preferences = Preferences()
        val api = Api().apply { profile = AccountProfile(true, "Alex") }
        AccountProfileSession("alice", preferences, api, { true }).restore()
        assertEquals("the server's answer is kept with the cached profile", false, preferences.read("alice").nameRequired)

        api.readFailure = IOException("offline")
        val offline = AccountProfileSession("alice", preferences, api, { true })
        offline.restore()
        assertTrue(offline.state.value.loaded)
        assertEquals(false, offline.state.value.nameRequired)
        assertNull("no restore error while the kept answer opens the app", offline.state.value.error)
        assertFalse(offline.state.value.refused)
        assertFalse("a kept answer is not this launch's answer", offline.state.value.answered)
        assertTrue("offline with a kept answer: the app", AppState(profileLoaded = true, nameRequired = offline.state.value.nameRequired).accountReady)

        val other = AccountProfileSession("bob", preferences, api, { true })
        other.restore()
        assertNull("another account has no kept answer", other.state.value.nameRequired)
        assertNull(other.state.value.error)
        assertTrue("offline without a kept answer: the restore screen, reconnecting", other.state.value.offline)
        assertFalse("offline without a kept answer: the restore screen", AppState(profileLoaded = false, nameRequired = other.state.value.nameRequired).accountReady)
        assertNull("a cache from before the kept answer has none", decodeProfileCache("""{"settings":{"onboarded":true}}""", null).nameRequired)
    }

    @Test fun aRefusedSessionShowsTheRestoreScreenEvenWithAKeptAnswer() = runTest {
        val preferences = Preferences().apply { values["alice"] = ProfileCache(UserSettings(onboarded = true), nameRequired = false) }
        val api = Api().apply { readFailure = ApiException(401, "unauthorized", "Your session ended. Please sign in again.") }
        val session = AccountProfileSession("alice", preferences, api, { true })
        session.restore()
        assertTrue(session.state.value.refused)
        assertEquals("the iOS refusal message", signInRefused, session.state.value.error)
        assertFalse("a refusal is not reconnecting", session.state.value.offline)
        assertFalse("online refusal: the restore screen", AppState(profileLoaded = true, nameRequired = false, profileRefused = true).accountReady)
        api.readFailure = IOException("offline")
        session.restore()
        assertTrue("a refusal holds until the server answers", session.state.value.refused)
        assertNotNull(session.state.value.error)
        api.readFailure = null
        api.profile = AccountProfile(true, "Alex")
        session.restore()
        assertFalse(session.state.value.refused)
        assertNull(session.state.value.error)
    }

    @Test fun aLaterAnswerThatRequiresANameReplacesTheKeptOne() = runTest {
        val preferences = Preferences().apply { values["alice"] = ProfileCache(UserSettings(onboarded = true, displayName = "Alex"), nameRequired = false) }
        val api = Api().apply { readFailure = IOException("offline"); profile = AccountProfile(true) }
        val session = AccountProfileSession("alice", preferences, api, { true })
        session.restore()
        assertEquals(false, session.state.value.nameRequired)
        api.readFailure = null
        session.restore()
        assertEquals("back online, the server asks for a name", true, session.state.value.nameRequired)
        assertEquals(true, preferences.read("alice").nameRequired)
        val online = AppState(profileLoaded = true, nameRequired = session.state.value.nameRequired)
        assertTrue("the app gate passes and the name prompt shows", online.accountReady && online.nameRequired == true)
        session.saveRequiredName("Alex")
        assertEquals(false, session.state.value.nameRequired)
        assertEquals(false, preferences.read("alice").nameRequired)
    }

    @Test fun aProfileKeptByAnOlderBuildOpensTheAppOfflineAndReconnects() = runTest {
        val preferences = Preferences().apply { values["alice"] = ProfileCache(UserSettings(onboarded = true, displayName = "Alex")) }
        val api = Api().apply { readFailure = IOException("offline"); profile = AccountProfile(true, "Alex") }
        val session = AccountProfileSession("alice", preferences, api, { true })
        session.restore()
        assertEquals("a set-up profile with a name stands in for the server's answer", false, session.state.value.nameRequired)
        assertNull(session.state.value.error)
        assertTrue("Reconnecting… shows over the kept app", session.state.value.offline)
        assertTrue(AppState(profileLoaded = session.state.value.loaded, nameRequired = session.state.value.nameRequired).accountReady)
        session.saveRegion(ProfileUpdate(languages = listOf("en-US")))
        assertTrue("a local edit while offline keeps the notice", session.state.value.offline)
        api.readFailure = null
        session.restore()
        assertFalse("the next answer ends reconnecting", session.state.value.offline)
        assertTrue(session.state.value.answered)
        assertEquals(false, preferences.read("alice").nameRequired)
    }

    @Test fun keptNameAnswerComesOnlyFromASetUpProfile() {
        assertEquals(true, keptNameAnswer(UserSettings(onboarded = true, displayName = " ")))
        assertEquals(false, keptNameAnswer(UserSettings(onboarded = true, displayName = "Alex")))
        assertNull("not set up on this device: no kept app", keptNameAnswer(UserSettings(onboarded = false, displayName = "Alex")))
    }

    @Test fun onlyAnEndedSessionOrADefiniteAnswerToTheReadIsARefusal() {
        assertTrue(restoreOffline(IOException("offline")))
        assertTrue(restoreOffline(ApiException(503, "session_token_unavailable", "x", retryable = true)))
        assertTrue(restoreOffline(ApiException(500, "internal_error", "x")))
        assertTrue(restoreOffline(ApiException(429, "rate_limited", "x")))
        assertFalse(restoreOffline(ApiException(401, "unauthorized", "x")))
        for (kept in listOf(false, true)) {
            assertTrue(sessionRefused(ApiException(401, "unauthorized", "x"), reading = false, kept = kept))
            assertTrue(sessionRefused(ApiException(401, "unauthorized", "x"), reading = true, kept = kept))
            assertTrue("a deleted account is gone, as on iOS", sessionRefused(ApiException(410, "account_deleted", "x"), reading = true, kept = kept))
            assertFalse("a refused pending edit is not a refused session", sessionRefused(ApiException(402, "subscription_required", "x"), reading = false, kept = kept))
            assertFalse("a Family that went falls back to Personal elsewhere", sessionRefused(ApiException(403, "owner_unavailable", "x"), reading = true, kept = kept))
            assertFalse(sessionRefused(IOException("offline"), reading = true, kept = kept))
            assertFalse(sessionRefused(ApiException(503, "unavailable", "x", retryable = true), reading = true, kept = kept))
        }
        for (failure in listOf(ApiException(400, "invalid_request", "x"), ApiException(403, "forbidden", "x"), ApiException(404, "not_found", "x"))) {
            assertTrue("nothing kept: the restore screen (${failure.statusCode})", sessionRefused(failure, reading = true, kept = false))
            assertFalse("a kept account stays (${failure.statusCode})", sessionRefused(failure, reading = true, kept = true))
        }
    }

    private fun ready(state: AccountProfileState) =
        AppState(profileLoaded = state.loaded, nameRequired = state.nameRequired, profileRefused = state.refused).accountReady

    @Test fun aBackgroundReadThatFailsNeverTakesAReadyAccountAway() = runTest {
        val failures = listOf(
            ApiException(400, "invalid_request", "Invalid request") to false, ApiException(403, "forbidden", "Not allowed") to false,
            ApiException(404, "not_found", "Not found") to false, ApiException(500, "internal_error", "x") to true,
            ApiException(503, "unavailable", "x", retryable = true) to true, java.net.SocketTimeoutException("timeout") to true, IOException("offline") to true)
        for ((failure, reconnecting) in failures) {
            val api = Api().apply { profile = AccountProfile(true, "Alex") }
            val session = AccountProfileSession("alice", Preferences(), api, { true })
            session.restore()
            assertTrue(ready(session.state.value))

            api.readFailure = failure
            session.restore()
            val left = session.state.value
            assertTrue("the account stays ($failure)", ready(left))
            assertFalse("only the sign-in can be refused ($failure)", left.refused)
            assertEquals("the kept profile shows ($failure)", "Alex", left.settings.displayName)
            assertTrue("this launch's answer stays ($failure)", left.answered)
            assertEquals("Reconnecting… only for a server that did not answer ($failure)", reconnecting, left.offline)
            assertEquals("pages that load the profile can show why ($failure)", !reconnecting, left.error != null)
            assertFalse(left.reading)

            api.readFailure = null
            session.restore()
            assertTrue(ready(session.state.value))
            assertNull("the next read clears it ($failure)", session.state.value.error)
            assertFalse(session.state.value.offline)
        }
    }

    @Test fun aKeptAccountOpensWhenTheFirstReadOfALaunchFailsForAnotherReasonThanTheSignIn() = runTest {
        for (failure in listOf(ApiException(400, "invalid_request", "Invalid request"), ApiException(404, "not_found", "Not found"))) {
            val preferences = Preferences().apply { values["alice"] = ProfileCache(UserSettings(onboarded = true, displayName = "Alex"), nameRequired = false) }
            val session = AccountProfileSession("alice", preferences, Api().apply { readFailure = failure }, { true })
            session.restore()
            assertFalse(session.state.value.refused)
            assertTrue("the kept app opens ($failure)", ready(session.state.value))
            assertFalse("a failed read is not this launch's answer", session.state.value.answered)
        }
    }

    @Test fun onlyAnEndedSignInOrADeletedAccountTakesAReadyAccountAway() = runTest {
        val gone = listOf(ApiException(401, "unauthorized", "Your session ended. Please sign in again."), ApiException(410, "account_deleted", "This account has been deleted."))
        for (failure in gone) {
            val api = Api().apply { profile = AccountProfile(true, "Alex") }
            val session = AccountProfileSession("alice", Preferences(), api, { true })
            session.restore()
            assertTrue(ready(session.state.value))
            api.readFailure = failure
            session.restore()
            assertTrue(session.state.value.refused)
            assertEquals(signInRefused, session.state.value.error)
            assertFalse("Restore your account ($failure)", ready(session.state.value))
        }
    }

    @Test fun theFirstRestoreWithNothingKeptKeepsItsFailureScreen() = runTest {
        val session = AccountProfileSession("alice", Preferences(), Api().apply { readFailure = ApiException(400, "invalid_request", "Invalid request") }, { true })
        session.restore()
        assertTrue(session.state.value.refused)
        assertEquals(signInRefused, session.state.value.error)
        assertFalse(ready(session.state.value))
    }

    @Test fun aBackgroundReadKeepsAnAccountThatIsNotSetUpYet() = runTest {
        val held = CompletableDeferred<Unit>()
        val api = Api()
        val session = AccountProfileSession("alice", Preferences(), api, { true })
        session.restore()
        assertFalse(session.state.value.settings.onboarded)
        assertTrue("the first answer lets the person in", ready(session.state.value))

        api.afterGet = { held.await() }
        val reading = launch { session.restore() }
        runCurrent()
        assertTrue(session.state.value.reading)
        assertTrue("the screen stays while the profile is read again", ready(session.state.value))
        held.complete(Unit); reading.join()
        api.afterGet = {}

        for (failure in listOf(ApiException(400, "invalid_request", "Invalid request"), ApiException(500, "internal_error", "x"), java.net.SocketTimeoutException("timeout"))) {
            api.readFailure = failure
            session.restore()
            assertTrue("the screen stays ($failure)", ready(session.state.value))
            assertFalse(session.state.value.refused)
        }
    }
    @Test fun aBackgroundReadIsTrackedApartFromSaving() = runTest {
        val held = CompletableDeferred<Unit>()
        val api = Api().apply { profile = AccountProfile(true, mode = "Balanced", plan = AccountPlan("pro")); afterGet = { held.await() } }
        val session = AccountProfileSession("alice", Preferences().apply { values["alice"] = ProfileCache(UserSettings(onboarded = true, displayName = "Alice")) }, api, { true })
        val reading = launch { session.restore() }
        runCurrent()
        assertTrue(session.state.value.reading)
        assertFalse("settings stay usable and show no Saving… while the profile is read", session.state.value.busy)
        assertEquals("the kept values show during the read", "Alice", session.state.value.settings.displayName)
        held.complete(Unit); reading.join()
        assertFalse(session.state.value.reading)
        assertFalse(session.state.value.busy)
        api.afterGet = {}
        api.beforeUpdate = {
            assertTrue("a save is busy", session.state.value.busy)
            assertFalse(session.state.value.reading)
        }
        assertTrue(session.save(session.state.value.settings.copy(mode = "Power")))
        assertFalse(session.state.value.busy)
        assertTrue("retry waits while either runs", AppState(busy = setOf("profileRead")).profileWorking)
        assertTrue(AppState(busy = setOf("profile")).profileWorking)
        assertFalse(AppState().profileWorking)
    }
    @Test fun aMembersGroupSettingsSaveKeepsTheServerValueAndShowsTheServerText() = runTest {
        val refusal = "Only the group owner, Sam, can change Impo's settings in this group."
        val preferences = Preferences().apply { values["alice|chens"] = ProfileCache(UserSettings(displayName = "Alice", onboarded = true, customInstructions = "Be brief.")) }
        val api = Api().apply { profile = AccountProfile(true, avatarIndex = 2, mode = "Balanced", customInstructions = "Be brief.") }
        val session = AccountProfileSession("alice|chens", preferences, api, { true })
        session.restore()
        api.beforeUpdate = { throw ApiException(403, "family_owner_only", refusal) }

        assertFalse("the editor stays open: no Saved and no onSaved", session.saveRegion(ProfileUpdate(customInstructions = "Write long answers.")))
        assertEquals(refusal, session.state.value.error)
        assertEquals("the last server value shows again", "Be brief.", session.state.value.settings.customInstructions)
        assertEquals("Be brief.", preferences.read("alice|chens").settings.customInstructions)
        assertNull("nothing refused waits to be sent again", preferences.read("alice|chens").pending)
        assertFalse("Saving… clears", session.state.value.busy)

        assertFalse(session.save(session.state.value.settings.copy(mode = "Power")))
        assertEquals(refusal, session.state.value.error)
        assertEquals("Balanced", session.state.value.settings.mode)
        assertNull(preferences.read("alice|chens").pending)

        assertFalse(session.saveRegion(ProfileUpdate(languages = listOf("ja-JP"))))
        assertFalse(session.saveModel("anthropic/claude-opus-5-5"))
        assertEquals(refusal, session.state.value.error)
        assertNull(preferences.read("alice|chens").pending)
        assertFalse(session.state.value.busy)
        assertTrue("every refusal came before the request was recorded", api.patches.isEmpty())

        api.beforeUpdate = {}
        session.restore()
        assertTrue("the next open sends none of the refused values", api.patches.isEmpty())
        assertNull(session.state.value.error)
        assertEquals("Be brief.", session.state.value.settings.customInstructions)
    }

    @Test fun aRefusalWithoutServerTextUsesTheExistingText() = runTest {
        val api = Api().apply { profile = AccountProfile(true, customInstructions = "Be brief.") }
        val session = AccountProfileSession("alice|chens", Preferences(), api, { true })
        session.restore()
        api.beforeUpdate = { throw ApiException(403, "family_owner_only", "", serverMessage = " ") }
        assertFalse(session.saveRegion(ProfileUpdate(customInstructions = "Other")))
        assertEquals(ai.impo.appString(ai.impo.R.string.account_profile_session_your_changes_are_saved_on), session.state.value.error)
        assertEquals("Be brief.", session.state.value.settings.customInstructions)
    }

    @Test fun aMembersAutomaticRegionFillIsRefusedQuietly() = runTest {
        val group = AccountProfile(true, languages = listOf("en-US"), localeAuto = false, timeZoneAuto = false)
        val api = Api().apply { matchDevice = false; profile = group
            beforeUpdate = { throw ApiException(403, "family_owner_only", "Only the group owner, Sam, can change Impo's settings in this group.") } }
        val preferences = Preferences()
        val session = AccountProfileSession("alice|chens", preferences, api, { true }, device = { DeviceRegion(Locale.US, "en-US", "Asia/Shanghai") })
        session.restore()
        assertNull("the person changed nothing, so no refusal shows", session.state.value.error)
        assertTrue(session.state.value.loaded)
        assertFalse(session.state.value.busy)
        assertFalse(session.state.value.reading)
        assertNull(preferences.read("alice|chens").pending)
        assertTrue(api.patches.isEmpty())
        assertTrue(groupSettingsRefused(ApiException(403, "family_owner_only", "x")))
        assertFalse("another 403 is not this refusal", groupSettingsRefused(ApiException(403, "author_only", "x")))
    }
}
