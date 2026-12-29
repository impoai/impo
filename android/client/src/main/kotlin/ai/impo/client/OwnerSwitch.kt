package ai.impo.client

import kotlinx.serialization.Serializable

// The switch in the centre of Main Chat's top bar (contracts/family-everyday.md, One app, one owner at a time, and
// The switch's look). The same rules as iOS OwnerSwitch: what it draws, what its menu lists, and which pages a
// space has.

/** A face in a Family's look: a person who joined it, [self] for the reader. */
@Serializable data class LookPerson(val name: String, val imageUrl: String? = null, val self: Boolean = false)
/**
 * A Family's look: its name and up to nine people who joined it, the reader first; empty until its members were read.
 * [count] is how many people joined it when its members were last read, null until then.
 */
@Serializable data class FamilyLook(val name: String, val people: List<LookPerson> = emptyList(), val peopleKnown: Boolean = false, val count: Int? = null,
    /** The Group's own picture, drawn instead of [people]. */
    @Serializable(with = GroupPictureOrNull::class) val picture: GroupPicture? = null)

/**
 * What this device last saw of each space of one signed-in account: the looks, the spaces it could switch to, and
 * whether it showed the switch. A cold start draws from it before any network answer; signing out drops it.
 */
@Serializable data class KeptSpaces(
    /** Keyed by the Family's owner id in lower case. */
    val families: Map<String, FamilyLook> = emptyMap(),
    /** The last `GET /contexts` answer. */
    val contexts: List<OwnerContext> = emptyList(),
    /** The switch showed at the last launch. */
    val switchShown: Boolean = false,
    /** Each space's newest message for its row, by [ShareSpaces.key] (contracts/read-state.md, Space). */
    val messages: Map<String, SpaceMessageLook> = emptyMap(),
) {
    fun family(ownerId: String): FamilyLook? = families[ownerId.lowercase()]
    /** A Family's name, and its people and their [count] when its members were read; a name alone keeps the people already kept. */
    fun withFamily(ownerId: String, name: String, people: List<LookPerson>? = null, count: Int? = null): KeptSpaces {
        val key = ownerId.lowercase()
        val old = families[key]
        val next = FamilyLook(name.trim().ifEmpty { old?.name.orEmpty() }, people ?: old?.people.orEmpty(), people != null || old?.peopleKnown == true,
            count ?: old?.count, old?.picture)
        return if (next == old) this else copy(families = families + (key to next))
    }
    /** A kept Group's own picture, as `GET /family` or `GET /contexts` gave it; null draws its faces again. */
    fun withPicture(ownerId: String, picture: GroupPicture?): KeptSpaces {
        val key = ownerId.lowercase()
        val old = families[key] ?: return this
        return if (old.picture == picture) this else copy(families = families + (key to old.copy(picture = picture)))
    }
    /** The spaces listed now; a Family no longer listed drops its look and its newest message. */
    fun withContexts(listed: List<OwnerContext>): KeptSpaces {
        val ids = listed.filter { it.isFamily }.map { it.ownerId.lowercase() }.toSet()
        var next = copy(contexts = listed, families = families.filterKeys { it in ids },
            messages = messages.filterKeys { it == ShareSpaces.PERSONAL || it in ids })
        listed.filter { it.isFamily }.forEach { next = next.withFamily(it.ownerId, it.name).withPicture(it.ownerId, it.picture) }
        return if (next == this) this else next
    }
    fun withSwitchShown(shown: Boolean): KeptSpaces = if (shown == switchShown) this else copy(switchShown = shown)
    /** The server's newest message of each space it [listed] ([serverLastMessages]); other spaces keep theirs. */
    fun withServerMessages(listed: Map<String, SpaceLastMessage?>): KeptSpaces {
        if (listed.isEmpty()) return this
        val next = messages.toMutableMap()
        listed.forEach { (key, message) -> next[key] = (next[key] ?: SpaceMessageLook()).withServer(message) }
        return if (next == messages) this else copy(messages = next)
    }
    /** This device's own newest messages in the open space [key] ([ownSpaceMessages]). */
    fun withOwnMessages(key: String, own: OwnSpaceMessages): KeptSpaces {
        val old = messages[key]
        if (old == null && own == OwnSpaceMessages()) return this
        val next = (old ?: SpaceMessageLook()).withOwn(own)
        return if (next == old) this else copy(messages = messages + (key to next))
    }
    /** The reader's user id, which a Group's `lastMessage.sender.id` names for their own messages: their Personal owner id. */
    val readerId: String? get() = contexts.firstOrNull { it.kind == "personal" }?.ownerId
}

/** How many people joined a Family: its members less waiting invites, as the switch's line counts them. */
fun lookCount(members: List<FamilyMember>): Int = members.count { !it.isPending && it.person != null }
internal const val GROUP_FACE_LIMIT = 9

/** The people a Family's look draws: those who joined, the reader first, at most nine. Waiting invites are not in it. */
fun lookPeople(members: List<FamilyMember>): List<LookPerson> {
    val joined = members.filter { !it.isPending }.mapNotNull { it.person }
    return (joined.filter { it.self } + joined.filter { !it.self }).take(GROUP_FACE_LIMIT).map { LookPerson(it.name.trim(), it.imageUrl, it.self) }
}

/** What the switch's picture slot holds. */
sealed interface SwitchPicture {
    data object Agent : SwitchPicture
    data class Faces(val people: List<LookPerson>) : SwitchPicture
    /** The Group's own picture. */
    data class Sticker(val picture: GroupPicture) : SwitchPicture
    /** No look for this space yet: the slot stays empty at the same size. */
    data object Empty : SwitchPicture
}
data class SwitchLabel(val picture: SwitchPicture, val name: String?)

fun switchLabel(activeOwnerId: String?, activeName: String?, kept: KeptSpaces): SwitchLabel {
    if (activeOwnerId == null) return SwitchLabel(SwitchPicture.Agent, "Impo")
    val look = kept.family(activeOwnerId)
    val picture = look?.picture?.let { SwitchPicture.Sticker(it) } ?: look?.people?.takeIf { it.isNotEmpty() }?.let { SwitchPicture.Faces(it) } ?: SwitchPicture.Empty
    return SwitchLabel(picture, activeName?.trim()?.takeIf { it.isNotEmpty() } ?: look?.name)
}

/**
 * One Family in the switch's menu; [mark] is its chat count or Today dot (contracts/read-state.md, Spaces).
 * [lastActivityAt] is its newest item: the newer of the context list's and the read state's value, null when neither has one.
 */
data class SwitchFamily(val ownerId: String, val name: String, val people: Int?, val selected: Boolean, val mark: UnreadMark = UnreadMark.None,
    val lastActivityAt: java.time.Instant? = null,
    /** Boosted or Not boosted ([groupBoosted]); null until a read or this device's kept list says. */
    val boosted: Boolean? = null)
/** The switch's menu: the spaces and, for someone in no Family, one row into one; no settings and no row about a Family's people. */
data class SwitchMenu(
    /** Personal ("Only you"); not for someone who has only a Family. */
    val personal: Boolean,
    val personalSelected: Boolean,
    val families: List<SwitchFamily>,
    /** "Set up your own Impo", for someone who has only a Family. */
    val setUp: Boolean,
    /** For someone in no Family: the waiting invite, or "Create a Family"; it opens the Family page. */
    val invite: FamilyInvite?,
    /** Personal's unread, at the end of its row. The switch itself carries no mark (contracts/read-state.md, Spaces). */
    val personalMark: UnreadMark = UnreadMark.None,
)

/**
 * The menu as iOS OwnerSwitch lists it. [family] and [members] are the open Family's, or in Personal the first
 * Family's; [contexts] the last context list; [spaces] the last read state's spaces, Personal first. Another Family's
 * line, and the open one's until its members are read, counts the people [kept] with its look; "Group" while they
 * were never counted.
 */
fun switchMenu(familyOnly: Boolean, activeOwnerId: String?, activeName: String?, contexts: List<OwnerContext>, family: Family?,
    members: List<FamilyMember>, invites: List<FamilyInvite>, spaces: List<SpaceUnread> = emptyList(),
    kept: KeptSpaces = KeptSpaces()): SwitchMenu {
    val listed = FamilyRules.familyContexts(contexts).map { it.ownerId to it.name.trim() }
    val owners = listed.ifEmpty { family?.let { listOf(it.id to it.name) } ?: activeOwnerId?.let { listOf(it to activeName.orEmpty()) } ?: emptyList() }
    val shownFamily = family?.id ?: activeOwnerId
    val people = lookCount(members)
    // Personal is the first space; a Family's entry is found by its owner id.
    fun familySpace(id: String) = spaces.drop(1).firstOrNull { it.ownerId.equals(id, ignoreCase = true) }
    fun familyMark(id: String) = familySpace(id)?.mark ?: UnreadMark.None
    fun lastActivity(id: String) = listOfNotNull(
        contexts.firstOrNull { it.isFamily && it.ownerId.equals(id, ignoreCase = true) }?.lastActivityAt, familySpace(id)?.lastActivityAt,
    ).mapNotNull(FamilyDates::parse).maxOrNull()
    val families = owners.map { (id, name) ->
        val keptCount = kept.family(id)?.count
        val detail = when {
            shownFamily.equals(id, ignoreCase = true) -> people.takeIf { it > 0 } ?: keptCount ?: 0
            else -> keptCount
        }
        SwitchFamily(id, name, detail, activeOwnerId.equals(id, ignoreCase = true), familyMark(id), lastActivity(id), groupBoosted(id, family, contexts, kept))
    }
    val inFamily = owners.isNotEmpty()
    return SwitchMenu(!familyOnly, activeOwnerId == null, families, familyOnly, invites.firstOrNull().takeUnless { inFamily },
        spaces.firstOrNull()?.mark ?: UnreadMark.None)
}

/**
 * Whether the Group [ownerId] is Boosted (contracts/family.md, Where clients read it): this launch's context list,
 * which the app reads again on every return to the foreground, else the read [family] when it is that Group, else
 * the list kept from the last launch; null while none of them says.
 */
fun groupBoosted(ownerId: String, family: Family?, contexts: List<OwnerContext>, kept: KeptSpaces): Boolean? {
    fun listed(list: List<OwnerContext>) = list.firstOrNull { it.isFamily && it.ownerId.equals(ownerId, ignoreCase = true) }?.boosted
    return listed(contexts) ?: family?.takeIf { it.id.equals(ownerId, ignoreCase = true) }?.boosted ?: listed(kept.contexts)
}

/**
 * Whether the group settings button shows beside the switch: only in a Family the reader manages (owner or admin).
 * The role is the one the context list ([contexts], live or kept on this device) gives [activeOwnerId], else the read
 * [family]'s when it is the open one; owner ids and roles compare without case. An unknown role shows no button.
 */
fun familySettingsShown(activeOwnerId: String?, contexts: List<OwnerContext>, family: Family?): Boolean {
    if (activeOwnerId == null) return false
    val listed = contexts.firstOrNull { it.isFamily && it.ownerId.equals(activeOwnerId, ignoreCase = true) }?.role?.takeIf { it.isNotBlank() }
    val role = listed ?: family?.takeIf { it.id.equals(activeOwnerId, ignoreCase = true) }?.role
    return isManagerRole(role)
}

/** Which pages a space has (contracts/family-everyday.md): Rewind is Personal only, Location the Family's only. */
object SpaceNavigation {
    const val LOCATION = "location"
    private val rewindRoutes = listOf("memories", "recordings", "rewind-settings")
    private val rewindPrefixes = listOf("echo/", "echo-note/", "echo-transcript/")
    fun isRewind(route: String): Boolean = route in rewindRoutes || rewindPrefixes.any { route.startsWith(it) }
    /** Where a link, an alert or a tap lands in this space: nothing opens Rewind in a Family, nor Location in Personal. */
    fun route(target: String, family: Boolean): String = when {
        family && isRewind(target) -> "chat"
        !family && target == LOCATION -> "chat"
        else -> target
    }
}

/**
 * Whether a space read at this launch takes the open Family away (contracts/family-everyday.md, The switch's look):
 * the profile without `family`, or a context list without the Family, opens Personal. An unread list keeps it.
 */
fun familyTakenAway(activeOwnerId: String?, profileLoaded: Boolean, profileFamily: Boolean, listed: List<OwnerContext>?): Boolean {
    if (activeOwnerId == null) return false
    if (profileLoaded && !profileFamily) return true
    return listed != null && restoredContext(activeOwnerId, listed) == null
}

/**
 * The Family someone with only a Family is put into: the first listed, else the one read. Never one that refused during
 * this launch ([refused]: owner ids, any case): a Family listed in /contexts whose every read is refused (403
 * `owner_unavailable`) would else be left and entered again without end. Null when there is none to enter.
 */
fun familyOnlyOwner(contexts: List<OwnerContext>, family: Family?, refused: Set<String>): OwnerContext? {
    fun open(ownerId: String) = refused.none { it.equals(ownerId, ignoreCase = true) }
    return FamilyRules.familyContexts(contexts).firstOrNull { open(it.ownerId) }
        ?: family?.takeIf { open(it.id) }?.let { OwnerContext(it.id, "family", it.name, it.role) }
}
