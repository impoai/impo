package ai.impo.data

import ai.impo.R
import ai.impo.interfaceList
import ai.impo.appQuantity
import ai.impo.appString
import ai.impo.title
import ai.impo.client.OwnerContext

// The active context on this device (contracts/family.md, Active context).

internal fun OwnerContext.toActive(): ActiveContext? = if (isFamily) ActiveContext(ownerId, title, role) else null

internal fun profileClosesFamily(context: ActiveContext?, saved: AccountProfileState): Boolean =
    context != null && saved.answered && !saved.settings.family

/** The device policies a person sets for their phone; they stay the same in every context. */
internal fun UserSettings.withDevicePolicies(from: UserSettings): UserSettings = copy(
    recordingLocation = from.recordingLocation,
    calendarEnabled = from.calendarEnabled, healthEnabled = from.healthEnabled, contactsEnabled = from.contactsEnabled,
)

/**
 * The profile cache of a Family context: everything is kept under the Family's data key, except this phone's
 * policies (Calendar, Health, Contacts, Wi-Fi only, Rewind places), which are the person's in every context
 * and are read from and written to their Personal cache.
 */
internal class ContextProfilePreferences(private val base: ProfilePreferences, private val personKey: String) : ProfilePreferences {
    override suspend fun read(account: String): ProfileCache {
        val owned = base.read(account)
        if (account == personKey) return owned
        val person = base.read(personKey)
        return owned.copy(settings = owned.settings.withDevicePolicies(person.settings))
    }
    override suspend fun update(account: String, change: (ProfileCache) -> ProfileCache): ProfileCache {
        if (account == personKey) return base.update(account, change)
        val person = base.read(personKey).settings
        val saved = base.update(account) { owned -> change(owned.copy(settings = owned.settings.withDevicePolicies(person))) }
        if (saved.settings.withDevicePolicies(person) != saved.settings)
            base.update(personKey) { it.copy(settings = it.settings.withDevicePolicies(saved.settings)) }
        return saved
    }
}

/**
 * Items that never reached a Family before the person lost access (403 `owner_unavailable`, left, dissolved).
 * They stay on the phone under that Family's data key and are not uploaded automatically; the person retries
 * (same Family) or deletes them explicitly. They are never sent to Personal.
 */
@kotlinx.serialization.Serializable data class StrandedFamily(val ownerId: String, val name: String, val rewinds: Int = 0, val messages: Int = 0) {
    val isEmpty: Boolean get() = rewinds <= 0 && messages <= 0
    /** "2 Rewind recordings and 1 message from The Smiths haven't synced." */
    val summary: String get() {
        val parts = listOfNotNull(
            rewinds.takeIf { it > 0 }?.let { appQuantity(R.plurals.group_waiting_recordings, it, it) },
            messages.takeIf { it > 0 }?.let { appQuantity(R.plurals.group_waiting_messages, it, it) })
        return appQuantity(R.plurals.group_waiting_summary, rewinds + messages, interfaceList(parts),
            name.trim().ifEmpty { appString(R.string.group_settings_your_group) })
    }
    private val one: Boolean get() = rewinds + messages == 1
    /** The card's second sentence. */
    val keptNote: String get() = appString(if (one) R.string.group_waiting_kept else R.string.group_waiting_kept_multiple)
    /** The Delete confirmation's detail. */
    val deleteDetail: String get() = appString(if (one) R.string.group_waiting_delete else R.string.group_waiting_delete_multiple, summary)
}
/** What losing a Family leaves behind: a record only when something is still waiting; it replaces an older one. */
internal fun strandedAfterLoss(existing: List<StrandedFamily>, lost: StrandedFamily): List<StrandedFamily> =
    existing.filter { it.ownerId != lost.ownerId } + listOfNotNull(lost.takeIf { !it.isEmpty })

/** What an explicit Retry does: only the same Family, and only while `GET /contexts` lists it again. */
internal sealed interface StrandedRetry {
    data class Switch(val context: ActiveContext) : StrandedRetry
    data object StillUnavailable : StrandedRetry
    data object Offline : StrandedRetry
}
internal fun strandedRetry(stranded: StrandedFamily, listed: List<OwnerContext>?): StrandedRetry = when {
    listed == null -> StrandedRetry.Offline
    else -> ai.impo.client.restoredContext(stranded.ownerId, listed)?.toActive()?.let { StrandedRetry.Switch(it) } ?: StrandedRetry.StillUnavailable
}
