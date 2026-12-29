package ai.impo.data

internal fun chatWaitsForAccount(signInRestoring: Boolean, profileOffline: Boolean): Boolean = signInRestoring || profileOffline

internal data class QueuedChatGate(val chat: Any?, val waits: Boolean, val synced: Boolean) {
    fun opensAfter(previous: QueuedChatGate?): Boolean = chat != null && !waits &&
        (previous == null || previous.chat !== chat || previous.waits || synced && !previous.synced)
}
