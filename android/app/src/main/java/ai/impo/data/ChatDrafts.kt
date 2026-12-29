package ai.impo.data

import ai.impo.client.MemberMention
import ai.impo.client.ProtocolJson
import ai.impo.nativebridge.ComposerVoice
import ai.impo.ui.QuotedDraft
import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

internal class ChatDrafts(context: Context) {
    private val preferences: SharedPreferences = context.getSharedPreferences("chat_drafts", Context.MODE_PRIVATE)

    fun key(account: Account, composer: String, conversation: String?): String =
        "${prefix(account.baseUrl, account.id)}${account.context?.ownerId ?: "personal"}/$composer/${conversation ?: "main"}"

    fun removeAccount(baseUrl: String, accountId: String) {
        val scope = prefix(baseUrl, accountId)
        val editor = preferences.edit()
        preferences.all.keys.filter { it.startsWith(scope) }.forEach(editor::remove)
        editor.apply()
    }

    private fun prefix(baseUrl: String, accountId: String): String =
        "${SpaceListKey.accountTag(baseUrl, accountId)}/"

    fun text(key: String): String = preferences.getString("$key/text", "").orEmpty()
    fun gadget(key: String): String? = preferences.getString("$key/gadget", null)

    fun file(key: String): String? = preferences.getString("$key/file", null)

    fun members(key: String): List<MemberMention> = preferences.getString("$key/members", null)
        ?.let { runCatching { ProtocolJson.decodeFromString<List<MemberMention>>(it) }.getOrNull() }.orEmpty()

    fun saveMembers(key: String, members: List<MemberMention>) {
        val editor = preferences.edit()
        if (members.isEmpty()) editor.remove("$key/members") else editor.putString("$key/members", ProtocolJson.encodeToString(members))
        editor.apply()
    }

    fun groupText(account: Account, ownerId: String): String =
        text("${prefix(account.baseUrl, account.id)}$ownerId/chat/main")

    fun homeWords(account: Account): String = text(homeKey(account))

    fun saveHomeWords(account: Account, words: String) {
        val key = "${homeKey(account)}/text"
        preferences.edit().run { if (words.isEmpty()) remove(key) else putString(key, words) }.apply()
    }

    fun restoreHomeWords(account: Account) {
        val words = homeWords(account).ifBlank { return }
        val key = key(account.copy(context = null), "chat", null)
        save(key, withSpoken(text(key), words), gadget(key), file(key))
        saveHomeWords(account, "")
    }

    private fun homeKey(account: Account): String = "${prefix(account.baseUrl, account.id)}home/ask/main"

    fun save(key: String, text: String, gadget: String?, file: String?) {
        val editor = preferences.edit()
        if (text.isEmpty()) editor.remove("$key/text") else editor.putString("$key/text", text)
        if (text.isEmpty() || gadget == null) editor.remove("$key/gadget") else editor.putString("$key/gadget", gadget)
        if (file == null) editor.remove("$key/file") else editor.putString("$key/file", file)
        editor.apply()
        changes.update { it + 1 }
    }

    companion object {
        private val changes = MutableStateFlow(0)
        val revision: StateFlow<Int> get() = changes

        fun withSpoken(draft: String, words: String): String =
            QuotedDraft(draft).let { it.withBody(ComposerVoice.draft(it.body, words)) }
    }
}
