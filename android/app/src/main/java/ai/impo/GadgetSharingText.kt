package ai.impo

import ai.impo.client.*

val Gadget.shareLabel: String? get() = gadgetShareLabel(share)
val GadgetMember.label: String get() = if (isPending) appString(R.string.gadget_sharing_text_invited_1_s, contact) else displayName
val GadgetInvite.text: String get() = appString(R.string.gadget_sharing_text_1_s_shared_2_s, from.name, gadget.name)
val OtherAuthor.displayName: String get() = name.ifEmpty {
    if (gadget) appString(R.string.gadget_sharing_text_gadget) else if (formerMember) FamilyText.formerMember else FamilyText.impoUser
}
val MessageAuthor.displayName: String get() = name.trim().ifEmpty {
    if (isGadget) appString(R.string.gadget_sharing_text_gadget) else if (isFormerMember) FamilyText.formerMember else FamilyText.impoUser
}

fun gadgetShareLabel(share: GadgetShare?): String? = when {
    share == null -> null
    share.isMember -> share.owner?.name?.takeIf { it.isNotBlank() }?.let { appString(R.string.gadget_sharing_text_shared_by_1_s, it) }
    share.role == "owner" && share.members > 0 -> appQuantity(R.plurals.gadget_shared_people, share.members, share.members)
    else -> null
}

fun gadgetInviteError(error: Throwable): String = when ((error as? ApiException)?.code) {
    "invalid_contact" -> appString(R.string.gadget_sharing_text_enter_an_email_address_or)
    "account_not_found" -> appString(R.string.gadget_sharing_text_no_impo_account_uses_this)
    "already_member" -> appString(R.string.gadget_sharing_text_they_already_use_this_gadget)
    "member_limit" -> appString(R.string.gadget_sharing_text_a_gadget_can_be_shared)
    "cannot_invite_self" -> appString(R.string.gadget_sharing_text_you_already_own_this_gadget)
    else -> (error as? ApiException)?.serverMessage?.takeIf { it.isNotBlank() } ?: appString(R.string.gadget_sharing_text_couldnt_send_the_invite_please)
}

val InviteSentNotice get() = appString(R.string.gadget_sharing_text_invite_sent)
val InviteContactPlaceholder get() = appString(R.string.gadget_sharing_text_email_or_phone_number)
fun shareGadgetTitle(gadget: String) = appString(R.string.gadget_sharing_text_share_1_s, gadget)
fun shareGadgetHelp(gadget: String) = appString(R.string.gadget_sharing_text_they_can_talk_to_1, gadget)
fun removeMemberConfirmation(member: GadgetMember, gadget: String) =
    appString(R.string.gadget_sharing_text_remove_1_s_question, member.displayName) to appString(R.string.gadget_sharing_text_they_lose_access_to_1, gadget)
fun leaveGadgetConfirmation(gadget: String) = appString(R.string.gadget_sharing_text_leave_1_s_question, gadget) to appString(R.string.gadget_sharing_text_you_lose_access_to_it)

fun familyItemAuthor(author: MessageAuthor?): String? = author?.takeIf { it.isFamily }?.let { if (it.self) appString(R.string.common_you) else it.displayName }
fun rewindRecordedBy(author: MessageAuthor?): String? = author?.takeIf { it.isFamily && !it.self }?.let { appString(R.string.gadget_sharing_text_recorded_by_1_s, it.displayName) }
