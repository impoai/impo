package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.text
import ai.impo.client.ConversationState
import ai.impo.client.ReplyEnd
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// Auto read (contracts/message-actions.md, Auto read (Main Chat)): a speaker switch at the right end of Main Chat's
// top bar. On, each reply to a message the person sends from this device is read aloud as soon as it finishes.

/** Where the switch keeps its value: SharedPreferences on the device. */
internal interface AutoReadStore {
    fun load(): Boolean
    fun save(on: Boolean)
}

/** Per device as `chat.autoRead`, default off; it survives sign-out and switching between Personal and a Family. */
internal class AutoReadSwitch(private val store: AutoReadStore) {
    private val mutable = MutableStateFlow(store.load())
    val on: StateFlow<Boolean> = mutable
    fun set(on: Boolean) { mutable.value = on; store.save(on) }

    /** A tap on the switch; returns the brief notice. Turning it on reads nothing already on screen; off stops a reply that is reading. */
    fun toggle(stopReading: () -> Unit): String {
        val on = !mutable.value
        set(on)
        if (!on) stopReading()
        return if (on) OnNotice else OffNotice
    }

    companion object {
        const val Key = "chat.autoRead"
        val OnNotice get() = appString(R.string.auto_read_on)
        val OffNotice get() = appString(R.string.auto_read_off)
        @Volatile private var device: AutoReadSwitch? = null
        /** The device's switch, shared by every Main Chat. */
        fun of(context: Context): AutoReadSwitch = device ?: synchronized(this) {
            device ?: AutoReadSwitch(PreferenceAutoReadStore(context.applicationContext)).also { device = it }
        }
    }
}

private class PreferenceAutoReadStore(context: Context) : AutoReadStore {
    private val preferences = context.getSharedPreferences("impo.chat", Context.MODE_PRIVATE)
    override fun load() = preferences.getBoolean(AutoReadSwitch.Key, false)
    override fun save(on: Boolean) { preferences.edit().putBoolean(AutoReadSwitch.Key, on).apply() }
}

/**
 * One Main Chat's Auto read. [observe] sees every state of the conversation, also while another tab is in
 * front; [inFront] says whether Main Chat is on screen with the app in the foreground at that moment (a Call
 * is its own screen, so it is never in front during one). [read] starts the automatic read of a reply, exactly
 * as its Read aloud button would.
 */
internal class MainChatAutoRead(
    private val switch: AutoReadSwitch,
    private val inFront: () -> Boolean,
    private val read: (messageId: String) -> Unit,
) {
    private var started = false
    private var lastEnd: ReplyEnd? = null

    /** The first state is what was there when Main Chat opened: nothing in it is read. */
    fun observe(state: ConversationState) {
        val end = state.replyEnded
        if (!started) { started = true; lastEnd = end; return }
        if (end == null || end == lastEnd) return
        lastEnd = end
        if (switch.on.value && inFront() && autoReadable(end, state)) read(end.messageId)
    }
}

/** A finished, not failed reply to this device's own message, with text: the reply whose action row shows Read aloud. */
internal fun autoReadable(end: ReplyEnd, state: ConversationState): Boolean {
    if (end.failed || !end.sentHere) return false
    val reply = state.messages.lastOrNull { it.id == end.messageId } ?: return false
    return reply.role == "assistant" && reply.status == "completed" && reply.text.isNotBlank()
}
