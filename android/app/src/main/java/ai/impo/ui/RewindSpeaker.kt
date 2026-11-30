package ai.impo.ui

import ai.impo.client.EchoNoteSource
import ai.impo.client.EchoSession

/** Batch-local labels do not identify the same voice across an unfinished session. */
internal fun speakerName(source: EchoNoteSource, session: EchoSession?): String {
    val label = session?.speakerLabels?.items?.firstOrNull { it.speaker == source.speaker }
    source.speakerName?.let { return it }
    label?.name?.let { return it }
    if (source.isSelf) return "You"
    val speaker = source.speaker
    if (session?.speakers?.status != "done" || speaker == null || speaker == "S?") return "Unknown speaker"
    label?.displayName?.let { return it }
    val digits = if (speaker.startsWith("S")) speaker.drop(1) else speaker.substringAfterLast(':')
    val index = digits.toLongOrNull()?.takeIf { it >= 0 && it < Long.MAX_VALUE && digits.all(Char::isDigit) }
    return index?.let { "Speaker ${it + 1}" } ?: "Unknown speaker"
}
