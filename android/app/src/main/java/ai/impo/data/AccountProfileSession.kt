package ai.impo.data

import ai.impo.client.AccountChangedException
import ai.impo.client.AccountProfile
import ai.impo.client.ApiException
import ai.impo.client.ImpoClient
import ai.impo.client.ProfileUpdate
import ai.impo.client.ProfileLinks
import ai.impo.client.BriefLocation
import ai.impo.client.DeviceRegion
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
}
internal class HttpProfileApi(private val client: ImpoClient) : ProfileApi {
    override suspend fun get() = client.profile()
    override suspend fun update(value: ProfileUpdate) = client.updateProfile(value)
    override suspend fun updateLocation(location: BriefLocation?) = client.updateProfileLocation(location)
    override suspend fun setAiConsent(allow: Boolean) = client.setAiConsent(allow)
    override suspend fun setPhotoConsent(allow: Boolean) = client.setPhotoConsent(allow)
    override suspend fun setSpeechInput(value: String) = client.setSpeechInput(value)
}
internal const val SPEECH_INPUT_SAVE_FAILED = "Couldn't save your choice. Check your connection and try again."
internal const val SPEECH_INPUT_NOT_SAVED = "Your choice wasn't saved. Please try again."
internal data class AccountProfileState(
    val settings: UserSettings = UserSettings(), val loaded: Boolean = false,
    val busy: Boolean = false, val error: String? = null, val localLoaded: Boolean = false, val answered: Boolean = false,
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
) {
    private val lock = Mutex()
    private val mutable = MutableStateFlow(AccountProfileState())
    val state = mutable.asStateFlow()
    private val serverAccount = MutableStateFlow<String?>(null)
    /** The server's account ID (profile `accountId`, not the Clerk user ID); null until a profile load returns it. */
    val serverAccountId = serverAccount.asStateFlow()

    suspend fun restore() = lock.withLock {
        checkCurrent()
        publish(mutable.value.copy(busy = true, error = null))
        try {
            val cached = preferences.read(accountId)
            checkCurrent()
            publish(AccountProfileState(cached.settings, cached.settings.onboarded || development, busy = true, localLoaded = true))
            synchronize(cached)
            val remote = api.get()
            checkCurrent()
            remote.accountId?.takeIf { it.isNotBlank() }?.let { serverAccount.value = it }
            val updated = updateCache { it.copy(settings = merge(it.settings, remote)) }
            publish(AccountProfileState(updated.settings, loaded = true, busy = true, localLoaded = true, answered = true))
            // Every successful load brings unset or automatic language and region in line with this device, in one PATCH.
            device().sync(remote)?.let { queue(it) }
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (failure: Exception) { publish(mutable.value.copy(error = failure.message ?: "Couldn't restore your account. Please try again.")) }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false)) }
    }

    suspend fun applyPlan(plan: ai.impo.client.AccountPlan) = lock.withLock {
        checkCurrent()
        val updated = updateCache { cached -> cached.copy(settings = cached.settings.withPlan(plan)) }
        publish(mutable.value.copy(settings = updated.settings))
    }

    private fun UserSettings.withPlan(plan: ai.impo.client.AccountPlan) = copy(
        planPro = plan.isPro, planExpiresAt = plan.expiresAt, planWillRenew = plan.willRenew == true,
        planStore = plan.store, planSince = plan.since, planEnvironment = plan.environment,
        mode = if (!plan.isPro && mode == "Power") "Balanced" else mode,
    )

    suspend fun save(value: UserSettings, baseline: UserSettings = mutable.value.settings): Boolean {
        // Native consent and upload policies are local. A profile request must
        // never delay applying a newer policy, particularly a revocation.
        val policyChanged = value.wifiOnly != baseline.wifiOnly || value.recordingLocation != baseline.recordingLocation ||
            value.calendarEnabled != baseline.calendarEnabled || value.healthEnabled != baseline.healthEnabled || value.contactsEnabled != baseline.contactsEnabled
        val profileChanged = value.assistantName != baseline.assistantName || value.displayName != baseline.displayName ||
            value.mode != baseline.mode || value.avatar != baseline.avatar || (value.onboarded && !baseline.onboarded)
        if (policyChanged && !profileChanged) {
            checkCurrent()
            return try {
                val cached = updateCache { previous -> previous.copy(settings = previous.settings.withPolicies(value, baseline)) }
                publish(mutable.value.copy(settings = cached.settings, localLoaded = true))
                true
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (failure: Exception) { publish(mutable.value.copy(error = failure.message ?: "Couldn't save your preferences.")); false }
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
                    avatar = value.avatar.takeIf { it != baseline.avatar } ?: previous.settings.avatar,
                    onboarded = previous.settings.onboarded || value.onboarded,
                ).withPolicies(value, baseline)
                val next = changed.copy(
                    displayName = changed.displayName.trim().take(100),
                    avatar = changed.avatar.takeIf { it in 0..5 } ?: previous.settings.avatar,
                )
                val completing = next.onboarded && !previous.settings.onboarded
                val patch = ProfileUpdate(
                    avatarIndex = next.avatar.takeIf { completing || it != previous.settings.avatar } ?: previous.pending?.avatarIndex,
                    mode = next.mode.takeIf { it != previous.settings.mode } ?: previous.pending?.mode,
                    onboarded = true.takeIf { completing || previous.pending?.onboarded == true },
                    // The name is on the account (contracts/client-protocol.md, PATCH /profile displayName).
                    displayName = next.displayName.takeIf { (completing && it.isNotEmpty()) || it != previous.settings.displayName } ?: previous.pending?.displayName,
                ).let { (previous.pending ?: ProfileUpdate()) + it }.takeUnless { it.isEmpty }
                ProfileCache(next.copy(mode = previous.settings.mode, avatar = previous.settings.avatar), patch)
            }
            // Local persistence precedes HTTP, including onboarding completion.
            publish(AccountProfileState(cached.settings, loaded = true, busy = true, localLoaded = true))
            synchronize(cached)
            true
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (failure: Exception) { publish(mutable.value.copy(error = failure.message ?: "Your changes are saved on this device and will retry.")); false }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false)) }
        }
    }

    /** Persist the intent for retry, but move the selected mark only after the server acknowledges it. */
    suspend fun saveModel(model: String?, activatePower: Boolean = false): Boolean = lock.withLock {
        checkCurrent()
        publish(mutable.value.copy(busy = true, error = null))
        try { queue(ai.impo.client.powerModelUpdate(model, activatePower)); true }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { publish(mutable.value.copy(error = failure.message ?: "Your model choice will retry. Please check your connection.")); false }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false)) }
    }

    /** Language and region edits: saved locally and queued before the PATCH, like every profile edit. */
    suspend fun saveRegion(update: ProfileUpdate): Boolean = lock.withLock {
        checkCurrent()
        publish(mutable.value.copy(busy = true, error = null))
        try { queue(update); true }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { publish(mutable.value.copy(error = failure.message ?: "Your changes are saved on this device and will retry.")); false }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false)) }
    }

    private suspend fun queue(update: ProfileUpdate) {
        val cached = updateCache { it.copy(settings = it.settings.applying(update), pending = (it.pending ?: ProfileUpdate()) + update) }
        publish(AccountProfileState(cached.settings, loaded = true, busy = true, localLoaded = true))
        synchronize(cached)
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
        catch (failure: Exception) { publish(mutable.value.copy(error = failure.message ?: "Your changes are saved on this device and will retry.")); false }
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
            val updated = updateCache { it.copy(settings = merge(it.settings, remote)) }
            publish(mutable.value.copy(settings = updated.settings))
            true
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (failure: Exception) { publish(mutable.value.copy(error = failure.message ?: "Your city couldn't be saved. Please try again.")); false }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false)) }
    }
    suspend fun completeOnboarding(allowAI: Boolean?): Boolean = lock.withLock {
        checkCurrent()
        publish(mutable.value.copy(busy = true, error = null))
        try {
            val remote = api.update(ProfileUpdate(aiConsent = allowAI, onboarded = true, linksPrompted = true))
            checkCurrent()
            check(remote.onboarded && remote.aiConsent != false)
            val updated = updateCache { it.copy(settings = merge(it.settings, remote).copy(linksPrompted = true)) }
            publish(mutable.value.copy(settings = updated.settings))
            true
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { publish(mutable.value.copy(error = "Couldn't open your chat. Check your connection and try again.")); false }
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
            val updated = updateCache { it.copy(settings = merge(it.settings, remote).copy(aiConsent = remote.aiConsent ?: allow)) }
            publish(mutable.value.copy(settings = updated.settings))
            true
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (failure: Exception) { publish(mutable.value.copy(error = "Couldn't save your choice. Check your connection and try again.")); false }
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
            val updated = updateCache { it.copy(settings = merge(it.settings, remote).copy(photoConsent = remote.photoConsent ?: allow)) }
            publish(mutable.value.copy(settings = updated.settings))
            true
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (failure: Exception) { publish(mutable.value.copy(error = "Couldn't save your choice. Check your connection and try again.")); false }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false)) }
    }
    suspend fun setSpeechInput(value: String): String? = lock.withLock {
        checkCurrent()
        publish(mutable.value.copy(busy = true))
        try {
            val remote = api.setSpeechInput(value)
            checkCurrent()
            val updated = updateCache { it.copy(settings = merge(it.settings, remote)) }
            publish(mutable.value.copy(settings = updated.settings))
            if (updated.settings.speechInput == value) null else SPEECH_INPUT_NOT_SAVED
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { SPEECH_INPUT_SAVE_FAILED }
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
        catch (failure: Exception) { publish(mutable.value.copy(error = failure.message ?: "Your changes are saved on this device and will retry.")); false }
        finally { if (isCurrent()) publish(mutable.value.copy(busy = false)) }
    }

    private fun UserSettings.applying(update: ProfileUpdate) = copy(
        links = update.links ?: links, linksPrompted = update.linksPrompted ?: linksPrompted, onboarded = onboarded || update.onboarded == true,
        customInstructions = update.customInstructions ?: customInstructions, displayName = update.displayName ?: displayName,
    )

    private fun UserSettings.withPolicies(value: UserSettings, baseline: UserSettings) = copy(
        wifiOnly = if (value.wifiOnly != baseline.wifiOnly) value.wifiOnly else wifiOnly,
        recordingLocation = if (value.recordingLocation != baseline.recordingLocation) value.recordingLocation else recordingLocation,
        calendarEnabled = if (value.calendarEnabled != baseline.calendarEnabled) value.calendarEnabled else calendarEnabled,
        healthEnabled = if (value.healthEnabled != baseline.healthEnabled) value.healthEnabled else healthEnabled,
        contactsEnabled = if (value.contactsEnabled != baseline.contactsEnabled) value.contactsEnabled else contactsEnabled,
    )

    private suspend fun synchronize(saved: ProfileCache) {
        saved.pending?.let { pending ->
            val update = pending.copy(assistantName = null)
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
                    val rest = update.copy(mode = null, model = null, avatarIndex = null, languages = null, locale = null, localeAuto = null, timeZone = null, timeZoneAuto = null).takeUnless { it.isEmpty }
                    updateCache { cached -> if (cached.pending == pending) cached.copy(pending = rest) else cached }
                    throw refused
                }
                if (refused.statusCode != 402) throw refused
                // Power on a Free plan is refused for good (contracts/subscriptions.md): keep the other edits, drop the mode.
                checkCurrent()
                val rest = update.copy(mode = null, model = null).takeUnless { it.isEmpty }
                val updated = updateCache { cached -> if (cached.pending == pending) cached.copy(settings = cached.settings.copy(mode = "Balanced", planPro = false), pending = rest) else cached }
                publish(AccountProfileState(updated.settings, loaded = true, busy = true, localLoaded = true))
                throw ApiException(refused.statusCode, refused.code, "Power mode is part of Impo Pro. Open Plan to see your subscription options.", false, refused.requestId)
            }
            checkCurrent()
            if (pending.model != null && remote.model != pending.model?.id) {
                throw IllegalStateException("Your model choice was not saved. Please try again.")
            }
            if (pending.customInstructions != null && remote.customInstructions != pending.customInstructions) {
                throw IllegalStateException("Your instructions were not saved. Please try again.")
            }
            val updated = updateCache { cached ->
                if (cached.pending == pending) cached.copy(settings = merge(cached.settings, remote), pending = null) else cached
            }
            publish(AccountProfileState(updated.settings, loaded = true, busy = true, localLoaded = true))
        }
    }

    private fun merge(local: UserSettings, remote: AccountProfile) = local.copy(
        onboarded = local.onboarded || remote.onboarded,
        mode = remote.mode?.takeIf { it in setOf("Balanced", "Power") } ?: local.mode,
        model = remote.model,
        planPro = remote.plan?.isPro ?: local.planPro,
        planExpiresAt = remote.plan?.let { it.expiresAt } ?: local.planExpiresAt.takeIf { remote.plan == null },
        planWillRenew = remote.plan?.willRenew ?: local.planWillRenew,
        planStore = if (remote.plan != null) remote.plan?.store else local.planStore,
        planSince = if (remote.plan != null) remote.plan?.since else local.planSince,
        planEnvironment = if (remote.plan != null) remote.plan?.environment else local.planEnvironment,
        displayName = remote.displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: local.displayName.ifBlank { fallbackName.trim().take(100) },
        // iOS custom photos (index 6) are device-local and are not transferable.
        avatar = remote.avatarIndex?.takeIf { it in 0..5 } ?: local.avatar,
        languages = remote.languages, locale = remote.locale, localeAuto = remote.localeAuto,
        timeZone = remote.timeZone, timeZoneAuto = remote.timeZoneAuto,
        // Links chosen while offline wait for their PATCH; an older server (no field) keeps what this device knows.
        links = remote.links?.takeIf { !it.isEmpty || local.links.isEmpty } ?: local.links,
        linksPrompted = remote.linksPrompted ?: local.linksPrompted,
        customInstructions = remote.customInstructions ?: local.customInstructions,
        location = remote.location,
        aiConsent = remote.aiConsent ?: local.aiConsent,
        photoConsent = remote.photoConsent ?: local.photoConsent,
        family = remote.family == true,
        photoModels = remote.photoModels == true,
        familyChat = remote.familyChat,
        speechInput = remote.speechInput?.takeIf { it in ai.impo.client.SpeechInput.all },
    )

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
    private fun publish(value: AccountProfileState) { if (isCurrent()) mutable.value = value.copy(answered = value.answered || mutable.value.answered) }
}
