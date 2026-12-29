package ai.impo.client

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.nullable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.BreakIterator
import java.util.Locale

// Family (contracts/family.md). A Family is a shared owner: the client picks the active context explicitly
// and sends it as `Impo-Owner` on every request. The copy is the same on iOS, Android and Web.

/** The request header that names the active owner (contracts/family.md, Active context). */
const val OWNER_HEADER = "Impo-Owner"

/** One context the person can switch to: their Personal space or their Family. */
@Serializable data class OwnerContext(
    val ownerId: String,
    val kind: String,
    val name: String,
    /** "owner" (the Family owner), "admin" or "member"; null for Personal. */
    val role: String? = null,
    /** When the newest item a member can see as new arrived in this group (ISO-8601); null when it has none, or from an older server. */
    val lastActivityAt: String? = null,
    /** The newest message the reader can see here (contracts/family.md, GET /contexts); null when there is none. */
    val lastMessage: SpaceLastMessage? = null,
    /** The answer carried [lastMessage], null included; false from a server before the field. */
    val lastMessageListed: Boolean = false,
    /** The Group's own picture (contracts/group-templates.md, Group picture); null draws its members' faces. */
    @Serializable(with = GroupPictureOrNull::class) val picture: GroupPicture? = null,
    /** A Family has a Boost that counts now (contracts/family.md, Boost); null for Personal. */
    val boosted: Boolean? = null,
) {
    val isFamily: Boolean get() = kind == "family"
    val isFamilyOwner: Boolean get() = isFamily && role == "owner"
    val isManager: Boolean get() = isFamily && isManagerRole(role)
}

/** A Group manager is its owner or an admin: admins have the owner's powers except transfer and delete (contracts/family.md, Roles and rules). */
fun isManagerRole(role: String?): Boolean = role.equals("owner", ignoreCase = true) || role.equals("admin", ignoreCase = true)

@Serializable data class GroupPicture(val sticker: String, val background: String, val photo: String? = null) {
    companion object {
        val BACKGROUNDS = listOf("forest", "orange", "blue", "purple", "pink", "yellow", "teal", "gray")
        const val DEFAULT_STICKER = "impo/hello"
    }
}

/** Reads `picture` so that a missing, null or malformed value is null and never fails the Group or the context list. */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
object GroupPictureOrNull : KSerializer<GroupPicture?> {
    override val descriptor: SerialDescriptor = GroupPicture.serializer().descriptor.nullable
    override fun serialize(encoder: Encoder, value: GroupPicture?) {
        if (value == null) encoder.encodeNull() else encoder.encodeSerializableValue(GroupPicture.serializer(), value)
    }
    override fun deserialize(decoder: Decoder): GroupPicture? {
        val element = (decoder as? JsonDecoder)?.decodeJsonElement() ?: return GroupPicture.serializer().deserialize(decoder)
        val value = element as? JsonObject ?: return null
        fun text(key: String) = (value[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
        return GroupPicture(text("sticker") ?: return null, text("background") ?: return null, text("photo"))
    }
}
@Serializable internal data class ContextsResponse(@Serializable(with = ListedContexts::class) val contexts: List<OwnerContext> = emptyList())

/** A person as Family routes show them. */
@Serializable data class FamilyPerson(
    val userId: String, val name: String = "", val imageUrl: String? = null, val self: Boolean = false, val pro: Boolean = false,
)

@Serializable data class MemberPresence(val userId: String, val online: Boolean)
@Serializable internal data class GroupPresence(val people: List<MemberPresence>)

@Serializable data class Family(
    val id: String,
    val name: String,
    /** The reader's role: "owner" (the Family owner), "admin" or "member". */
    val role: String,
    val owner: FamilyPerson,
    val members: Int = 1,
    val pending: Int = 0,
    val createdAt: String? = null,
    /** Whether the reader shares their location with this Family (contracts/family-everyday.md, Map). */
    val sharesLocation: Boolean = false,
    /** How far back the reader's iPhone shares photos with this Family: "off", "recent", "year" or "all". */
    val photoSharing: String = "off",
    val muted: Boolean = false,
    /** The Group's own picture; null draws its members' faces. */
    @Serializable(with = GroupPictureOrNull::class) val picture: GroupPicture? = null,
    val memberLimit: Int = FAMILY_MEMBER_LIMIT,
    /** The Family has a Boost that counts now (contracts/family.md, Boost). In the create answer: the creator's Boost went on it. */
    val boosted: Boolean = false,
    /** How many Boosts count on it now. */
    val boosts: Int = 0,
) {
    val isFamilyOwner: Boolean get() = role == "owner"
    val isManager: Boolean get() = isManagerRole(role)
    val placesLeft: Int get() = maxOf(0, memberLimit - maxOf(0, members - 1) - pending)
}
@Serializable internal data class FamilyResponse(val family: Family? = null, val canCreate: Boolean = false, val creationRequiresPro: Boolean = false)
data class FamilyStatus(val family: Family?, val canCreate: Boolean, val creationRequiresPro: Boolean = false)

/** A member of the Family, or an invite still waiting. */
@Serializable data class FamilyMember(
    val id: String,
    val status: String,
    val role: String = "member",
    val person: FamilyPerson? = null,
    /** The masked email or phone number an invite went to; null for the Family owner. */
    val contact: String? = null,
    val invitedAt: String? = null,
    val joinedAt: String? = null,
    val expiresAt: String? = null,
    val delivery: String? = null,
    /** This member's Boosts that count on the Family now: 0, 1 or 2. */
    val boosts: Int = 0,
) {
    val isPending: Boolean get() = status != "active"
    val isFamilyOwner: Boolean get() = role == "owner"
    val isAdmin: Boolean get() = role == "admin"
    val isBooster: Boolean get() = !isPending && boosts > 0
    val isPro: Boolean get() = !isPending && person?.pro == true
    val awaitsText: Boolean get() = isPending && delivery == "text"
}
@Serializable internal data class FamilyMembersResponse(val members: List<FamilyMember> = emptyList())
@Serializable internal data class FamilyMemberResponse(val member: FamilyMember)
@Serializable internal data class FamilySharingResponse(val sharing: Boolean)
@Serializable internal data class GroupMuteResponse(val muted: Boolean)

/** An invite to join someone's Family, as the invitee sees it. */
@Serializable data class FamilyInvite(
    val id: String,
    val family: FamilyInviteName,
    val from: FamilyPerson,
    val invitedAt: String? = null,
    val expiresAt: String? = null,
)
@Serializable data class FamilyInviteName(val name: String, val people: List<CodeInvitePerson> = emptyList(),
    @Serializable(with = GroupPictureOrNull::class) val picture: GroupPicture? = null)
@Serializable internal data class FamilyInvitesResponse(val invites: List<FamilyInvite> = emptyList())

/** The sync resources Family routes answer (contracts/family.md, Sync). */
const val FAMILY_RESOURCE = "family"
const val FAMILY_INVITES_RESOURCE = "familyInvites"

const val FAMILY_ADMIN_ROLE = "admin"
const val FAMILY_MEMBER_ROLE = "member"

const val FAMILY_NAME_LIMIT = 60
const val FAMILY_MEMBER_LIMIT = 100

/** Why a Family name cannot be saved, or null when it can. The server trims; so does the client. */
enum class FamilyNameProblem { Empty, TooLong, UnsupportedCharacter }

fun familyNameProblem(input: String): FamilyNameProblem? {
    val name = input.trim()
    return when {
        name.isEmpty() -> FamilyNameProblem.Empty
        name.length > FAMILY_NAME_LIMIT -> FamilyNameProblem.TooLong
        '\u0000' in name -> FamilyNameProblem.UnsupportedCharacter
        else -> null
    }
}

/** What the person may do in a Family, by role (contracts/family.md, Roles and rules); the same as iOS FamilyRules. */
object FamilyRules {
    fun validName(raw: String): String? = raw.trim().takeIf { familyNameProblem(it) == null }
    /** A manager (the owner or an admin) invites. */
    fun canInvite(family: Family?): Boolean = family?.isManager == true
    fun canRemove(member: FamilyMember, family: Family?): Boolean = family?.isManager == true && isOtherActiveMember(member)
    /** A manager makes another active member who is not the owner an admin, or a member again. */
    fun canSetAdmin(member: FamilyMember, family: Family?): Boolean = canRemove(member, family) && member.person != null
    fun canLeave(family: Family?): Boolean = family != null && !family.isFamilyOwner
    /** Only the owner transfers, to another active member (an admin included). */
    fun canTransfer(member: FamilyMember, family: Family?): Boolean = family?.isFamilyOwner == true && isOtherActiveMember(member) && member.person != null
    fun canDissolve(family: Family?): Boolean = family?.isFamilyOwner == true
    private fun isOtherActiveMember(member: FamilyMember): Boolean = !member.isPending && !member.isFamilyOwner && member.person?.self != true
    fun familyContexts(contexts: List<OwnerContext>): List<OwnerContext> = contexts.filter { it.isFamily }
    /** "Join a Family" (Settings, the sidebar) shows for someone the server shows no Family to; the others have the Family page. */
    fun showsJoin(familyAllowed: Boolean): Boolean = !familyAllowed
}

fun familyLocationTarget(activeOwnerId: String?, family: Family?): String? =
    family?.takeIf { it.sharesLocation && it.id.equals(activeOwnerId, ignoreCase = true) }?.id

/** A voice Call acts in Personal only: in a Family the server answers `POST /calls` with 404, so no entry point shows. */
fun callAvailable(activeOwner: String?): Boolean = activeOwner == null
/**
 * Plans, purchases and a person's photo life belong to the person: these routes never send `Impo-Owner`, so a purchase
 * never binds to a Family and a photo profile is never read or deleted for one (contracts/photo-life.md).
 */
fun ownerHeaderApplies(path: List<String>): Boolean = path.firstOrNull() != "subscription" && path.firstOrNull() != "photo-life"
/**
 * The context to restore at launch (contracts/family.md, Active context): the saved owner only while
 * `GET /contexts` still lists it, with its current name. Null means Personal.
 */
fun restoredContext(savedOwnerId: String?, contexts: List<OwnerContext>): OwnerContext? =
    savedOwnerId?.let { saved -> contexts.firstOrNull { it.ownerId.equals(saved, ignoreCase = true) && it.isFamily } }

private val nameSeparator = Regex("[\\s\\p{Z}\\u0085]+")

fun personInitials(name: String): String {
    val characters = BreakIterator.getCharacterInstance(Locale.ROOT)
    return name.splitToSequence(nameSeparator).filter { word ->
        if (word.isEmpty()) return@filter false
        val first = word.codePointAt(0)
        Character.isLetterOrDigit(first) || Character.getType(first) == Character.LETTER_NUMBER.toInt() ||
            Character.getType(first) == Character.OTHER_NUMBER.toInt()
    }.take(2).joinToString("") { word ->
        characters.setText(word)
        word.substring(0, characters.next()).uppercase()
    }.ifEmpty { "?" }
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
 * [activeFamily] is the active Family's owner id, null in Personal. [contexts] is the list shown now: the one kept on
 * this device until this launch's `GET /contexts` answers ([contextsRead]), then that answer. [familyGate] is this
 * launch's `AccountProfile.family`, null until `GET /profile` answers. A space the shown list names is opened at once,
 * also from the kept list on a cold start (owner rule, 2026-12-05: never wait for a network answer the device can
 * stand in for); a kept entry that went stale is refused with `owner_unavailable`, which moves the app back, and
 * [switched] then drops the alert. A space the list does not name, or a Personal alert for someone with only a Family
 * ([personalOpen] false), waits until both of this launch's answers are in and is dropped only then.
 * [switched]: this alert already switched once and the app is not in its context now (a refusal moved it back), so it
 * opens nothing instead of switching again.
 */
fun pushContextDecision(routeOwner: String?, activeFamily: String?, contexts: List<OwnerContext>, contextsRead: Boolean, familyGate: Boolean?,
    personalOpen: Boolean = true, switched: Boolean = false): PushContextDecision {
    if (routeOwner == null || routeOwner.equals(activeFamily, ignoreCase = true)) return PushContextDecision.Open
    if (familyGate == false) return if (activeFamily == null) PushContextDecision.Open else PushContextDecision.Wait
    val answered = familyGate != null && contextsRead
    val target = contexts.firstOrNull { it.ownerId.equals(routeOwner, ignoreCase = true) }
        ?: return if (answered) PushContextDecision.Drop else PushContextDecision.Wait
    if (!target.isFamily && !personalOpen) return if (answered) PushContextDecision.Drop else PushContextDecision.Wait
    if (!target.isFamily && activeFamily == null) return PushContextDecision.Open
    return if (switched) PushContextDecision.Drop else PushContextDecision.Switch(target)
}
