package ai.impo.client

import kotlinx.serialization.Serializable

// Shared gadgets (contracts/gadget-sharing.md). The copy is the same on iOS, Android and Web.

/** Who shares a gadget: the owner's counts, or for a member whose gadget it is and the membership to leave. */
@Serializable data class GadgetShare(
    val role: String,
    /** The owner's view: active members and live invites. */
    val members: Int = 0, val pending: Int = 0,
    /** A member's view. */
    val owner: GadgetShareOwner? = null, val membershipId: String? = null,
) { val isMember: Boolean get() = role == "member" }
@Serializable data class GadgetShareOwner(val name: String)

/** One person a gadget is shared with, or an invite still waiting. [contact] is masked by the server. */
@Serializable data class GadgetMember(
    val id: String, val status: String, val name: String? = null, val contact: String,
    val invitedAt: String? = null, val acceptedAt: String? = null,
) {
    val isPending: Boolean get() = status == "pending"
    /** The member's name once known, else the contact they were invited by. */
    val displayName: String get() = name?.trim()?.takeIf { it.isNotEmpty() } ?: contact
}
@Serializable internal data class GadgetMembersResponse(val members: List<GadgetMember> = emptyList())
@Serializable internal data class GadgetMemberResponse(val member: GadgetMember)

/** An invite to use someone else's gadget. */
@Serializable data class GadgetInvite(
    val id: String, val gadget: GadgetInviteName, val from: GadgetInviteName,
    val invitedAt: String? = null, val expiresAt: String? = null,
)
@Serializable data class GadgetInviteName(val name: String)
@Serializable internal data class GadgetInvitesResponse(val invites: List<GadgetInvite> = emptyList())

/** What the owner typed to invite someone. */
sealed interface InviteContact {
    data class Email(val value: String) : InviteContact
    data class Phone(val value: String) : InviteContact
}
/** Input with "@" is an email; anything else a phone number without spaces (the server checks E.164). Null when empty. */
fun inviteContact(input: String): InviteContact? {
    val value = input.trim()
    if (value.isEmpty()) return null
    return if ('@' in value) InviteContact.Email(value) else InviteContact.Phone(value.filterNot { it.isWhitespace() })
}

/** `access` of a shared gadget's conversation: the reader's role in it. */
@Serializable data class ConversationAccess(val role: String) { val isMember: Boolean get() = role == "member" }
/**
 * Who wrote a message or item; [self] is true for the reader's own. In a shared gadget's conversation only
 * [name] and [self] arrive. In a Family context [kind] is "member" (a person; [userId] null for a former
 * member) or "gadget" (spoken to or by a gadget), contracts/family.md, Authorship on the wire.
 */
@Serializable data class MessageAuthor(
    val name: String = "", val self: Boolean = true,
    val kind: String? = null, val userId: String? = null, val imageUrl: String? = null, val pairingId: String? = null,
    val pro: Boolean = false,
) {
    /** Family authorship; Personal context never has it. */
    val isFamily: Boolean get() = kind != null
    val isGadget: Boolean get() = kind == "gadget"
    val isFormerMember: Boolean get() = kind == "member" && userId == null
}
/**
 * Someone else's user message, shown at the leading edge with a picture and [name] above a card-coloured
 * bubble (contracts/family.md, Others' messages on the left). [imageUrl] is a member's picture; a gadget
 * shows the gadget icon instead; without either the picture is the initials of [name].
 */
data class OtherAuthor(val name: String, val imageUrl: String?, val gadget: Boolean, val formerMember: Boolean = false, val pro: Boolean = false)

/**
 * Who wrote this message when it is someone else's, or null for a message on the reader's own side (the
 * right): their own (`self`), one with no author (Personal), and every reply. A Family message is someone
 * else's when its member or gadget is not the reader; a shared gadget's conversation counts its authors only
 * when the response gave `access` (contracts/gadget-sharing.md).
 */
fun ConversationMessage.otherAuthor(access: ConversationAccess?): OtherAuthor? {
    val author = author ?: return null
    if (role != "user" || author.self) return null
    if (!author.isFamily && access == null) return null
    return OtherAuthor(author.name.trim(), author.imageUrl?.takeIf { !author.isGadget && it.isNotBlank() }, author.isGadget, author.isFormerMember,
        pro = author.kind == "member" && !author.userId.isNullOrBlank() && author.pro)
}
