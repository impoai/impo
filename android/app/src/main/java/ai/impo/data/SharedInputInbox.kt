package ai.impo.data

import ai.impo.client.ProtocolJson
import ai.impo.nativebridge.atomicWrite
import ai.impo.client.VideoSendRules
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

internal class SharedInputInbox(private val root: File) {
    @Serializable private data class FileInfo(val name: String, val type: String, val size: Long)
    @Serializable private data class Item(
        val id: String, val createdAt: Long, val origin: String?, val text: String, val files: List<FileInfo>,
        val problem: String?, val space: String? = null,
    )

    fun stage(input: SharedInput, origin: String?) {
        val id = UUID.randomUUID().toString()
        val item = Item(id, System.currentTimeMillis(), origin, input.text, input.files.map { FileInfo(it.name, it.type, it.source?.length() ?: it.bytes.size.toLong()) }, input.problem)
        try {
            input.files.forEachIndexed { index, file -> file.source?.let { moveFile(it, bytes(id, index)) } ?: atomicWrite(bytes(id, index), file.bytes) }
            save(item)
        } catch (error: Exception) {
            directory(id).deleteRecursively()
            input.files.forEach { it.source?.delete() }
            throw error
        }
    }

    fun next(origin: String): SharedInput? {
        for (item in items().filter { it.origin == origin || it.origin == null }.sortedWith(compareBy(Item::createdAt, Item::id))) {
            val files = runCatching {
                item.files.mapIndexed { index, info ->
                    val source = bytes(item.id, index)
                    if (source.length() != info.size) throw IOException("A shared file is missing")
                    if (VideoSendRules.isVideo(info.type) || info.size > 1024 * 1024) SharedFile(info.name, info.type, ByteArray(0), source = source)
                    else SharedFile(info.name, info.type, source.readBytes())
                }
            }.getOrNull() ?: continue
            if (item.origin == null) save(item.copy(origin = origin))
            return SharedInput(item.text, files, item.problem, item.space, inboxId = item.id)
        }
        return null
    }

    fun choose(id: String, space: String) {
        val item = read(directory(id)) ?: throw IOException("Shared input is missing")
        save(item.copy(space = space))
    }

    fun remove(id: String) {
        val folder = directory(id)
        val metadata = File(folder, "item.json")
        if (metadata.exists() && !metadata.delete()) throw IOException("Could not remove shared input")
        folder.deleteRecursively()
    }

    fun clearAccount(origin: String) { items().filter { it.origin == origin }.forEach { remove(it.id) } }

    private fun directory(id: String): File = File(root, UUID.fromString(id).toString())
    private fun bytes(id: String, index: Int) = File(directory(id), "$index.bin")
    private fun save(item: Item) = atomicWrite(File(directory(item.id), "item.json"), ProtocolJson.encodeToString(item).toByteArray())
    private fun items() = root.listFiles().orEmpty().mapNotNull(::read)
    private fun read(directory: File): Item? = runCatching {
        ProtocolJson.decodeFromString<Item>(File(directory, "item.json").readText()).takeIf { it.id == directory.name }
    }.getOrNull()
}
