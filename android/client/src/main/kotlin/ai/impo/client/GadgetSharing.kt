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

/** Under a gadget's name in Gadgets: who shared it, or how many people it is shared with; null when not shared. */
fun gadgetShareLabel(share: GadgetShare?): String? = when {
    share == null -> null
    share.isMember -> share.owner?.name?.takeIf { it.isNotBlank() }?.let { "Shared by $it" }
    share.role == "owner" && share.members == 1 -> "Shared with 1 person"
    share.role == "owner" && share.members > 1 -> "Shared with ${share.members} people"
    else -> null
}

/** One person a gadget is shared with, or an invite still waiting. [contact] is masked by the server. */
@Serializable data class GadgetMember(
    val id: String, val status: String, val name: String? = null, val contact: String,
    val invitedAt: String? = null, val acceptedAt: String? = null,
) {
    val isPending: Boolean get() = status == "pending"
    /** The member's name once known, else the contact they were invited by. */
    val displayName: String get() = name?.trim()?.takeIf { it.isNotEmpty() } ?: contact
    /** The row in the owner's Sharing section. */
    val label: String get() = if (isPending) "Invited · $contact" else displayName
}
@Serializable internal data class GadgetMembersResponse(val members: List<GadgetMember> = emptyList())
@Serializable internal data class GadgetMemberResponse(val member: GadgetMember)

/** An invite to use someone else's gadget. */
@Serializable data class GadgetInvite(
    val id: String, val gadget: GadgetInviteName, val from: GadgetInviteName,
    val invitedAt: String? = null, val expiresAt: String? = null,
) { val text: String get() = "${from.name} shared ${gadget.name} with you" }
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

/** Why an invite was not sent, in the words every client uses; otherwise the server's message. */
fun gadgetInviteError(error: Throwable): String = when ((error as? ApiException)?.code) {
    "invalid_contact" -> "Enter an email address or a phone number with its country code."
    "account_not_found" -> "No Impo account uses this phone number yet."
    "already_member" -> "They already use this gadget or have an invite."
    "member_limit" -> "A gadget can be shared with at most 10 people."
    "cannot_invite_self" -> "You already own this gadget."
    else -> error.message?.takeIf { it.isNotBlank() } ?: "Couldn't send the invite. Please try again."
}

const val InviteSentNotice = "Invite sent."
const val InviteContactPlaceholder = "Email or phone number"
fun shareGadgetTitle(gadget: String) = "Share $gadget"
fun shareGadgetHelp(gadget: String) = "They can talk to $gadget, use Live and control it. Only you can rename, share or remove it."
/** Title and detail of the owner's confirmation before a member loses access or an invite is withdrawn. */
fun removeMemberConfirmation(member: GadgetMember, gadget: String) =
    "Remove ${member.displayName}?" to "They lose access to $gadget and its conversation."
/** Title and detail of a member's confirmation before leaving. */
fun leaveGadgetConfirmation(gadget: String) = "Leave $gadget?" to "You lose access to it and its conversation."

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
) {
    /** Family authorship; Personal context never has it. */
    val isFamily: Boolean get() = kind != null
    val isGadget: Boolean get() = kind == "gadget"
    val displayName: String get() = name.trim().ifEmpty { if (isGadget) "Gadget" else if (kind == "member" && userId == null) "Former member" else "Impo user" }
}
/**
 * Someone else's user message, shown at the leading edge with a picture and [name] above a card-coloured
 * bubble (contracts/family.md, Others' messages on the left). [imageUrl] is a member's picture; a gadget
 * shows the gadget icon instead; without either the picture is the initials of [name].
 */
data class OtherAuthor(val name: String, val imageUrl: String?, val gadget: Boolean)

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
    return OtherAuthor(author.displayName, author.imageUrl?.takeIf { !author.isGadget && it.isNotBlank() }, author.isGadget)
}
/** Who started a Family item (a Task, a Trigger): "You" for the reader, else the name; null without Family authorship. A Rewind uses `rewindRecordedBy`. */
fun familyItemAuthor(author: MessageAuthor?): String? = author?.takeIf { it.isFamily }?.let { if (it.self) "You" else it.displayName }
/**
 * Who recorded a Rewind, in its list row and its detail header alike: "Recorded by Alice" for someone else's Family
 * Rewind; null for the reader's own and in Personal. The same copy as iOS and Web (contracts/family.md, Authorship).
 */
fun rewindRecordedBy(author: MessageAuthor?): String? = author?.takeIf { it.isFamily && !it.self }?.let { "Recorded by ${it.displayName}" }
