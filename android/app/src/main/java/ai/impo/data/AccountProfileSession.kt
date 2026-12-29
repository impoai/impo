package ai.impo.data

import ai.impo.userText
import ai.impo.appString
import ai.impo.R
import ai.impo.client.AccountChangedException
import ai.impo.client.AccountProfile
import ai.impo.client.ApiException
import ai.impo.client.ImpoClient
import ai.impo.client.ProfileUpdate
import ai.impo.client.ProfileLinks
import ai.impo.client.BriefLocation
import ai.impo.client.DeviceRegion
import ai.impo.client.RegionFills
import ai.impo.client.displayNameRequired
import ai.impo.client.requiredDisplayName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal interface ProfileApi {
    suspend fun get(): AccountProfile
    suspend fun update(value: ProfileUpdate): AccountProfile
    suspend fun updateLocation(location: BriefLocation?): AccountProfile
    suspend fun setAiConsent(allow: Boolean): AccountProfile
    suspend fun setPhotoConsent(allow: Boolean): AccountProfile
    suspend fun setSpeechInput(value: String): AccountProfile
    suspend fun setRewindAudio(value: String): AccountProfile
}
internal class HttpProfileApi(private val client: ImpoClient) : ProfileApi {
    override suspend fun get() = client.profile()
    override suspend fun update(value: ProfileUpdate) = client.updateProfile(value)
    override suspend fun updateLocation(location: BriefLocation?) = client.updateProfileLocation(location)
    override suspend fun setAiConsent(allow: Boolean) = client.setAiConsent(allow)
    override suspend fun setPhotoConsent(allow: Boolean) = client.setPhotoConsent(allow)
    override suspend fun setSpeechInput(value: String) = client.setSpeechInput(value)
    override suspend fun setRewindAudio(value: String) = client.setRewindAudio(value)
}
internal val SPEECH_INPUT_SAVE_FAILED get() = appString(R.string.account_profile_session_couldnt_save_your_choice_check)
internal val SPEECH_INPUT_NOT_SAVED get() = appString(R.string.account_profile_session_your_choice_wasnt_saved_please)
internal val REWIND_AUDIO_SAVE_FAILED get() = appString(R.string.account_profile_session_couldnt_save_your_choice_check)
internal val REWIND_AUDIO_NOT_SAVED get() = appString(R.string.account_profile_session_your_choice_wasnt_saved_please)
internal data class AccountProfileState(
    val settings: UserSettings = UserSettings(), val loaded: Boolean = false,
    val busy: Boolean = false, val error: String? = null, val localLoaded: Boolean = false, val answered: Boolean = false,
    val nameRequired: Boolean? = null, val refused: Boolean = false, val offline: Boolean = false, val reading: Boolean = false,
)

/** Durable local edits belong to one account; every completion also belongs to one login. */
internal class AccountProfileSession(
    private val accountId: String,
    private val preferences: ProfilePreferences,
    private val api: ProfileApi,
    private val isCurrent: () -> Boolean,
    private val fallbackName: String = "",
    private val development: Boolean = false,
    private val device: () -> DeviceRegion = { DeviceRegion.current() },
    private val fills: RegionFills = RegionFills(),
) {
    private val lock = Mutex()
    private val mutable = MutableStateFlow(AccountProfileState())
    val state = mutable.asStateFlow()
    private var refusal = false
    private var unreachable = false
    private val powerRefusals = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val powerRefused: kotlinx.coroutines.flow.SharedFlow<Unit> = powerRefusals
    private fun refusedPower(failure: Exception): Boolean =
        (failure as? ApiException)?.takeIf { it.statusCode == 402 && it.code in setOf("boost_required", "subscription_required") }
            ?.let { powerRefusals.tryEmit(Unit) } == true
    private val serverAccount = MutableStateFlow<String?>(null)
    /** The server's account ID (profile `accountId`, not the Clerk user ID); null until a profile load returns it. */
    val serverAccountId = serverAccount.asStateFlow()

    suspend fun restore() = lock.withLock {
        checkCurrent()
        publish(mutable.value.copy(reading = true, error = null))
        var kept: Boolean? = null
        var reading = false
        try {
            val cached = preferences.read(accountId)
            checkCurrent()
            kept = cached.nameRequired ?: keptNameAnswer(cached.settings)
            publish(AccountProfileState(cached.settings, cached.settings.onboarded || development || mutable.value.loaded, reading = true, localLoaded = true, nameRequired = kept))
            synchronize(cached)
            reading = true
            val remote = api.get()
            reading = false
            checkCurrent()
            remote.accountId?.takeIf { it.isNotBlank() }?.let { serverAccount.value = it }
            val required = displayNameRequired(remote)
            val updated = updateCache { it.copy(settings = merge(it, remote), nameRequired = required) }
            refusal = false
            unreachable = false
            publish(AccountProfileState(updated.settings, loaded = true, reading = true, localLoaded = true, answered = true, nameRequired = required))
            // Every successful load brings unset or automatic language and region in line with this device, in one PATCH.
            fills.take(accountId, device().sync(remote))?.let { fill ->
                try { queue(fill) } catch (refused: ApiException) { if (!groupSettingsRefused(refused)) throw refused }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (failure: Exception) {
            if (sessionRefused(failure, reading, kept = mutable.value.nameRequired != null)) refusal = true
            unreachable = !refusal && restoreOffline(failure)
            if (unreachable) publish(mutable.value)
            else publish(mutable.value.copy(error = if (refusal) appString(R.string.navigation_your_sign_in_could_not_be_restored)
                else failure.userText(appString(R.string.account_profile_session_couldnt_restore_your_account_please))))
        }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false, reading = false)) }
    }

    suspend fun applyPlan(plan: ai.impo.client.AccountPlan) = lock.withLock {
        checkCurrent()
        val updated = updateCache { cached -> cached.copy(settings = cached.settings.withPlan(plan)) }
        publish(mutable.value.copy(settings = updated.settings))
    }

    private fun UserSettings.withPlan(plan: ai.impo.client.AccountPlan) = copy(
        planPro = plan.isPro, planExpiresAt = plan.expiresAt, planWillRenew = plan.willRenew == true,
        planStore = plan.store, planSince = plan.since, planEnvironment = plan.environment, planOtherStores = plan.otherStores,
        mode = if (!plan.isPro && mode == "Power") "Balanced" else mode,
    )

    suspend fun save(value: UserSettings, baseline: UserSettings = mutable.value.settings): Boolean {
        // Native consent and upload policies are local. A profile request must
        // never delay applying a newer policy, particularly a revocation.
        val policyChanged = value.recordingLocation != baseline.recordingLocation ||
            value.calendarEnabled != baseline.calendarEnabled || value.healthEnabled != baseline.healthEnabled || value.contactsEnabled != baseline.contactsEnabled
        val profileChanged = value.displayName != baseline.displayName ||
            value.mode != baseline.mode || (value.onboarded && !baseline.onboarded)
        if (policyChanged && !profileChanged) {
            checkCurrent()
            return try {
                val cached = updateCache { previous -> previous.copy(settings = previous.settings.withPolicies(value, baseline)) }
                publish(mutable.value.copy(settings = cached.settings, localLoaded = true))
                true
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (failure: Exception) { publish(mutable.value.copy(error = failure.userText(appString(R.string.account_profile_session_couldnt_save_your_preferences)))); false }
        }
        return lock.withLock {
        checkCurrent()
        publish(mutable.value.copy(busy = true, error = null))
        try {
            val cached = updateCache { previous ->
                // A queued checkbox edit must not undo an earlier name edit
                // just because both UI events were drawn from the same snapshot.
                val changed = previous.settings.copy(
                    displayName = value.displayName.takeIf { it != baseline.displayName } ?: previous.settings.displayName,
                    mode = value.mode.takeIf { it != baseline.mode } ?: previous.settings.mode,
                    onboarded = previous.settings.onboarded || value.onboarded,
                ).withPolicies(value, baseline)
                val next = changed.copy(
                    displayName = changed.displayName.trim().take(100),
                )
                val completing = next.onboarded && !previous.settings.onboarded
                val patch = ProfileUpdate(
                    mode = next.mode.takeIf { it != previous.settings.mode } ?: previous.pending?.mode,
                    onboarded = true.takeIf { completing || previous.pending?.onboarded == true },
                    // The name is on the account (contracts/client-protocol.md, PATCH /profile displayName).
                    displayName = next.displayName.takeIf { (completing && it.isNotEmpty()) || it != previous.settings.displayName } ?: previous.pending?.displayName,
                ).let { (previous.pending ?: ProfileUpdate()) + it }.takeUnless { it.isEmpty }
                ProfileCache(next.copy(mode = previous.settings.mode), patch)
            }
            // Local persistence precedes HTTP, including onboarding completion.
            publish(AccountProfileState(cached.settings, loaded = true, busy = true, localLoaded = true))
            synchronize(cached)
            true
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (failure: Exception) { if (!refusedPower(failure)) publish(mutable.value.copy(error = failure.userText(appString(R.string.account_profile_session_your_changes_are_saved_on)))); false }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false)) }
        }
    }

    /** Persist the intent for retry, but move the selected mark only after the server acknowledges it. */
    suspend fun saveModel(model: String?, activatePower: Boolean = false): Boolean = lock.withLock {
        checkCurrent()
        publish(mutable.value.copy(busy = true, error = null))
        try { queue(ai.impo.client.powerModelUpdate(model, activatePower)); true }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { if (!refusedPower(failure)) publish(mutable.value.copy(error = failure.userText(appString(R.string.account_profile_session_your_model_choice_will_retry)))); false }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false)) }
    }

    /** Language and region edits: saved locally and queued before the PATCH, like every profile edit. */
    suspend fun saveRegion(update: ProfileUpdate): Boolean = lock.withLock {
        checkCurrent()
        publish(mutable.value.copy(busy = true, error = null))
        try { queue(update); true }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { publish(mutable.value.copy(error = failure.userText(appString(R.string.account_profile_session_your_changes_are_saved_on)))); false }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false)) }
    }

    private suspend fun queue(update: ProfileUpdate) {
        var shown: UserSettings? = null
        val cached = updateCache { shown = it.settings; it.copy(settings = it.settings.applying(update), pending = (it.pending ?: ProfileUpdate()) + update) }
        publish(AccountProfileState(cached.settings, loaded = true, busy = true, localLoaded = true))
        try { synchronize(cached) }
        catch (refused: ApiException) {
            val before = shown
            if (groupSettingsRefused(refused) && before != null && update.customInstructions != null) {
                val restored = updateCache { it.copy(settings = it.settings.copy(customInstructions = before.customInstructions)) }
                publish(mutable.value.copy(settings = restored.settings))
            }
            throw refused
        }
    }

    /**
     * Profile links (contracts/client-protocol.md, Profile links and research): saved locally and queued like
     * every edit. Saving links answers the links prompt; `finishOnboarding` completes onboarding with them.
     */
    suspend fun saveLinks(links: ProfileLinks, finishOnboarding: Boolean = false, name: String? = null): Boolean = lock.withLock {
        checkCurrent()
        publish(mutable.value.copy(busy = true, error = null))
        // The name travels in the same request: research reads it when the links are saved, and phone sign-ups have no other name.
        val displayName = name?.trim()?.take(100)?.takeIf { it.isNotEmpty() && it != mutable.value.settings.displayName.trim() }
        try { queue(ProfileUpdate(links = links, linksPrompted = true, onboarded = true.takeIf { finishOnboarding }, displayName = displayName)); true }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { publish(mutable.value.copy(error = failure.userText(appString(R.string.account_profile_session_your_changes_are_saved_on)))); false }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false)) }
    }
    /**
     * The city the agent uses for local context (`PATCH /profile {location}`); null removes it. Sent at once
     * rather than queued, because a removal must travel as an explicit null.
     */
    suspend fun saveLocation(location: BriefLocation?): Boolean = lock.withLock {
        checkCurrent()
        publish(mutable.value.copy(busy = true, error = null))
        try {
            val remote = api.updateLocation(location)
            checkCurrent()
            val updated = updateCache { it.copy(settings = merge(it, remote)) }
            publish(mutable.value.copy(settings = updated.settings))
            true
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (failure: Exception) { publish(mutable.value.copy(error = failure.userText(appString(R.string.account_profile_session_your_city_couldnt_be_saved)))); false }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false)) }
    }
    suspend fun saveRequiredName(input: String) = lock.withLock {
        checkCurrent()
        val name = requireNotNull(requiredDisplayName(input))
        val remote = api.update(ProfileUpdate(displayName = name))
        checkCurrent()
        check(remote.displayName?.trim() == name) { appString(R.string.account_profile_session_your_name_wasnt_saved_please) }
        val updated = updateCache { cached ->
            cached.copy(settings = merge(cached, remote),
                pending = cached.pending?.copy(displayName = null)?.takeUnless { it.isEmpty })
        }
        updateCache { it.copy(nameRequired = false) }
        publish(mutable.value.copy(settings = updated.settings, nameRequired = false))
    }

    suspend fun completeOnboarding(allowAI: Boolean?): Boolean = lock.withLock {
        checkCurrent()
        publish(mutable.value.copy(busy = true, error = null))
        try {
            val remote = api.update(ProfileUpdate(aiConsent = allowAI, onboarded = true, linksPrompted = true))
            checkCurrent()
            check(remote.onboarded && remote.aiConsent != false)
            val updated = updateCache { it.copy(settings = merge(it, remote).copy(linksPrompted = true)) }
            publish(mutable.value.copy(settings = updated.settings))
            true
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { publish(mutable.value.copy(error = appString(R.string.account_profile_session_couldnt_open_your_chat_check))); false }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false)) }
    }

    /**
     * Allow or withdraw AI processing (contracts/client-protocol.md, AI data consent). Sent at once and
     * never queued: the choice counts only once the server has it.
     */
    suspend fun setAiConsent(allow: Boolean): Boolean = lock.withLock {
        checkCurrent()
        publish(mutable.value.copy(busy = true, error = null))
        try {
            val remote = api.setAiConsent(allow)
            checkCurrent()
            val updated = updateCache { it.copy(settings = merge(it, remote).copy(aiConsent = remote.aiConsent ?: allow)) }
            publish(mutable.value.copy(settings = updated.settings))
            true
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (failure: Exception) { publish(mutable.value.copy(error = appString(R.string.account_profile_session_couldnt_save_your_choice_check))); false }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false)) }
    }
    /**
     * Allow Photo Recap's on-device analysis (contracts/client-protocol.md, Photo Recap consent). Sent at once and never
     * queued, like the AI choice: the prompt goes away only once the server has it.
     */
    suspend fun setPhotoConsent(allow: Boolean): Boolean = lock.withLock {
        checkCurrent()
        publish(mutable.value.copy(busy = true, error = null))
        try {
            val remote = api.setPhotoConsent(allow)
            checkCurrent()
            val updated = updateCache { it.copy(settings = merge(it, remote).copy(photoConsent = remote.photoConsent ?: allow)) }
            publish(mutable.value.copy(settings = updated.settings))
            true
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (failure: Exception) { publish(mutable.value.copy(error = appString(R.string.account_profile_session_couldnt_save_your_choice_check))); false }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false)) }
    }
    suspend fun setSpeechInput(value: String): String? = lock.withLock {
        checkCurrent()
        publish(mutable.value.copy(busy = true))
        try {
            val remote = api.setSpeechInput(value)
            checkCurrent()
            val updated = updateCache { it.copy(settings = merge(it, remote)) }
            publish(mutable.value.copy(settings = updated.settings))
            if (updated.settings.speechInput == value) null else SPEECH_INPUT_NOT_SAVED
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { SPEECH_INPUT_SAVE_FAILED }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false)) }
    }
    suspend fun setRewindAudio(value: String): String? = lock.withLock {
        checkCurrent()
        publish(mutable.value.copy(busy = true))
        try {
            val remote = api.setRewindAudio(value)
            checkCurrent()
            val updated = updateCache { it.copy(settings = merge(it, remote)) }
            publish(mutable.value.copy(settings = updated.settings))
            if (updated.settings.rewindAudio == value) null else REWIND_AUDIO_NOT_SAVED
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { REWIND_AUDIO_SAVE_FAILED }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false)) }
    }
    /** The server refused AI work: another device withdrew. Show the disclosure until a profile load says otherwise. */
    suspend fun aiConsentRequired() = lock.withLock {
        checkCurrent()
        val updated = updateCache { it.copy(settings = it.settings.copy(aiConsent = false)) }
        publish(mutable.value.copy(settings = updated.settings))
    }
    /** Not now on the links prompt, or the onboarding links step skipped: remembered on the account so no device asks again. */
    suspend fun skipLinksPrompt(finishOnboarding: Boolean = false): Boolean = lock.withLock {
        checkCurrent()
        publish(mutable.value.copy(busy = true, error = null))
        try { queue(ProfileUpdate(linksPrompted = true, onboarded = true.takeIf { finishOnboarding })); true }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { publish(mutable.value.copy(error = failure.userText(appString(R.string.account_profile_session_your_changes_are_saved_on)))); false }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false)) }
    }

    private fun UserSettings.applying(update: ProfileUpdate) = copy(
        links = update.links ?: links, linksPrompted = update.linksPrompted ?: linksPrompted, onboarded = onboarded || update.onboarded == true,
        customInstructions = update.customInstructions ?: customInstructions, displayName = update.displayName ?: displayName,
    )

    private fun UserSettings.withPolicies(value: UserSettings, baseline: UserSettings) = copy(
        recordingLocation = if (value.recordingLocation != baseline.recordingLocation) value.recordingLocation else recordingLocation,
        calendarEnabled = if (value.calendarEnabled != baseline.calendarEnabled) value.calendarEnabled else calendarEnabled,
        healthEnabled = if (value.healthEnabled != baseline.healthEnabled) value.healthEnabled else healthEnabled,
        contactsEnabled = if (value.contactsEnabled != baseline.contactsEnabled) value.contactsEnabled else contactsEnabled,
    )

    private suspend fun synchronize(saved: ProfileCache) {
        saved.pending?.let { pending ->
            val update = pending.copy(model = pending.model?.takeUnless { ai.impo.chineseInterface() })
            if (update.isEmpty) {
                updateCache { it.copy(pending = null) }
                return
            }
            val remote = try { api.update(update) } catch (refused: ApiException) {
                if (refused.statusCode == 400 && (pending.links != null || pending.linksPrompted != null)) {
                    checkCurrent()
                    val older = "Unsupported profile field" in refused.message
                    // A server without profile links rejects the whole patch: the rest must still arrive, and the links
                    // stay on this device until the server learns them. A rejected link value is dropped and reported.
                    val rest = update.withoutLinks.takeUnless { it.isEmpty }
                    val updated = updateCache { cached -> if (cached.pending == pending) cached.copy(settings = if (older) cached.settings else cached.settings.copy(links = cached.settings.links.takeIf { pending.links == null } ?: ProfileLinks()), pending = rest) else cached }
                    publish(AccountProfileState(updated.settings, loaded = true, busy = true, localLoaded = true))
                    if (rest != null) api.update(rest).also { checkCurrent() }
                    val cleared = updateCache { cached -> if (cached.pending == rest) cached.copy(pending = null) else cached }
                    publish(AccountProfileState(cleared.settings, loaded = true, busy = true, localLoaded = true))
                    if (older) return
                    throw refused
                }
                if (refused.statusCode in setOf(400, 403)) {
                    checkCurrent()
                    val rest = update.copy(mode = null, model = null, languages = null, locale = null, localeAuto = null, timeZone = null, timeZoneAuto = null,
                        customInstructions = update.customInstructions.takeUnless { groupSettingsRefused(refused) }).takeUnless { it.isEmpty }
                    updateCache { cached -> if (cached.pending == pending) cached.copy(pending = rest) else cached }
                    throw refused
                }
                if (refused.statusCode != 402) throw refused
                // Power on a Free plan is refused for good (contracts/subscriptions.md): keep the other edits, drop the mode.
                checkCurrent()
                val rest = update.copy(mode = null, model = null).takeUnless { it.isEmpty }
                val updated = updateCache { cached -> if (cached.pending == pending) cached.copy(settings = cached.settings.copy(mode = "Balanced", planPro = false), pending = rest) else cached }
                publish(AccountProfileState(updated.settings, loaded = true, busy = true, localLoaded = true))
                val notice = if (refused.code == "boost_required") R.string.boost_for_power else R.string.account_profile_session_power_mode_is_part_of
                throw ApiException(refused.statusCode, refused.code, appString(notice), false, refused.requestId)
            }
            checkCurrent()
            if (update.model != null && remote.model != update.model?.id) {
                throw IllegalStateException(appString(R.string.account_profile_session_your_model_choice_was_not))
            }
            if (pending.customInstructions != null && remote.customInstructions != pending.customInstructions) {
                throw IllegalStateException(appString(R.string.account_profile_session_your_instructions_were_not_saved))
            }
            val required = displayNameRequired(remote).takeIf { pending.displayName != null && mutable.value.answered }
            val updated = updateCache { cached ->
                if (cached.pending == pending) cached.copy(settings = merge(cached.copy(pending = null), remote), pending = null, nameRequired = required ?: cached.nameRequired) else cached
            }
            publish(AccountProfileState(updated.settings, loaded = true, busy = true, localLoaded = true, nameRequired = required))
        }
    }


    private fun merge(cached: ProfileCache, remote: AccountProfile): UserSettings = cached.settings.let { local -> local.copy(
        onboarded = local.onboarded || remote.onboarded,
        mode = remote.mode?.takeIf { it in setOf("Balanced", "Power") } ?: local.mode,
        model = remote.model,
        planPro = remote.plan?.isPro ?: local.planPro,
        planExpiresAt = remote.plan?.let { it.expiresAt } ?: local.planExpiresAt.takeIf { remote.plan == null },
        planWillRenew = remote.plan?.willRenew ?: local.planWillRenew,
        planStore = if (remote.plan != null) remote.plan?.store else local.planStore,
        planSince = if (remote.plan != null) remote.plan?.since else local.planSince,
        planEnvironment = if (remote.plan != null) remote.plan?.environment else local.planEnvironment,
        planOtherStores = if (remote.plan != null) remote.plan?.otherStores else local.planOtherStores,
        displayName = remote.displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: local.displayName.ifBlank { fallbackName.trim().take(100) },
        languages = remote.languages, locale = remote.locale, localeAuto = remote.localeAuto,
        timeZone = remote.timeZone, timeZoneAuto = remote.timeZoneAuto,
        // Links chosen while offline wait for their PATCH; an older server (no field) keeps what this device knows.
        links = remote.links?.takeIf { cached.pending?.links == null } ?: local.links,
        linksPrompted = remote.linksPrompted ?: local.linksPrompted,
        customInstructions = remote.customInstructions ?: local.customInstructions,
        location = remote.location,
        aiConsent = remote.aiConsent ?: local.aiConsent,
        photoConsent = remote.photoConsent ?: local.photoConsent,
        family = remote.family == true,
        photoModels = remote.photoModels == true,
        familyChat = remote.familyChat,
        speechInput = remote.speechInput?.takeIf { it in ai.impo.client.SpeechInput.all },
        rewindAudio = remote.rewindAudio?.takeIf { it in ai.impo.client.RewindAudio.all },
    ) }

    private suspend fun updateCache(change: (ProfileCache) -> ProfileCache): ProfileCache {
        val context = currentCoroutineContext()
        return preferences.update(accountId) { cached ->
            context.ensureActive()
            if (!isCurrent()) throw AccountChangedException()
            change(cached)
        }.also { checkCurrent() }
    }
    private suspend fun checkCurrent() {
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) throw AccountChangedException()
    }
    private fun publish(value: AccountProfileState) {
        if (isCurrent()) mutable.value = value.copy(
            answered = value.answered || mutable.value.answered, nameRequired = value.nameRequired ?: mutable.value.nameRequired, refused = refusal,
            offline = unreachable)
    }
}

private val transientStatuses = setOf(408, 425, 429)
internal fun groupSettingsRefused(failure: Throwable): Boolean = failure is ApiException && failure.statusCode == 403 && failure.code == "family_owner_only"
internal fun keptNameAnswer(settings: UserSettings): Boolean? = if (settings.onboarded) settings.displayName.isBlank() else null
internal fun restoreOffline(failure: Throwable): Boolean =
    failure !is ApiException || failure.retryable || failure.statusCode >= 500 || failure.statusCode in transientStatuses
internal fun sessionRefused(failure: Throwable, reading: Boolean, kept: Boolean): Boolean =
    failure is ApiException && !restoreOffline(failure) &&
        (failure.statusCode == 401 || failure.code == "account_deleted" || reading && !kept && failure.code != "owner_unavailable")
