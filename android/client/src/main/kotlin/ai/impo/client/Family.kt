package ai.impo.client

import kotlinx.serialization.Serializable

// Family (contracts/family.md). A Family is a shared owner: the client picks the active context explicitly
// and sends it as `Impo-Owner` on every request. The copy is the same on iOS, Android and Web.

/** The request header that names the active owner (contracts/family.md, Active context). */
const val OWNER_HEADER = "Impo-Owner"

/** One context the person can switch to: their Personal space or their Family. */
@Serializable data class OwnerContext(
    val ownerId: String,
    val kind: String,
    val name: String,
    /** "owner" (the Family owner) or "member"; null for Personal. */
    val role: String? = null,
) {
    val isFamily: Boolean get() = kind == "family"
    val isFamilyOwner: Boolean get() = isFamily && role == "owner"
    /** What the switch shows: "Personal", or the Family's name. */
    val title: String get() = if (isFamily) name.trim().ifEmpty { "Group" } else "Personal"
}
@Serializable internal data class ContextsResponse(val contexts: List<OwnerContext> = emptyList())

/** A person as Family routes show them. */
@Serializable data class FamilyPerson(val userId: String, val name: String = "", val imageUrl: String? = null, val self: Boolean = false) {
    val displayName: String get() = name.trim().ifEmpty { "Impo user" }
}

@Serializable data class Family(
    val id: String,
    val name: String,
    /** The reader's role: "owner" (the Family owner) or "member". */
    val role: String,
    val owner: FamilyPerson,
    val members: Int = 1,
    val pending: Int = 0,
    val createdAt: String? = null,
    /** Whether the reader shares their location with this Family (contracts/family-everyday.md, Map). */
    val sharesLocation: Boolean = true,
    /** How far back the reader's iPhone shares photos with this Family: "off", "recent", "year" or "all". */
    val photoSharing: String = "off",
) {
    val isFamilyOwner: Boolean get() = role == "owner"
}
@Serializable internal data class FamilyResponse(val family: Family? = null, val canCreate: Boolean = false, val creationRequiresPro: Boolean = false)
/**
 * `GET /family`: the Family `Impo-Owner` names (without it, the person's first Family), or none. [canCreate] is true
 * for a super admin, also while they are in Families (contracts/family.md, Several Families).
 */
data class FamilyStatus(val family: Family?, val canCreate: Boolean, val creationRequiresPro: Boolean = false)

/** A member of the Family, or an invite still waiting. */
@Serializable data class FamilyMember(
    val id: String,
    val status: String,
    val role: String = "member",
    val person: FamilyPerson? = null,
    /** The masked email an invite went to; null for the Family owner. */
    val contact: String? = null,
    val invitedAt: String? = null,
    val joinedAt: String? = null,
    val expiresAt: String? = null,
) {
    val isPending: Boolean get() = status != "active"
    val isFamilyOwner: Boolean get() = role == "owner"
    /** The row's name: the person, else the contact an invite went to, else a code invite (iOS FamilyMember.title). */
    val displayName: String get() = person?.name?.trim()?.takeIf { it.isNotEmpty() } ?: contact?.takeIf { it.isNotBlank() }
        ?: if (isPending) FamilyText.codeInvite else FamilyText.impoUser
    /** The second line of a member row, without an expiry: the screen shows "Expires {date}" for an invite. */
    val detail: String get() = FamilyText.roleLabel(this)
}
@Serializable internal data class FamilyMembersResponse(val members: List<FamilyMember> = emptyList())
@Serializable internal data class FamilySharingResponse(val sharing: Boolean)

/** An invite to join someone's Family, as the invitee sees it. */
@Serializable data class FamilyInvite(
    val id: String,
    val family: FamilyInviteName,
    val from: FamilyPerson,
    val invitedAt: String? = null,
    val expiresAt: String? = null,
) {
    val text: String get() = FamilyText.invitedBy(this)
}
@Serializable data class FamilyInviteName(val name: String)
@Serializable internal data class FamilyInvitesResponse(val invites: List<FamilyInvite> = emptyList())

/** The sync resources Family routes answer (contracts/family.md, Sync). */
const val FAMILY_RESOURCE = "family"
const val FAMILY_INVITES_RESOURCE = "familyInvites"

const val FAMILY_NAME_LIMIT = 60

/** Why a Family name cannot be saved, or null when it can. The server trims; so does the client. */
fun familyNameError(input: String): String? {
    val name = input.trim()
    return when {
        name.isEmpty() -> "Enter a name for your group."
        name.length > FAMILY_NAME_LIMIT -> "Use at most $FAMILY_NAME_LIMIT characters."
        '\u0000' in name -> "Remove the unsupported character."
        else -> null
    }
}

/** What the person may do in a Family, by role (contracts/family.md, Roles and rules); the same as iOS FamilyRules. */
object FamilyRules {
    /** Members and pending invites, the Family owner not counted. */
    const val MEMBER_LIMIT = 10
    fun validName(raw: String): String? = raw.trim().takeIf { familyNameError(it) == null }
    /** Only the Family owner invites. */
    fun canInvite(family: Family?): Boolean = family?.isFamilyOwner == true
    /** The Family owner removes members and cancels invites; nobody removes the Family owner or themself. */
    fun canRemove(member: FamilyMember, family: Family?): Boolean = family?.isFamilyOwner == true && !member.isFamilyOwner && member.person?.self != true
    fun canLeave(family: Family?): Boolean = family != null && !family.isFamilyOwner
    fun canDissolve(family: Family?): Boolean = family?.isFamilyOwner == true
    /** Members and pending invites the Family owner may still add. */
    fun seatsLeft(members: List<FamilyMember>): Int = maxOf(0, MEMBER_LIMIT - members.count { !it.isFamilyOwner })
    /** Every Family in a context list, oldest first, as the server lists them. Only a super admin has more than one. */
    fun familyContexts(contexts: List<OwnerContext>): List<OwnerContext> = contexts.filter { it.isFamily }
    /** Whether the person may join a Family now: each person is in one, except a super admin (`canCreate`). */
    fun mayJoin(inFamily: Boolean, canCreate: Boolean): Boolean = !inFamily || canCreate
    /** "Join a Family" (Settings, the sidebar) shows for someone the server shows no Family to; the others have the Family page. */
    fun showsJoin(familyAllowed: Boolean): Boolean = !familyAllowed
}

/**
 * The person-facing message for a failed Family action; otherwise the server's message (iOS FamilyText.message).
 * [hasPersonal]: whether the person has their own Impo set up, for `owner_unavailable` ([familyUnavailableNotice]).
 */
fun familyError(error: Throwable, hasPersonal: Boolean, fallback: String = "Something went wrong. Please try again."): String = when ((error as? ApiException)?.code) {
    "invalid_name" -> FamilyText.invalidName
    "family_owner_only" -> "Only the group owner can do that."
    "owner_unavailable" -> familyUnavailableNotice(hasPersonal)
    "not_found" -> "This is no longer available."
    "family_exists" -> "You're already in a group."
    "already_member" -> "That person is already in the group or has an invite."
    "already_in_family" -> "You're already in a group. Leave it before you join another."
    "member_limit" -> "A group can have up to 10 members and invites."
    "family_owner_cannot_leave" -> "The group owner can't leave. Delete the group instead."
    "family_owner" -> "You own a group. Delete it in Settings > Group before you delete your account."
    "already_family_gadget" -> "This gadget already belongs to the group."
    "family_gadget" -> "Group gadgets can't be shared person to person."
    "family_unavailable" -> "Group is unavailable right now. Please try again."
    // A transport failure's text (host, stream) is not for people.
    else -> if (error is ApiException) error.message.takeIf { it.isNotBlank() } ?: fallback
        else "Couldn't reach Impo. Check your connection and try again."
}

/** A voice Call acts in Personal only: in a Family the server answers `POST /calls` with 404, so no entry point shows. */
fun callAvailable(activeOwner: String?): Boolean = activeOwner == null
/**
 * Plans, purchases and a person's photo life belong to the person: these routes never send `Impo-Owner`, so a purchase
 * never binds to a Family and a photo profile is never read or deleted for one (contracts/photo-life.md).
 */
fun ownerHeaderApplies(path: List<String>): Boolean = path.firstOrNull() != "subscription" && path.firstOrNull() != "photo-life"
const val FamilyUnavailableNotice = "This group is no longer available. You're back in Personal."
/** A Family that is no longer available: "You're back in Personal." only for someone who has Personal (iOS lostFamilyNotice). */
fun familyUnavailableNotice(hasPersonal: Boolean): String = if (hasPersonal) FamilyUnavailableNotice else FamilyText.unavailableWithoutPersonal

/**
 * What the person is told when the open Family goes (contracts/family.md, Active context; iOS AppModel.lostFamilyNotice):
 * it is no longer available ([unavailable]: owner_unavailable, the gate closed, not listed), or they left or deleted it,
 * and items of it that wait on this phone. Someone with only a Family ([hasPersonal] false) has no Personal space to go
 * back to, so their notice never says they are back in it. Leaving with nothing waiting needs no notice.
 */
fun lostFamilyNotice(unavailable: Boolean, hasPersonal: Boolean, waitingWork: Boolean): String? {
    val lost = if (unavailable) familyUnavailableNotice(hasPersonal)
        else if (hasPersonal && waitingWork) FamilyText.familyLeft else null
    return if (waitingWork) listOfNotNull(lost, FamilyText.unsyncedKept).joinToString(" ") else lost
}

/** Family copy, the same words as iOS FamilyText (contracts/family.md, family-everyday.md). */
object FamilyText {
    const val personal = "Personal"
    const val family = "Group"
    const val impoUser = "Impo user"
    const val formerMember = "Former member"
    const val invalidName = "Enter a name of 1 to 60 characters."
    /** A waiting invite that is only a code: nobody is named until someone joins with it. */
    const val codeInvite = "Invite with a code"
    const val inviteHint = "You get a code to send to one person, any way you like. They enter it in Impo and join, however they sign in. A code works once and lasts 14 days."
    const val codeShownOnce = "This code is shown only now. If it gets lost, open Options beside the invite and choose New code."
    fun expires(date: String) = "Expires $date"
    /** What the Family owner sends to the person they invite, in any app; it makes sense on its own to someone new to Impo. */
    fun inviteMessage(from: String, family: String, code: String, expires: String?): String {
        val who = from.trim()
        return listOf("${if (who.isEmpty()) "You're invited" else "$who invited you"} to join \u201C$family\u201D on Impo. Your group has a shared chat, Moments and an agent.", "",
            "Tap to join: ${FamilyEverydayRules.inviteLink(code)}", "",
            "No Impo yet? The link shows how to get it. Then open Impo: it finds this invite, or tap \u201CI have an invite code\u201D and type $code.",
            "Sign in any way: phone number, Apple, Google or email.", "",
            "The code works once${expires?.let { " and is good until $it" } ?: ""}.").joinToString("\n")
    }
    const val familyLeft = "You're back in Personal."
    const val unavailableWithoutPersonal = "This group is no longer available."
    /** Unsynced items of a lost Family stay pinned to it on this phone, for an explicit Retry or Delete. */
    const val unsyncedKept = "Items that hadn't synced are kept on this phone."
    const val dissolveTitle = "Delete this group?"
    const val deleteHint = "Deletes everything in the group for everyone in it."
    /** What a Family is, on its page and before creating one. */
    const val about = "Everyone here shares one chat, Moments, gadgets and connections, and each message shows who sent it. Rewind and your Personal space stay only yours."
    const val createIntro = "A group is an invite-only space with shared chat, Moments, gadgets and connections. Start one for your family. Your Personal space and Rewind stay yours."
    const val sharedBilling = "Your Personal space and every group you own share the same subscription and weekly usage allowance."
    /** Joining or creating a Family turns location sharing on (contracts/family-everyday.md, Map), so the join and
     *  create screens say so, with where to turn it off. The same copy as iOS and Web. */
    const val locationTitle = "Your location:"
    fun locationDetail(family: String) =
        "everyone in $family sees where you are when you open $family on your phone, and where you went while its Home is open. You can turn off Share my location in Group settings."
    const val dissolveWarning = "All Group Main Chat messages, Conversations, Memories, Rewinds, Gadgets, Connections and files will be deleted for every member. This cannot be undone."
    const val leaveWarning = "You lose access at once. Everything you wrote stays in the group."
    const val moveGadgetWarning = "Everyone in the group can use and manage it. People you shared it with lose access. Its earlier conversation stays in Personal."
    const val removeWarning = "They lose access at once. Everything they wrote stays in the group."
    const val none = "You're not in a group. When someone invites you, the invite shows here."
    const val unavailablePage = "You're not in a group."
    /** A switch is one explicit action, and a Rewind recording belongs to the space it started in. */
    fun open(name: String) = "Open $name"
    fun joinedOffer(name: String) = "You're in $name. Open it now, or later from the top of Main Chat."
    /** The member list's heading: the people who joined, without invites that still wait. */
    fun people(count: Int) = if (count == 1) "1 person" else "$count people"
    fun invitedBy(invite: FamilyInvite) = "${invite.from.displayName} invited you to ${invite.family.name.trim().ifEmpty { family }}"
    fun roleLabel(member: FamilyMember) = when { member.isFamilyOwner -> "Group owner"; member.isPending -> "Invited"; else -> "Member" }
    fun leaveTitle(name: String) = "Leave ${name.trim().ifEmpty { "this group" }}?"
    fun removeTitle(member: FamilyMember) = if (member.isPending) "Cancel this invite?" else "Remove ${member.displayName}?"
    fun moveGadgetTitle(gadget: String, family: String) = "Move $gadget to $family?"

    // What a page says while a Family is open, where the person could otherwise share something without knowing.
    fun connectionsNote(family: String) = "Connections made here belong to $family. Everyone in it can ask the agent to use them, also an account you connect yourself."
    fun loginsNote(family: String) = "These logins belong to $family. Its agent can sign in with them for anyone in the group."
    fun photosNote(family: String) = "Only you see your photos. $family and its agent never do."
    fun agentNote(family: String) = "This agent belongs to $family. Everyone in the group talks to it, and a change here changes it for all of you."
    fun aboutNote(family: String) = "What the agent knows about $family, and the group's languages, time zone and city. Everyone in the group can read and change them. Only your name under Profile is your own."
}

/** Settings names what belongs to the open space: the person's own in Personal, the Family's in a Family (iOS SettingsText). */
object SettingsText {
    fun about(@Suppress("UNUSED_PARAMETER") family: String?) = "Memory"
    fun agent(@Suppress("UNUSED_PARAMETER") family: String?) = "Agent"
    fun agentNameQuestion(family: String?) = if (family == null) "What should I call your agent?" else "What should the group call its agent?"
    fun linksDetail(family: String?) = if (family == null) "Public links to your replies, Rewinds and posts" else "Public links to the group's replies, Rewinds and posts"
}

/**
 * The context to restore at launch (contracts/family.md, Active context): the saved owner only while
 * `GET /contexts` still lists it, with its current name. Null means Personal.
 */
fun restoredContext(savedOwnerId: String?, contexts: List<OwnerContext>): OwnerContext? =
    savedOwnerId?.let { saved -> contexts.firstOrNull { it.ownerId.equals(saved, ignoreCase = true) && it.isFamily } }

/** "Ada Lovelace" → "AL"; one word → its first letter; nothing → "?" (the same as iOS PersonInitials). */
fun personInitials(name: String): String {
    val words = name.trim().split(Regex("\\s+")).filter { it.firstOrNull()?.isLetterOrDigit() == true }
    val letters = words.take(2).map { it.take(1).uppercase() }
    return if (letters.isEmpty()) "?" else letters.joinToString("")
}
@Serializable internal data class GadgetResponse(val gadget: Gadget)

/** What a tapped alert does about the active context (contracts/family.md, Notifications). */
sealed interface PushContextDecision {
    /** Open it here. */
    data object Open : PushContextDecision
    /** Switch to [context] first, then open it. */
    data class Switch(val context: OwnerContext) : PushContextDecision
    /** The contexts are still loading; keep the alert until they are known. */
    data object Wait : PushContextDecision
    /** A Family alert that is no longer available opens nothing. */
    data object Drop : PushContextDecision
}
/**
 * [activeFamily] is the active Family's owner id, null in Personal. [contexts] is the last `GET /contexts`
 * answer, empty while unknown (and always without the gate, where every alert is Personal).
 */
fun pushContextDecision(routeOwner: String?, activeFamily: String?, contexts: List<OwnerContext>): PushContextDecision {
    if (routeOwner == null || routeOwner.equals(activeFamily, ignoreCase = true)) return PushContextDecision.Open
    if (contexts.isEmpty()) return if (activeFamily == null) PushContextDecision.Open else PushContextDecision.Wait
    val target = contexts.firstOrNull { it.ownerId.equals(routeOwner, ignoreCase = true) } ?: return PushContextDecision.Drop
    return when {
        target.isFamily -> PushContextDecision.Switch(target)
        activeFamily == null -> PushContextDecision.Open
        else -> PushContextDecision.Switch(target)
    }
}
