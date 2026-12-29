package ai.impo.minigames

import ai.impo.AppLocale
import ai.impo.client.ToymixAnswer
import ai.impo.client.ToymixCard
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Stable internal class ToymixCards(private val scope: CoroutineScope, private val resolve: suspend (String) -> ToymixAnswer) {
    private data class Key(val game: String, val language: String)
    private class Entry(val answer: ToymixAnswer, val received: Long) {
        fun age(now: Long) = (now - received) / 1000
    }

    private val entries = mutableStateMapOf<Key, Entry>()
    private val used = HashMap<Key, Long>()
    private val failed = HashMap<Key, Long>()
    private val requests = HashMap<Key, Job>()
    private var closed = false

    fun card(game: String): ToymixCard? =
        entries[key(game)]?.takeIf { it.age(SystemClock.elapsedRealtime()) < it.answer.keep }?.answer?.card

    suspend fun watch(games: List<String>) = withContext(Dispatchers.Main.immediate) {
        while (true) {
            games.mapNotNull(::request).forEach { it.join() }
            val now = SystemClock.elapsedRealtime()
            val wait = games.mapNotNull { game ->
                entries[key(game)]?.takeIf { it.answer.card != null }?.let { maxOf(RETRY_SECONDS, it.answer.fresh - it.age(now)) }
            }.minOrNull() ?: break
            delay(wait * 1000)
        }
    }

    fun forget(game: String) {
        val key = key(game)
        requests.remove(key)?.cancel()
        entries.remove(key)
    }

    fun clear() {
        closed = true
        requests.values.forEach { it.cancel() }
        requests.clear()
        entries.clear()
        used.clear()
        failed.clear()
    }

    private fun key(game: String) = Key(game, AppLocale.catalog.locale.toLanguageTag())

    private fun request(game: String): Job? {
        if (closed) return null
        val key = key(game)
        val now = SystemClock.elapsedRealtime()
        used[key] = now
        entries[key]?.let { if (it.age(now) < it.answer.fresh) return null }
        failed[key]?.let { if (now - it < RETRY_SECONDS * 1000) return null }
        requests[key]?.let { return it }
        val job = scope.launch(Dispatchers.Main) {
            val answer = try {
                resolve(game)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            requests.remove(key)
            val received = SystemClock.elapsedRealtime()
            if (answer != null) {
                failed.remove(key)
                entries[key] = Entry(answer, received)
                trim()
            } else {
                failed[key] = received
                entries[key]?.let { if (it.age(received) >= it.answer.keep) entries.remove(key) }
            }
        }
        requests[key] = job
        return job
    }

    private fun trim() {
        val extra = entries.size - LIMIT
        if (extra > 0) entries.keys.sortedBy { used[it] ?: 0 }.take(extra).forEach(entries::remove)
        if (used.size > LIMIT * 2) used.keys.retainAll(entries.keys.toSet())
        if (failed.size > LIMIT) failed.clear()
    }

    companion object {
        const val MESSAGE_LIMIT = 6
        private const val LIMIT = 200
        private const val RETRY_SECONDS = 30L
    }
}

@Composable internal fun WatchToymixCards(cards: ToymixCards, games: List<String>) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(cards, games, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { cards.watch(games) }
    }
}
