package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.ClientAction
import ai.impo.client.LiveChoice
import ai.impo.client.TraceLine
import ai.impo.client.RewindTranscriptionUsage
import java.util.Locale

internal val LiveChoice.notice: String? get() = when (this) {
    LiveChoice.NonePaired -> appString(R.string.live_choice_none_paired)
    LiveChoice.NoneOnline -> appString(R.string.live_choice_none_online)
    else -> null
}

internal val ClientAction.title: String get() = appString(when {
    capability == "impo_navigate" -> R.string.client_action_get_directions
    isVideo -> R.string.client_action_open_video
    else -> R.string.client_action_open_link
})

internal val TraceLine.label: String get() = when (kind) {
    TraceLine.Kind.Turn, TraceLine.Kind.Awaiting -> id
    TraceLine.Kind.NotSent -> appString(R.string.message_trace_not_sent, id)
    TraceLine.Kind.MessageId -> appString(R.string.message_trace_message_id, id)
}

internal fun vaultSignInMessage(website: String): String = appString(R.string.vault_sign_in_message, website)

internal val RewindTranscriptionUsage.displayText: String get() {
    if (coverage == "unavailable") return appString(R.string.rewind_transcription_audio_unavailable_for_this)
    fun minutes(value: Long) = "%.2f".format(Locale.ROOT, value / 60_000.0)
    val earlier = if (speakerMilliseconds > 0) appString(R.string.rewind_usage_earlier, minutes(realtimeMilliseconds), minutes(speakerMilliseconds)) else ""
    return buildList {
        add(appString(R.string.rewind_usage_confirmed, minutes(confirmedMilliseconds), earlier, confirmedRequests))
        if (coverage == "partial") add(appString(R.string.rewind_usage_partial))
        if (unconfirmedRequests > 0) add(appString(R.string.rewind_usage_unconfirmed, minutes(unconfirmedMilliseconds), unconfirmedRequests))
        if (unmeasuredRequests > 0) add(appString(R.string.rewind_usage_unmeasured, unmeasuredRequests))
        if (rejectedRequests > 0) add(appString(R.string.rewind_usage_rejected, rejectedRequests))
        if (models.isNotEmpty()) add(models.joinToString(", "))
    }.joinToString(" · ")
}
