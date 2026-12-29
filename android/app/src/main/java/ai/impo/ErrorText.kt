package ai.impo

import ai.impo.client.ApiException
import ai.impo.client.ClientNoticeException
import java.io.IOException
import kotlinx.serialization.SerializationException

internal fun Throwable.userText(fallback: String): String = when (this) {
    is ClientNoticeException -> notice.text()
    is ApiException -> serverMessage?.takeIf { it.isNotBlank() } ?: fallback
    is IOException, is SerializationException -> fallback
    else -> message?.takeIf { it.isNotBlank() } ?: fallback
}
