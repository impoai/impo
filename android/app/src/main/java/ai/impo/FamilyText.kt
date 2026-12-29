package ai.impo

import ai.impo.client.*

val OwnerContext.title: String get() = if (isFamily) name.trim().ifEmpty { FamilyText.family } else FamilyText.personal
val FamilyPerson.displayName: String get() = name.trim().ifEmpty { FamilyText.impoUser }
val FamilyMember.displayName: String get() = person?.name?.trim()?.takeIf { it.isNotEmpty() }
    ?: contact?.takeIf { it.isNotBlank() } ?: FamilyText.impoUser
val FamilyMember.detail: String get() = FamilyText.roleLabel(this)
val FamilyInvite.text: String get() = FamilyText.invitedBy(this)
val SwitchFamily.detail: String get() = people?.let(OwnerSwitchText::people) ?: FamilyText.family
val ShareSpace.title: String get() = if (ownerId == null) FamilyText.personal else name.ifBlank { FamilyText.family }
val ShareSpace.detail: String get() = if (ownerId == null) OwnerSwitchText.onlyYou else people?.let(OwnerSwitchText::people) ?: FamilyText.family

fun familyNameError(input: String): String? = when (familyNameProblem(input)) {
    FamilyNameProblem.Empty -> appString(R.string.family_text_enter_a_name_for_your)
    FamilyNameProblem.TooLong -> appString(R.string.family_text_use_at_most_1_s, interfaceInteger(FAMILY_NAME_LIMIT))
    FamilyNameProblem.UnsupportedCharacter -> appString(R.string.family_text_remove_the_unsupported_character)
    null -> null
}

class TransferLimit(val name: String) : Exception()

fun familyError(error: Throwable, hasPersonal: Boolean, fallback: String = appString(R.string.common_something_went_wrong)): String = if (error is TransferLimit) appString(R.string.group_transfer_limit, error.name) else when ((error as? ApiException)?.code) {
    "invalid_name" -> FamilyText.invalidName
    "family_owner_only" -> serverText(error) ?: appString(R.string.family_text_only_owner_or_admin_can)
    "owner_unavailable" -> familyUnavailableNotice(hasPersonal)
    "not_found" -> appString(R.string.family_text_this_is_no_longer_available)
    "family_exists" -> appString(R.string.family_text_youre_already_in_a_group)
    "already_member" -> appString(R.string.family_text_that_person_is_already_in)
    "already_in_family" -> appString(R.string.family_text_youre_already_in_a_group_leave)
    "family_creation_limit" -> appString(R.string.family_text_you_can_own_up_to)
    "no_free_boost" -> appString(R.string.boost_no_free)
    "member_limit" -> appString(R.string.family_text_a_group_can_have_up)
    "family_owner_cannot_leave" -> serverText(error) ?: appString(R.string.family_text_make_another_member_owner_before_leaving)
    "family_owner" -> appString(R.string.family_text_you_own_a_group_delete)
    "already_family_gadget" -> appString(R.string.family_text_this_gadget_already_belongs_to)
    "family_gadget" -> appString(R.string.family_text_group_gadgets_cant_be_shared)
    "family_unavailable" -> appString(R.string.family_text_group_is_unavailable_right_now)

    else -> if (error is ApiException) serverText(error) ?: fallback
        else appString(R.string.family_text_couldnt_reach_impo_check_your)
}

private fun serverText(error: Throwable): String? = (error as? ApiException)?.serverMessage?.takeIf { it.isNotBlank() }

val FamilyUnavailableNotice get() = appString(R.string.family_text_this_group_is_no_longer)

fun familyUnavailableNotice(hasPersonal: Boolean): String = if (hasPersonal) FamilyUnavailableNotice else FamilyText.unavailableWithoutPersonal

fun lostFamilyNotice(unavailable: Boolean, hasPersonal: Boolean, waitingWork: Boolean): String? {
    val lost = if (unavailable) familyUnavailableNotice(hasPersonal) else null
    return if (waitingWork) listOfNotNull(lost, FamilyText.unsyncedKept).joinToString(" ") else lost
}

object FamilyText {
    val personal get() = appString(R.string.common_personal)
    val family get() = appString(R.string.common_group)
    val impoUser get() = appString(R.string.family_text_impo_user)
    val formerMember get() = appString(R.string.family_text_former_member)
    val invalidName get() = appString(R.string.family_text_enter_a_name_of_1)
    fun goodUntil(date: String) = appString(R.string.family_text_good_until_1_s, date)
    fun inviteHint(date: String) = appString(R.string.group_rules_invite_access, date)
    fun inviteMessage(family: String, code: GroupCode) = appString(R.string.invite_short_text, code.link, family, code.value)
    val unavailableWithoutPersonal get() = appString(R.string.family_text_this_group_is_no_longer_available)

    val unsyncedKept get() = appString(R.string.family_text_items_that_hadnt_synced_are)
    val dissolveTitle get() = appString(R.string.family_text_delete_this_group_question)
    val sharedChat get() = appString(R.string.group_rules_shared_chat)
    val joinRules get() = listOf(
        appString(R.string.group_rules_shared_chat),
        appString(R.string.group_rules_private_join),
        appString(R.string.group_rules_location_private),
        appString(R.string.group_rules_own_usage),
    )
    val askRules get() = listOf(
        appString(R.string.group_rules_ask_logo),
        appString(R.string.group_rules_ask_visible),
        appString(R.string.group_rules_ask_return),
    )
    val moveRules get() = listOf(
        appString(R.string.group_rules_move_use),
        appString(R.string.group_rules_move_shares),
        appString(R.string.group_rules_move_back),
    )
    val photoRules get() = listOf(
        appString(R.string.group_rules_photos_visible),
        appString(R.string.group_rules_photos_ask),
        appString(R.string.group_rules_photos_originals),
    )
    val shareLocation get() = appString(R.string.common_share_my_location)
    val notSharingLocation get() = appString(R.string.family_text_not_sharing_location)
    fun locationSharingDetail(sharing: Boolean) =
        appString(if (sharing) R.string.group_rules_location_on else R.string.group_rules_location_off)
    val dissolveWarning get() = appString(R.string.group_rules_delete)
    val leaveWarning get() = appString(R.string.family_text_you_lose_access_at_once)
    val removeWarning get() = appString(R.string.family_text_they_lose_access_at_once)
    val unavailablePage get() = appString(R.string.family_text_youre_not_in_a_group_short)

    fun open(name: String) = appString(R.string.family_text_open_1_s, name)
    fun joinedOffer(name: String) = appString(R.string.family_text_youre_in_1_s_open, name)

    fun people(count: Int) = appQuantity(R.plurals.group_people_count, count, count)
    fun invitedBy(invite: FamilyInvite) = appString(R.string.family_text_1_s_invited_you_to_2, invite.from.displayName, invite.family.name.trim().ifEmpty { family })
    fun roleLabel(member: FamilyMember) = if (member.isPending) appString(R.string.family_text_invited) else roleLabel(member.role)
    fun roleLabel(role: String?) = appString(when (role) {
        "owner" -> R.string.family_text_group_owner
        FAMILY_ADMIN_ROLE -> R.string.family_text_admin
        else -> R.string.family_text_member
    })
    fun leaveTitle(name: String) = appString(R.string.family_text_leave_1_s_question, name.trim().ifEmpty { appString(R.string.group_join_this_group) })
    fun removeTitle(member: FamilyMember) = appString(R.string.family_text_remove_1_s_question, member.displayName)

    val connectionsNote get() = appString(R.string.group_rules_connections)
    val loginsNote get() = appString(R.string.group_rules_logins)
    fun photosNote(family: String) = appString(R.string.family_text_only_you_see_your_photos, family)
}

object SettingsText {
    fun about(@Suppress("UNUSED_PARAMETER") family: String?) = appString(R.string.common_memory)
    fun agent(@Suppress("UNUSED_PARAMETER") family: String?) = appString(R.string.common_agent)
    fun linksDetail(family: String?) = if (family == null) appString(R.string.family_text_public_links_to_your_replies) else appString(R.string.family_text_public_links_to_the_groups)
}

object OwnerSwitchText {
    val onlyYou get() = appString(R.string.family_text_only_you)
    val setUp get() = appString(R.string.family_text_set_up_your_own_impo)
    val create get() = appString(R.string.circle_create)

    val settings get() = appString(R.string.family_text_group_settings)
    fun people(count: Int) = when (count) { 0 -> appString(R.string.family_text_everyone_in_it); else -> FamilyText.people(count) }
}

object ShareSpaceText {
    val title get() = appString(R.string.family_text_share_to)
    val detail get() = appString(R.string.family_text_choose_where_it_goes_nothing)
    val cancel get() = appString(R.string.common_cancel)
}


fun familyCodeError(error: Throwable, hasPersonal: Boolean, invite: CodeInvite? = null): String = when ((error as? ApiException)?.code) {
    "invalid_code" -> appString(R.string.family_text_that_isnt_an_invite_code)
    "code_not_found" -> appString(R.string.family_text_that_code_doesnt_match_an)
    "code_expired" -> appString(R.string.family_text_this_code_has_expired_ask)
    "member_limit" -> invite?.let { appString(R.string.family_text_1_s_is_full_ask, it.family.name, it.from.displayName) } ?: familyError(error, hasPersonal)
    "already_in_this_family" -> appString(R.string.family_text_youre_already_in_this_group)
    "rate_limited" -> appString(R.string.family_text_too_many_tries_wait_a)
    else -> familyError(error, hasPersonal)
}
