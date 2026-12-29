package ai.impo.minigames

import ai.impo.ImpoApplication
import ai.impo.client.IMPO_GAME_HOST
import ai.impo.client.MiniGameLink
import ai.impo.client.MiniGameStore
import ai.impo.client.PlayableMiniGame
import ai.impo.client.miniGameSource
import ai.impo.client.resolveToymix
import ai.impo.data.Account
import ai.impo.data.ApiTransport
import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

internal object MiniGameHub {
    private var shared: Pair<String, MiniGameStore>? = null
    private var cards: Pair<String, ToymixCards>? = null
    private var handed: PlayableMiniGame? = null
    @Volatile private var device: UUID? = null
    val chat = MiniGameChat()

    fun store(context: Context, account: Account): MiniGameStore = synchronized(this) {
        shared?.takeIf { it.first == account.requestScope }?.second ?: run {
            val app = context.applicationContext as ImpoApplication
            val source = ApiTransport.client(account.baseUrl, app.auth.miniGameTokens(account)).miniGameSource(runtime = IMPO_GAME_HOST)
            MiniGameStore(File(app.noBackupFilesDir, "mini-games/catalog"), source).also { shared = account.requestScope to it }
        }
    }

    fun cards(context: Context, account: Account): ToymixCards = synchronized(this) {
        cards?.takeIf { it.first == account.requestScope }?.second ?: run {
            val app = context.applicationContext as ImpoApplication
            val client = ApiTransport.client(account.baseUrl, app.auth.miniGameTokens(account))
            val made = ToymixCards(app.scope) { client.resolveToymix(it) }
            cards?.second?.clear()
            cards = account.requestScope to made
            app.scope.launch {
                app.auth.state.first { it.account?.requestScope != account.requestScope }
                synchronized(MiniGameHub) { if (cards?.second === made) cards = null }
                made.clear()
            }
            app.scope.launch(Dispatchers.IO) { MiniGameStore.removeSavedLists(File(app.noBackupFilesDir, "mini-games/catalog")) }
            made
        }
    }

    fun hand(playable: PlayableMiniGame) = synchronized(this) { handed = playable }

    fun take(id: String, version: Int): PlayableMiniGame? = synchronized(this) {
        handed.also { handed = null }?.takeIf { it.game.id == id && it.game.version == version }
    }

    fun installation(context: Context): UUID = device ?: synchronized(this) {
        device ?: run {
            val file = File(context.applicationContext.noBackupFilesDir, "mini-games/installation")
            runCatching { UUID.fromString(file.readText().trim()) }.getOrNull() ?: UUID.randomUUID().also { made ->
                file.parentFile?.mkdirs()
                val temporary = File(file.parentFile, file.name + ".tmp")
                temporary.writeText(made.toString())
                if (!temporary.renameTo(file)) temporary.delete()
            }
        }.also { device = it }
    }
}

internal val miniGameMessageId = Regex("""[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}""")

@Stable internal class MiniGameChat {
    private var expired by mutableStateOf<Set<String>>(emptySet())
    private var outdated by mutableStateOf<Set<String>>(emptySet())

    fun needsUpdate(messageId: String): Boolean = messageId in outdated

    fun canOpen(link: MiniGameLink, messageId: String): Boolean =
        link.version == 1 && miniGameMessageId.matches(messageId) && messageId !in expired && messageId !in outdated && !link.game.startsWith("u-")

    fun expire(messageId: String) {
        expired = expired + messageId
    }

    fun requireUpdate(messageId: String) {
        outdated = outdated + messageId
    }
}
