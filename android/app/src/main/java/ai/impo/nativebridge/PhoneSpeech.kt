package ai.impo.nativebridge

import android.os.Build
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.*
import java.io.File
import java.util.Locale
import kotlinx.coroutines.*

internal enum class SpeechModel { CHECKING, READY, DOWNLOAD, INSTALLING, UNSUPPORTED, ERROR }

internal object PhoneSpeech {
    val languages = listOf("en-US", "cmn-Hans-CN", "cmn-Hant-TW", "ja-JP", "ko-KR", "es-ES",
        "de-DE", "fr-FR", "hi-IN", "it-IT", "pl-PL", "pt-BR", "ru-RU", "tr-TR", "vi-VN")

    fun defaultLanguage(locale: Locale): String = when (locale.language) {
        "zh", "cmn" -> if (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO")) languages[2] else languages[1]
        else -> languages.firstOrNull { it.substringBefore('-') == locale.language } ?: languages.first()
    }

    private fun client(language: String): SpeechRecognizer {
        require(language in languages)
        return SpeechRecognition.getClient(speechRecognizerOptions {
            locale = Locale.forLanguageTag(language)
            preferredMode = SpeechRecognizerOptions.Mode.MODE_BASIC
        })
    }

    private suspend fun status(engine: SpeechRecognizer): SpeechModel = when (withTimeout(20_000) { engine.checkStatus() }) {
        FeatureStatus.AVAILABLE -> SpeechModel.READY
        FeatureStatus.DOWNLOADABLE -> SpeechModel.DOWNLOAD
        FeatureStatus.DOWNLOADING -> SpeechModel.INSTALLING
        else -> SpeechModel.UNSUPPORTED
    }

    suspend fun install(language: String): SpeechModel =
        NativeBridge.scope.async { model(language, install = true) }.await()

    suspend fun model(language: String): SpeechModel = model(language, install = false)

    private suspend fun model(language: String, install: Boolean): SpeechModel = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 31) return@withContext SpeechModel.UNSUPPORTED
        try {
            val engine = client(language)
            try {
                val before = status(engine)
                if (!install || before != SpeechModel.DOWNLOAD) return@withContext before
                withTimeout(30 * 60_000L) {
                    engine.download().collect { check(it !is DownloadStatus.DownloadFailed) }
                }
                status(engine)
            } finally {
                engine.close()
            }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            SpeechModel.ERROR
        } catch (_: LinkageError) {
            SpeechModel.UNSUPPORTED
        }
    }

    suspend fun recognize(language: String, file: File): String = withTimeout(150_000) {
        check(file.isFile && file.length() > 0 && Build.VERSION.SDK_INT >= 31)
        val engine = client(language)
        try {
            check(status(engine) == SpeechModel.READY)
            val source = AudioSource.fromFile(file)
            try {
                val request = speechRecognizerRequest { audioSource = source }
                val lines = mutableListOf<String>()
                var completed = false
                var provisional = false
                engine.startRecognition(request).collect { event ->
                    when (event) {
                        is SpeechRecognizerResponse.FinalTextResponse -> {
                            provisional = false
                            event.text.trim().takeIf { it.isNotEmpty() }?.let(lines::add)
                        }
                        is SpeechRecognizerResponse.PartialTextResponse -> provisional = true
                        is SpeechRecognizerResponse.ErrorResponse -> error("File transcription failed")
                        is SpeechRecognizerResponse.CompletedResponse -> completed = true
                        else -> Unit
                    }
                }
                check(completed && !provisional)
                lines.joinToString("\n")
            } finally {
                source.close()
            }
        } finally {
            engine.close()
        }
    }
}
