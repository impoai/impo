package ai.impo.ui

import ai.impo.client.RewindAudio
import ai.impo.nativebridge.NativeBridge

private const val LEGACY_FREE_LIMIT = 3600L

internal data class RewindStartChoice(val lengthSeconds: Long, val audio: String)

internal fun rewindStartDefaults(savedLength: Long?, profileAudio: String?, pro: Boolean): RewindStartChoice {
    val length = savedLength?.takeIf { it in NativeBridge.sessionLengthSeconds } ?: 3600L
    return RewindStartChoice(if (pro) length else minOf(length, LEGACY_FREE_LIMIT),
        profileAudio?.takeIf { it in RewindAudio.all } ?: RewindAudio.KEEP)
}

internal fun rewindAudioNeedsSave(chosen: String, profileAudio: String?) = chosen != profileAudio

internal fun rewindAudioToSave(chosen: String, profileAudio: String?, confirmed: Boolean = true): String? =
    chosen.takeIf { !confirmed || rewindAudioNeedsSave(it, profileAudio) }
