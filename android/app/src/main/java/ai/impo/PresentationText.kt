package ai.impo

import ai.impo.client.*

internal object FeatureNames {
    val photoRecap get() = appString(R.string.common_photo_recap)
    val moments get() = appString(R.string.common_moments)
}

private fun unreadCount(count: Int) = appQuantity(R.plurals.chat_unread_count, count, count)

internal fun sessionUnreadLabel(mark: UnreadMark): String? = (mark as? UnreadMark.Count)?.let { unreadCount(it.count) }

internal fun spaceUnreadLabel(mark: UnreadMark): String? = when (mark) {
    is UnreadMark.Count -> unreadCount(mark.count)
    UnreadMark.Dot -> appString(R.string.sidebar_moments_new_posts)
    UnreadMark.None -> null
}

internal fun unreadDescription(title: String, mark: UnreadMark): String = when (mark) {
    is UnreadMark.Count -> appString(R.string.group_switch_agent_details, title, unreadCount(mark.count))
    UnreadMark.Dot -> appString(R.string.sidebar_unread_posts, title)
    UnreadMark.None -> title
}

internal fun sidebarButtonDescription(label: String, mark: UnreadMark): String = if (mark == UnreadMark.Dot)
    appString(R.string.sidebar_unread_items, label) else unreadDescription(label, mark)

internal fun otherSpacesDescription(mark: UnreadMark): String = when (mark) {
    is UnreadMark.Count -> appQuantity(R.plurals.sidebar_other_spaces_unread, mark.count, mark.count)
    UnreadMark.Dot -> appString(R.string.sidebar_other_spaces_new_posts)
    UnreadMark.None -> appString(R.string.owner_switch_other_spaces)
}

internal fun reconnectNotice(expired: Int): String = appQuantity(R.plurals.connection_reconnect_count, expired, expired)

internal fun connectionsAttentionLabel(title: String, expired: Int): String =
    appQuantity(R.plurals.connections_attention_label, expired, title, expired)

internal fun modelSummary(mode: String, model: String?, catalog: ModelCatalog?): String {
    if (mode != "Power") return appString(R.string.common_balanced)
    if (chineseInterface()) return appString(R.string.model_pro)
    val id = model ?: catalog?.power?.firstOrNull()?.id
    val name = catalog?.power?.firstOrNull { it.id == id }?.name
        ?: catalog?.takeIf { it.admin }?.catalog?.firstOrNull { it.id == id }?.name
    return if (name == null) appString(R.string.common_power) else appString(R.string.model_power_name, name)
}

internal fun modelMakerName(maker: String): String = appString(when (maker) {
    "anthropic" -> R.string.provider_anthropic
    "openai" -> R.string.ai_consent_provider_openai
    "google" -> R.string.provider_google
    "xai" -> R.string.provider_xai
    "deepseek" -> R.string.ai_consent_provider_deepseek
    "zhipu" -> R.string.provider_zhipu
    "alibaba" -> R.string.provider_alibaba
    "moonshot" -> R.string.provider_moonshot
    "rebyte" -> R.string.ai_consent_provider_rebyte
    else -> R.string.provider_other
})

internal val Gadget.originLabel: String get() {
    val productName = product?.name
    return when {
        !isSetUp || productName == null -> appString(R.string.gadget_origin_pending)
        !isOfficial -> appString(R.string.gadget_origin_custom, productName)
        environment == "dev" -> appString(R.string.gadget_origin_official_dev, productName)
        else -> appString(R.string.gadget_origin_official, productName)
    }
}

internal fun EchoRecord.speakerLabel(id: String?): String {
    val index = speakerIds.indexOf(id)
    if (index < 0) return appString(R.string.rewind_speaker_unknown_speaker)
    return appString(R.string.echo_notes_speaker_1_s, if (index < 26) ('A' + index).toString() else interfaceInteger(index + 1))
}

internal fun CallRecord.Companion.endedLabel(reason: String?): String =
    endedLabel(reason, isCall = true)

internal fun GadgetLiveState.Companion.endedLabel(reason: String?): String =
    endedLabel(reason, isCall = false)

private fun endedLabel(reason: String?, isCall: Boolean): String = appString(when (reason) {
    "voice" -> R.string.live_ended_by_voice
    "gadget" -> R.string.live_ended_by_device
    "gadget_offline" -> R.string.live_ended_device_offline
    "max_duration" -> R.string.live_ended_time_limit
    "no_app" -> R.string.live_ended_no_listener
    "brain_lost", "brain_unavailable", "live_lost" -> if (isCall) R.string.live_ended_call_unavailable else R.string.live_ended_live_unavailable
    "connection_lost" -> R.string.live_ended_connection_lost
    "unavailable" -> R.string.live_ended_call_start_failed
    "admin" -> R.string.live_ended_by_impo
    else -> if (isCall) R.string.live_call_ended else R.string.live_ended
})

internal fun replyErrorNotice(code: String?): String? = when (code) {
    "content_policy_violation" -> appString(R.string.chat_reply_blocked)
    "max_steps" -> appString(R.string.chat_reply_step_limit)
    else -> null
}

internal val StreamStep.visibleActivitySummary: String get() = when (val value = activity) {
    is StepActivity.Text -> value.value
    is StepActivity.Command -> if (value.command.isEmpty()) appString(R.string.step_run_command)
        else appString(R.string.step_running_command, value.command)
    is StepActivity.Tool -> if (value.name.isEmpty()) appString(R.string.step_use_tool) else appString(R.string.step_using_tool, value.name)
    is StepActivity.Search -> if (value.query.isEmpty()) appString(R.string.step_search_web) else appString(R.string.step_searching_web, value.query)
    StepActivity.Thinking -> appString(R.string.chat_thinking)
    StepActivity.Update -> appString(R.string.common_update)
}

internal fun ClientNotice.text(): String = when (this) {
    is ClientNotice.Server -> text
    is ClientNotice.Local -> appString(when (this) {
        ClientNotice.Local.BrowserSessionEnded -> R.string.browser_session_ended_reopen
        ClientNotice.Local.BrowserOpenFailed -> R.string.browser_session_open_failed
        ClientNotice.Local.BrowserConnectionLost -> R.string.browser_session_connection_lost
        ClientNotice.Local.ConnectionUnavailable -> R.string.family_text_couldnt_reach_impo_check_your
        ClientNotice.Local.DeviceRefreshFailed -> R.string.device_request_refresh_failed
        ClientNotice.Local.DeviceUpdateFailed -> R.string.device_request_update_failed
        ClientNotice.Local.DeviceRequestMissing -> R.string.device_request_missing
        ClientNotice.Local.DeviceRequestChanged -> R.string.device_request_changed
        ClientNotice.Local.DeviceOpenRequired -> R.string.device_coordinator_open_impo_on_the_device
        ClientNotice.Local.DeviceAccessRequired -> R.string.device_coordinator_access_is_unavailable_review_this
        ClientNotice.Local.DeviceKeepOpen -> R.string.device_coordinator_keep_impo_open_on_this
        ClientNotice.Local.SavedMessagesUnreadable -> R.string.chat_saved_messages_unreadable
        ClientNotice.Local.SignInTicketMissing -> R.string.sign_in_ticket_missing
        ClientNotice.Local.TooManyUnsentMessages -> R.string.client_notice_too_many_unsent
    })
}
