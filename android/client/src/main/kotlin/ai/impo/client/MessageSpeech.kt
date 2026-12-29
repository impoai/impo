package ai.impo.client

import kotlinx.serialization.Serializable

/** A short-lived link to a reply read aloud (`contracts/message-actions.md`). [url] is relative to the API origin. */
@Serializable data class MessageSpeech(val url: String, val mimeType: String, val expiresAt: String)

/** What a reply's Turn used, present only for admins (`contracts/message-actions.md`). */
@Serializable data class MessageUsage(
    val model: String? = null, val inputTokens: Long = 0, val cachedInputTokens: Long = 0,
    val outputTokens: Long = 0, val reasoningTokens: Long = 0, val credits: Long? = null, val costUsd: Double? = null,
) {
    /** One line, e.g. `gpt-5.6-luna · 12.4k in (10.1k cached) · 850 out (120 reasoning) · 3 credits · $0.03`. */
    val summary: String get() = buildList {
        model?.takeIf { it.isNotBlank() }?.let(::add)
        add("${compactCount(inputTokens)} in" + if (cachedInputTokens > 0) " (${compactCount(cachedInputTokens)} cached)" else "")
        add("${compactCount(outputTokens)} out" + if (reasoningTokens > 0) " (${compactCount(reasoningTokens)} reasoning)" else "")
        credits?.let { credits ->
            add("$credits ${if (credits == 1L) "credit" else "credits"}")
            add("$" + String.format(java.util.Locale.ROOT, "%.2f", costUsd ?: (credits / 100.0)))
        }
    }.joinToString(" · ")
}

/** The run that wrote a reply (`contracts/message-actions.md`, Trace); [turnId] is null when Rebyte never accepted it. */
@Serializable data class MessageTrace(val turnId: String? = null, val submissionId: String) {
    /** The id copied from the trace line: the Rebyte Turn id, or the submission id when there is none. */
    val copyValue: String get() = turnId?.takeIf { it.isNotBlank() } ?: submissionId
}

/** 850, 12.4k, 3.2M: one decimal from a thousand. */
fun compactCount(value: Long): String {
    fun scaled(divisor: Double, unit: String) = String.format(java.util.Locale.ROOT, "%.1f", value / divisor) + unit
    return when {
        value >= 999_950 -> scaled(1_000_000.0, "M")
        value >= 1_000 -> scaled(1_000.0, "k")
        else -> value.toString()
    }
}
