package ai.impo.data

import org.junit.Assert.*
import org.junit.Test

class QueuedChatGateTest {
    private val chat = Any()

    @Test fun theChatWaitsWhileSignInOrTheProfileRecovers() {
        assertTrue(chatWaitsForAccount(signInRestoring = true, profileOffline = false))
        assertTrue(chatWaitsForAccount(signInRestoring = false, profileOffline = true))
        assertFalse(chatWaitsForAccount(signInRestoring = false, profileOffline = false))
    }

    @Test fun theEndOfRecoveryTriesTheQueuedSend() {
        val offline = QueuedChatGate(chat, waits = true, synced = false)
        assertFalse("still recovering", offline.opensAfter(null))
        assertTrue("the profile reconnected", QueuedChatGate(chat, waits = false, synced = false).opensAfter(offline))
        assertTrue("sign-in came back", QueuedChatGate(chat, false, false).opensAfter(QueuedChatGate(chat, true, false)))
    }

    @Test fun aSyncReconnectOrANewChatTriesItAndNothingElseDoes() {
        val online = QueuedChatGate(chat, waits = false, synced = false)
        assertTrue("sync connected", QueuedChatGate(chat, false, true).opensAfter(online))
        assertFalse("sync dropped", online.opensAfter(QueuedChatGate(chat, false, true)))
        assertFalse("nothing changed", online.opensAfter(online))
        assertTrue("another space's chat", QueuedChatGate(Any(), false, false).opensAfter(online))
        assertTrue("the first state after launch", online.opensAfter(null))
        assertFalse("no chat", QueuedChatGate(null, false, true).opensAfter(online))
    }
}
