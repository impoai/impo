package ai.impo.ui

import ai.impo.appString
import ai.impo.R
import ai.impo.client.EchoNoteSource
import ai.impo.client.EchoSession

/** Batch-local labels do not identify the same voice across an unfinished session. */
internal fun speakerName(source: EchoNoteSource, session: EchoSession?): String {
    val label = session?.speakerLabels?.items?.firstOrNull { it.speaker == source.speaker }
    source.speakerName?.let { return it }
    label?.name?.let { return it }
    if (source.isSelf) return appString(R.string.common_you)
    val speaker = source.speaker
    if (session?.speakers?.status != "done" || speaker == null || speaker == "S?") return appString(R.string.rewind_speaker_unknown_speaker)
    label?.displayName?.let { return it }
    val digits = if (speaker.startsWith("S")) speaker.drop(1) else speaker.substringAfterLast(':')
    val index = digits.toLongOrNull()?.takeIf { it >= 0 && it < Long.MAX_VALUE && digits.all(Char::isDigit) }
    return index?.let { appString(R.string.rewind_speaker_speaker_1_s, it + 1) } ?: appString(R.string.rewind_speaker_unknown_speaker)
}
