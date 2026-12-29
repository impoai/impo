package ai.impo.data

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import ai.impo.client.KeptSpaces
import ai.impo.client.ProtocolJson
import ai.impo.client.ProfileUpdate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.security.MessageDigest

private val Context.settingsDataStore by preferencesDataStore("impo_settings")
@Serializable data class UserSettings(
    val displayName: String = "",
    val mode: String = "Balanced",
    /** Pro unlocks Power and Rewinds over an hour (contracts/subscriptions.md); the server decides, this mirrors its last answer. */
    val planPro: Boolean = false, val planExpiresAt: String? = null, val planWillRenew: Boolean = true,
    val planStore: String? = null, val planSince: String? = null, val planEnvironment: String? = null,
    val planOtherStores: List<String>? = null,
    val onboarded: Boolean = false, val recordingLocation: Boolean = false,
    val calendarEnabled: Boolean = false, val healthEnabled: Boolean = false, val contactsEnabled: Boolean = false,
    /** Language and region mirror the account (contracts/client-protocol.md); the server's answer wins. */
    val languages: List<String> = emptyList(), val locale: String? = null, val localeAuto: Boolean = true,
    val timeZone: String? = null, val timeZoneAuto: Boolean = true,
    /** Profile links and whether the account answered the links prompt (contracts/client-protocol.md); the server's answer wins, null is unknown. */
    val links: ai.impo.client.ProfileLinks = ai.impo.client.ProfileLinks(), val linksPrompted: Boolean? = null,
    val customInstructions: String? = null,
    /** The city the agent uses for local context, on the account (contracts/client-protocol.md, PATCH /profile). */
    val location: ai.impo.client.BriefLocation? = null,
    /** Whether the account agreed to the AI data disclosure (contracts/client-protocol.md, AI data consent); null is unknown. */
    val aiConsent: Boolean? = null,
    /** Whether the person agreed to Photo Recap's on-device analysis (contracts/client-protocol.md, Photo Recap consent); null is unknown. */
    val photoConsent: Boolean? = null,
    /** The server lets this account see Family (contracts/family.md, Feature gate). */
    val family: Boolean = false,
    /** The server hands out the on-device photo models (contracts/photo-intelligence.md, Turning search on). */
    val photoModels: Boolean = false,
    val model: String? = null,
    val familyChat: Boolean? = null,
    val speechInput: String? = null,
    val rewindAudio: String? = null,
) {
    val assistantName: String get() = ai.impo.client.MainChatMentions.name
    val agentName: String get() = ai.impo.appString(ai.impo.R.string.impo_agent_name)
}
@Serializable data class ProfileCache(val settings: UserSettings = UserSettings(), val pending: ProfileUpdate? = null, val nameRequired: Boolean? = null)
@Serializable data class KeptLogin(val id: String, val name: String, val email: String? = null, val baseUrl: String, val sessionId: String)
@Serializable data class PendingSignOut(val sessionId: String, val accountId: String, val baseUrl: String, val pushRegistration: String? = null)
@Serializable data class PendingAccountDeletion(val accountId: String, val baseUrl: String, val development: Boolean, val challenge: ai.impo.client.AccountDeletionChallenge)
@Serializable data class SavedAccountDeletion(val accountId: String, val baseUrl: String, val development: Boolean, val receipt: ai.impo.client.AccountDeletionReceipt, val localCleanupPending: Boolean = true)
private val deletionKey = stringPreferencesKey("account_deletion_receipt")
internal fun MutablePreferences.finishDeletionCleanup(requestId: String) {
    val saved = this[deletionKey]?.let { ProtocolJson.decodeFromString<SavedAccountDeletion>(it) }
    if (saved?.receipt?.requestId == requestId) remove(deletionKey)
}
interface ProfilePreferences {
    suspend fun read(account: String): ProfileCache
    suspend fun update(account: String, change: (ProfileCache) -> ProfileCache): ProfileCache
}
internal fun decodeProfileCache(current: String?, legacy: String?): ProfileCache = when {
    current != null -> ProtocolJson.decodeFromString<ProfileCache>(current)
    legacy != null -> ProfileCache(ProtocolJson.decodeFromString<UserSettings>(legacy))
    else -> ProfileCache()
}
fun accountScope(id: String): String = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }
class SettingsStore(private val context: Context) : ProfilePreferences {
    private val deletedKey = stringSetPreferencesKey("deleted_account_ids")
    private val pendingDeletionKey = stringPreferencesKey("account_deletion_pending")
    val deletedAccounts = context.settingsDataStore.data.map { it[deletedKey].orEmpty() }
    suspend fun pendingDeletion(): PendingAccountDeletion? = context.settingsDataStore.data.first()[pendingDeletionKey]?.let { ProtocolJson.decodeFromString<PendingAccountDeletion>(it) }
    suspend fun savePendingDeletion(value: PendingAccountDeletion?) { context.settingsDataStore.edit { if (value == null) it.remove(pendingDeletionKey) else it[pendingDeletionKey] = ProtocolJson.encodeToString(value) } }
    suspend fun isDeleted(account: String): Boolean = account in context.settingsDataStore.data.first()[deletedKey].orEmpty()
    suspend fun deletionReceipt(): SavedAccountDeletion? = context.settingsDataStore.data.first()[deletionKey]?.let { ProtocolJson.decodeFromString<SavedAccountDeletion>(it) }
    suspend fun finishDeletionCleanup(requestId: String) { context.settingsDataStore.edit { it.finishDeletionCleanup(requestId) } }
    suspend fun saveDeletion(value: SavedAccountDeletion) { context.settingsDataStore.edit {
        it[deletionKey] = ProtocolJson.encodeToString(value)
        it.remove(pendingDeletionKey)
        it[deletedKey] = it[deletedKey].orEmpty() + value.accountId
        it.remove(key(value.accountId)); it.remove(legacyKey(value.accountId)); it.remove(contextKey(value.accountId)); it.remove(keptKey(value.accountId)); it.remove(toolsKey(value.accountId))
    } }
    private fun key(account: String) = stringPreferencesKey("account_profile_${accountScope(account)}")
    private fun legacyKey(account: String) = stringPreferencesKey("profile_${accountScope(account)}")
    fun observe(account: String): Flow<UserSettings> = context.settingsDataStore.data.map { values ->
        decodeProfileCache(values[key(account)], values[legacyKey(account)]).settings
    }
    override suspend fun read(account: String): ProfileCache = context.settingsDataStore.data.first().let { decodeProfileCache(it[key(account)], it[legacyKey(account)]) }
    override suspend fun update(account: String, change: (ProfileCache) -> ProfileCache): ProfileCache {
        var saved: ProfileCache? = null
        context.settingsDataStore.edit { values ->
            saved = change(decodeProfileCache(values[key(account)], values[legacyKey(account)]))
            values[key(account)] = ProtocolJson.encodeToString(saved!!)
            values.remove(legacyKey(account))
        }
        return requireNotNull(saved)
    }
    suspend fun save(account: String, value: UserSettings) { update(account) { it.copy(settings = value) } }
    private fun contextKey(account: String) = stringPreferencesKey("active_context_${accountScope(account)}")
    /** The context this account chose last on this device (contracts/family.md); null is Personal. */
    suspend fun activeContext(account: String): ActiveContext? = context.settingsDataStore.data.first()[contextKey(account)]
        ?.let { runCatching { ProtocolJson.decodeFromString<ActiveContext>(it) }.getOrNull() }
    suspend fun saveActiveContext(account: String, value: ActiveContext?) { context.settingsDataStore.edit {
        if (value == null) it.remove(contextKey(account)) else it[contextKey(account)] = ProtocolJson.encodeToString(value)
    } }
    private fun keptKey(account: String) = stringPreferencesKey("kept_spaces_${accountScope(account)}")
    /** What this device last saw of each space of the account (contracts/family-everyday.md, The switch's look). */
    suspend fun keptSpaces(account: String): KeptSpaces = context.settingsDataStore.data.first()[keptKey(account)]
        ?.let { runCatching { ProtocolJson.decodeFromString<KeptSpaces>(it) }.getOrNull() } ?: KeptSpaces()
    /** Saves the looks, or with null drops them (sign-out, deletion). */
    suspend fun saveKeptSpaces(account: String, value: KeptSpaces?) { context.settingsDataStore.edit {
        if (value == null) it.remove(keptKey(account)) else it[keptKey(account)] = ProtocolJson.encodeToString(value)
    } }
    private fun toolsKey(account: String) = stringPreferencesKey("kept_tools_${accountScope(account)}")
    suspend fun keptTools(account: String): KeptAccountTools = context.settingsDataStore.data.first()[toolsKey(account)]
        ?.let { runCatching { ProtocolJson.decodeFromString<KeptAccountTools>(it) }.getOrNull() } ?: KeptAccountTools()
    suspend fun updateKeptTools(account: String, change: ((KeptAccountTools) -> KeptAccountTools)?) { context.settingsDataStore.edit { values ->
        if (change == null) { values.remove(toolsKey(account)); return@edit }
        val current = values[toolsKey(account)]?.let { runCatching { ProtocolJson.decodeFromString<KeptAccountTools>(it) }.getOrNull() } ?: KeptAccountTools()
        val next = change(current)
        if (next != current) values[toolsKey(account)] = ProtocolJson.encodeToString(next)
    } }
    private fun strandedKey(account: String) = stringPreferencesKey("stranded_families_${accountScope(account)}")
    /** Families whose unsynced items wait on this phone for an explicit Retry or Delete. */
    suspend fun strandedFamilies(account: String): List<StrandedFamily> = context.settingsDataStore.data.first()[strandedKey(account)]
        ?.let { runCatching { ProtocolJson.decodeFromString<List<StrandedFamily>>(it) }.getOrNull() }.orEmpty()
    suspend fun updateStrandedFamilies(account: String, change: (List<StrandedFamily>) -> List<StrandedFamily>): List<StrandedFamily> {
        var saved = emptyList<StrandedFamily>()
        context.settingsDataStore.edit { values ->
            val current = values[strandedKey(account)]?.let { runCatching { ProtocolJson.decodeFromString<List<StrandedFamily>>(it) }.getOrNull() }.orEmpty()
            saved = change(current)
            if (saved.isEmpty()) values.remove(strandedKey(account)) else values[strandedKey(account)] = ProtocolJson.encodeToString(saved)
        }
        return saved
    }
    private val keptLoginKey = stringPreferencesKey("kept_login")
    suspend fun keptLogin(): KeptLogin? = context.settingsDataStore.data.first()[keptLoginKey]
        ?.let { runCatching { ProtocolJson.decodeFromString<KeptLogin>(it) }.getOrNull() }
    suspend fun saveKeptLogin(value: KeptLogin?) { context.settingsDataStore.edit {
        if (value == null) it.remove(keptLoginKey) else it[keptLoginKey] = ProtocolJson.encodeToString(value)
    } }
    private val pendingSignOutsKey = stringPreferencesKey("pending_sign_outs")
    suspend fun pendingSignOuts(): List<PendingSignOut> = context.settingsDataStore.data.first()[pendingSignOutsKey]
        ?.let { runCatching { ProtocolJson.decodeFromString<List<PendingSignOut>>(it) }.getOrNull() }.orEmpty()
    suspend fun savePendingSignOuts(value: List<PendingSignOut>) { context.settingsDataStore.edit {
        if (value.isEmpty()) it.remove(pendingSignOutsKey) else it[pendingSignOutsKey] = ProtocolJson.encodeToString(value)
    } }
    suspend fun developmentEndpoint(): String? = context.settingsDataStore.data.first()[stringPreferencesKey("development_endpoint")]
    suspend fun developmentUser(): String? = context.settingsDataStore.data.first()[stringPreferencesKey("development_user")]
    suspend fun setDevelopmentUser(value: String) { context.settingsDataStore.edit { it[stringPreferencesKey("development_user")] = value } }
    suspend fun setDevelopmentEndpoint(value: String?) { context.settingsDataStore.edit { if (value == null) it.remove(stringPreferencesKey("development_endpoint")) else it[stringPreferencesKey("development_endpoint")] = value } }
}
