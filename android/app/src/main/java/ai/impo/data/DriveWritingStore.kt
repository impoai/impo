package ai.impo.data

import ai.impo.client.ApiException
import ai.impo.client.DriveTextRefusal
import ai.impo.client.DriveWriting
import ai.impo.client.ImpoClient
import ai.impo.client.ProtocolException
import ai.impo.client.ProtocolJson
import ai.impo.client.createDriveDocument
import ai.impo.client.replaceDriveText
import ai.impo.client.saveDriveText
import android.util.AtomicFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File

internal data class DriveWritingSpace(val account: String, val owner: String?) {
    companion object {
        fun of(account: Account) = DriveWritingSpace(SpaceListKey.accountTag(account.baseUrl, account.id), account.context?.ownerId?.lowercase())
    }
}

internal class DriveWritingStore(private val root: File) {
    @Serializable private data class Stored(val owner: String?, val writing: DriveWriting)
    private val loaded = mutableSetOf<String>()
    private val mutable = MutableStateFlow<Map<DriveWritingSpace, Map<String, DriveWriting>>>(emptyMap())
    val state = mutable.asStateFlow()
    private val active = MutableStateFlow<Set<Pair<DriveWritingSpace, String>>>(emptySet())
    val saving = active.asStateFlow()

    fun restore(account: String) {
        if (!loaded.add(account)) return
        val entries = mutable.value.toMutableMap()
        for (file in directory(account).listFiles().orEmpty().filter { it.extension == "json" }) {
            val stored = runCatching { ProtocolJson.decodeFromString<Stored>(String(AtomicFile(file).readFully(), Charsets.UTF_8)) }.getOrNull() ?: continue
            val space = DriveWritingSpace(account, stored.owner)
            entries[space] = entries[space].orEmpty() + (stored.writing.key to stored.writing)
        }
        mutable.value = entries
    }

    fun item(space: DriveWritingSpace, key: String): DriveWriting? =
        mutable.value[space]?.let { it[key] ?: it.values.firstOrNull { writing -> writing.itemId == key } }

    fun put(space: DriveWritingSpace, entry: DriveWriting) {
        restore(space.account)
        if (mutable.value[space]?.get(entry.key) == entry) return
        val dir = directory(space.account)
        val target = AtomicFile(File(dir, DriveWriting.hash("${space.owner.orEmpty()}|${entry.key}") + ".json"))
        if (entry.empty) target.delete()
        else {
            check(dir.isDirectory || dir.mkdirs())
            val bytes = ProtocolJson.encodeToString(Stored(space.owner, entry)).toByteArray(Charsets.UTF_8)
            val output = target.startWrite()
            try {
                output.write(bytes)
                target.finishWrite(output)
            } catch (failure: Exception) {
                target.failWrite(output)
                throw failure
            }
        }
        mutable.update {
            val entries = it[space].orEmpty()
            it + (space to if (entry.empty) entries - entry.key else entries + (entry.key to entry))
        }
    }

    fun removeAccount(account: String) {
        loaded.remove(account)
        mutable.update { entries -> entries.filterKeys { it.account != account } }
        directory(account).deleteRecursively()
    }

    fun drain(account: String, scope: CoroutineScope, client: (String?) -> ImpoClient, current: () -> Boolean,
        changed: (DriveWritingSpace) -> Unit) {
        restore(account)
        for ((space, entries) in mutable.value) {
            if (space.account != account) continue
            for (entry in entries.values) {
                val key = space to entry.key
                if (!entry.canSend || key in active.value) continue
                active.update { it + key }
                scope.launch {
                    try {
                        val api = client(space.owner)
                        while (current()) {
                            val before = item(space, entry.key)?.takeIf { it.canSend } ?: break
                            val sent = before.sending ?: break
                            val answer = try {
                                val base = before.base
                                val replacement = sent.replacementBase
                                val receipt = when {
                                    base == null -> {
                                        val created = api.createDriveDocument(before.itemId, before.name, sent.text, before.parentId)
                                        val version = created.currentVersion ?: throw ProtocolException("Missing document version")
                                        version to null
                                    }
                                    replacement != null -> api.replaceDriveText(before.itemId, sent.id, replacement, sent.text).let { it.version to it.text }
                                    else -> api.saveDriveText(before.itemId, sent.id, base.versionId, base.sha256, sent.text).let { it.version to it.text }
                                }
                                SaveAnswer.Saved(receipt.first, receipt.second)
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (error: ApiException) {
                                when {
                                    error.code == "drive_version_conflict" -> SaveAnswer.Refused(DriveTextRefusal(error.serverMessage, error.currentDriveVersion))
                                    error.statusCode == 404 -> SaveAnswer.Gone
                                    error.retryable || error.statusCode !in 400..499 || error.statusCode in setOf(401, 408, 425, 429) -> break
                                    else -> SaveAnswer.Refused(DriveTextRefusal(error.serverMessage))
                                }
                            } catch (_: Exception) { break }
                            if (!current()) break
                            val latest = item(space, entry.key)?.takeIf { it.sending == sent && it.itemId == before.itemId } ?: break
                            val next = when (answer) {
                                is SaveAnswer.Saved -> latest.accepted(answer.version, answer.text)
                                SaveAnswer.Gone -> latest.gone()
                                is SaveAnswer.Refused -> latest.refused(answer.reason)
                            }
                            if (runCatching { put(space, next) }.isFailure) break
                            if (answer is SaveAnswer.Saved) changed(space)
                        }
                    } finally {
                        active.update { it - key }
                    }
                }
            }
        }
    }

    private fun directory(account: String) = File(root, DriveWriting.hash(account))

    private sealed interface SaveAnswer {
        data class Saved(val version: ai.impo.client.DriveVersion, val text: String?) : SaveAnswer
        data class Refused(val reason: DriveTextRefusal) : SaveAnswer
        data object Gone : SaveAnswer
    }
}
