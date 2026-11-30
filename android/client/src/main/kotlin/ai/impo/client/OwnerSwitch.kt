package ai.impo.client

import kotlinx.serialization.Serializable

// The switch in the centre of Main Chat's top bar (contracts/family-everyday.md, One app, one owner at a time, and
// The switch's look). The same rules as iOS OwnerSwitch: what it draws, what its menu lists, and which pages a
// space has.

/** A face in a Family's look: a person who joined it. */
@Serializable data class LookPerson(val name: String, val imageUrl: String? = null)
/** Personal's look: its agent's picture and name. */
@Serializable data class PersonalLook(val agentName: String, val avatar: Int)
/** A Family's look: its name and up to four people who joined it, the reader first; empty until its members were read. */
@Serializable data class FamilyLook(val name: String, val people: List<LookPerson> = emptyList(), val peopleKnown: Boolean = false)

/**
 * What this device last saw of each space of one signed-in account: the looks, the spaces it could switch to, and
 * whether it showed the switch. A cold start draws from it before any network answer; signing out drops it.
 */
@Serializable data class KeptSpaces(
    val personal: PersonalLook? = null,
    /** Keyed by the Family's owner id in lower case. */
    val families: Map<String, FamilyLook> = emptyMap(),
    /** The last `GET /contexts` answer. */
    val contexts: List<OwnerContext> = emptyList(),
    /** The switch showed at the last launch. */
    val switchShown: Boolean = false,
) {
    fun family(ownerId: String): FamilyLook? = families[ownerId.lowercase()]
    fun withPersonal(agentName: String, avatar: Int): KeptSpaces =
        PersonalLook(agentName, avatar).let { if (it == personal) this else copy(personal = it) }
    /** A Family's name, and its people when its members were read; a name alone keeps the people already kept. */
    fun withFamily(ownerId: String, name: String, people: List<LookPerson>? = null): KeptSpaces {
        val key = ownerId.lowercase()
        val old = families[key]
        val next = FamilyLook(name.trim().ifEmpty { old?.name ?: FamilyText.family }, people ?: old?.people.orEmpty(), people != null || old?.peopleKnown == true)
        return if (next == old) this else copy(families = families + (key to next))
    }
    /** The spaces listed now; a Family no longer listed drops its look. */
    fun withContexts(listed: List<OwnerContext>): KeptSpaces {
        val ids = listed.filter { it.isFamily }.map { it.ownerId.lowercase() }.toSet()
        var next = copy(contexts = listed, families = families.filterKeys { it in ids })
        listed.filter { it.isFamily }.forEach { next = next.withFamily(it.ownerId, it.name) }
        return if (next == this) this else next
    }
    fun withSwitchShown(shown: Boolean): KeptSpaces = if (shown == switchShown) this else copy(switchShown = shown)
}

/** The people a Family's look draws: those who joined, the reader first, at most four. Waiting invites are not in it. */
fun lookPeople(members: List<FamilyMember>): List<LookPerson> {
    val joined = members.filter { !it.isPending }.mapNotNull { it.person }
    return (joined.filter { it.self } + joined.filter { !it.self }).take(4).map { LookPerson(it.displayName, it.imageUrl) }
}

/** What the switch's picture slot holds. */
sealed interface SwitchPicture {
    data class Agent(val avatar: Int) : SwitchPicture
    data class Faces(val people: List<LookPerson>) : SwitchPicture
    /** No look for this space yet: the slot stays empty at the same size. */
    data object Empty : SwitchPicture
}
data class SwitchLabel(val picture: SwitchPicture, val name: String?)

/**
 * What the switch draws for the open space: only that space's own kept look, never the previous space's look, a
 * default agent picture or a stand-in icon. [activeOwnerId] is the open Family, null in Personal; [activeName] its
 * name as the context list gave it last.
 */
fun switchLabel(activeOwnerId: String?, activeName: String?, kept: KeptSpaces): SwitchLabel {
    if (activeOwnerId == null) return kept.personal?.let { SwitchLabel(SwitchPicture.Agent(it.avatar), it.agentName) } ?: SwitchLabel(SwitchPicture.Empty, null)
    val look = kept.family(activeOwnerId)
    val picture = look?.people?.takeIf { it.isNotEmpty() }?.let { SwitchPicture.Faces(it) } ?: SwitchPicture.Empty
    return SwitchLabel(picture, activeName?.trim()?.takeIf { it.isNotEmpty() } ?: look?.name)
}

object OwnerSwitchText {
    const val onlyYou = "Only you"
    const val setUp = "Set up your own Impo"
    const val create = "Create a group"
    /** The button beside the switch that opens the open Family's page, for its owner ([familySettingsShown]). */
    const val settings = "Group settings"
    fun people(count: Int) = when (count) { 0 -> "Everyone in it"; 1 -> "1 person"; else -> "$count people" }
    /**
     * The menu's row for someone in no Family: the invite that waits for them, else creating one; null for someone in a
     * Family, and when the person can do neither.
     */
    fun familyRow(inFamily: Boolean, invite: FamilyInvite?, canCreate: Boolean): String? = when {
        inFamily -> null
        invite != null -> FamilyText.invitedBy(invite)
        canCreate -> create
        else -> null
    }
    /** The row to create another Family: a super admin who is in one already. */
    fun createAnother(inFamily: Boolean, canCreate: Boolean): Boolean = inFamily && canCreate
}

/** One Family in the switch's menu; [mark] is its chat count or Today dot (contracts/read-state.md, Spaces). */
data class SwitchFamily(val ownerId: String, val name: String, val detail: String, val selected: Boolean, val mark: UnreadMark = UnreadMark.None)
/** The switch's menu: the spaces and, for someone in no Family, one row into one; no settings and no row about a Family's people. */
data class SwitchMenu(
    /** Personal ("Only you"); not for someone who has only a Family. */
    val personal: Boolean,
    val personalSelected: Boolean,
    val families: List<SwitchFamily>,
    /** "Set up your own Impo", for someone who has only a Family. */
    val setUp: Boolean,
    /** For someone in no Family: the waiting invite, or "Create a Family"; it opens the Family page. */
    val familyRow: String?,
    /** "Create a Family", for a super admin already in one. */
    val createAnother: Boolean,
    /** Personal's unread, at the end of its row. The switch itself carries no mark (contracts/read-state.md, Spaces). */
    val personalMark: UnreadMark = UnreadMark.None,
)

/**
 * The menu as iOS OwnerSwitch lists it. [family] and [members] are the open Family's, or in Personal the first
 * Family's; [contexts] the last context list; [spaces] the last read state's spaces, Personal first.
 */
fun switchMenu(familyOnly: Boolean, activeOwnerId: String?, activeName: String?, contexts: List<OwnerContext>, family: Family?,
    members: List<FamilyMember>, invites: List<FamilyInvite>, canCreate: Boolean, spaces: List<SpaceUnread> = emptyList()): SwitchMenu {
    val listed = FamilyRules.familyContexts(contexts).map { it.ownerId to it.title }
    val owners = listed.ifEmpty { family?.let { listOf(it.id to it.name) } ?: activeOwnerId?.let { listOf(it to (activeName ?: FamilyText.family)) } ?: emptyList() }
    val shownFamily = family?.id ?: activeOwnerId
    val people = members.count { !it.isPending && it.person != null }
    // Personal is the first space; a Family's entry is found by its owner id.
    fun familyMark(id: String) = spaces.drop(1).firstOrNull { it.ownerId.equals(id, ignoreCase = true) }?.mark ?: UnreadMark.None
    val families = owners.map { (id, name) ->
        SwitchFamily(id, name, if (shownFamily.equals(id, ignoreCase = true)) OwnerSwitchText.people(people) else FamilyText.family,
            activeOwnerId.equals(id, ignoreCase = true), familyMark(id))
    }
    val inFamily = owners.isNotEmpty()
    return SwitchMenu(!familyOnly, activeOwnerId == null, families, familyOnly, OwnerSwitchText.familyRow(inFamily, invites.firstOrNull(), canCreate),
        OwnerSwitchText.createAnother(inFamily, canCreate), spaces.firstOrNull()?.mark ?: UnreadMark.None)
}

/**
 * Whether the group settings button shows beside the switch: only in a Family the reader owns. The role is the one the
 * context list ([contexts], live or kept on this device) gives [activeOwnerId], else the read [family]'s when it is
 * the open one; owner ids and roles compare without case. An unknown role shows no button.
 */
fun familySettingsShown(activeOwnerId: String?, contexts: List<OwnerContext>, family: Family?): Boolean {
    if (activeOwnerId == null) return false
    val listed = contexts.firstOrNull { it.isFamily && it.ownerId.equals(activeOwnerId, ignoreCase = true) }?.role?.takeIf { it.isNotBlank() }
    val role = listed ?: family?.takeIf { it.id.equals(activeOwnerId, ignoreCase = true) }?.role
    return role.equals("owner", ignoreCase = true)
}

/** The switch shows for someone in a Family (also while its list still loads), and for someone who can start or join one. */
fun switchShown(familyAllowed: Boolean, activeOwnerId: String?, family: Family?, contexts: List<OwnerContext>, invites: List<FamilyInvite>, canCreate: Boolean): Boolean =
    familyAllowed && (activeOwnerId != null || family != null || FamilyRules.familyContexts(contexts).isNotEmpty() ||
        OwnerSwitchText.familyRow(false, invites.firstOrNull(), canCreate) != null)

/** Which pages a space has (contracts/family-everyday.md): Rewind is Personal only, Location the Family's only. */
object SpaceNavigation {
    const val LOCATION = "location"
    /**
     * The dock's tabs, the same in every space: Main Chat, the space's raised middle button (the Rewind button in Personal,
     * Home in a Family), then Moments.
     */
    fun dockTabs(@Suppress("UNUSED_PARAMETER") family: Boolean): List<String> = listOf("chat", "brief")
    /** The middle button's place among [dockTabs]: between Main Chat and Moments in every space. */
    const val DOCK_MIDDLE = 1
    /** The root pages kept alive under the dock; Gadgets, and Rewind in Personal, open from the sidebar without a selected tab. */
    fun rootPages(family: Boolean): List<String> = if (family) listOf("chat", LOCATION, "brief", "gadgets") else listOf("chat", "brief", "gadgets", "memories")
    private val rewindRoutes = listOf("memories", "recordings", "rewind-settings", "plan/rewind")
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
