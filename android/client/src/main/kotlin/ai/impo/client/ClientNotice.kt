package ai.impo.client

sealed interface ClientNotice {
    data class Server(val text: String) : ClientNotice

    enum class Local : ClientNotice {
        BrowserSessionEnded,
        BrowserOpenFailed,
        BrowserConnectionLost,
        ConnectionUnavailable,
        DeviceRefreshFailed,
        DeviceUpdateFailed,
        DeviceRequestMissing,
        DeviceRequestChanged,
        DeviceOpenRequired,
        DeviceAccessRequired,
        DeviceKeepOpen,
        SavedMessagesUnreadable,
        SignInTicketMissing,
        TooManyUnsentMessages,
    }

    companion object {
        fun from(error: Exception, fallback: Local): ClientNotice = when (error) {
            is ClientNoticeException -> error.notice
            is ApiException -> error.serverMessage?.takeIf { it.isNotBlank() }?.let(::Server) ?: fallback
            else -> fallback
        }
    }
}

class ClientNoticeException(val notice: ClientNotice.Local) : IllegalStateException(notice.name)
