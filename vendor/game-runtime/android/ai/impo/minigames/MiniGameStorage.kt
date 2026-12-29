package ai.impo.minigames

import ai.impo.client.MiniGameVerifier
import ai.impo.client.ProtocolJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors

/** [failed] runs on the writer thread, at most once, when progress could not be written. The device is usually full. */
internal class MiniGameStorage(private val root: File, appId: String, previousAppId: String? = null, private val failed: (() -> Unit)? = null) {
    private fun path(id: String) = File(root, MiniGameVerifier.sha256Hex(id.encodeToByteArray()) + ".json")
    private val file = path(appId)
    private val previous = previousAppId?.let(::path)
    private val values = LinkedHashMap<String, String>()
    private var loaded = false
    /** Belongs to [writer]. */
    private var reported = false

    fun snapshot(): Map<String, String> = synchronized(values) {
        if (!loaded) {
            loaded = true
            val legacy = previous
            if (legacy != null && !file.exists() && legacy.isFile) {
                runCatching { Files.move(legacy.toPath(), file.toPath()) }
            }
            runCatching {
                val source = if (!file.exists() && legacy != null) legacy else file
                if (source.isFile && source.length() <= LIMIT * 2) (ProtocolJson.parseToJsonElement(source.readText()) as JsonObject).forEach { (key, value) ->
                    (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { values[key] = it }
                }
            }
            if (encoded().encodeToByteArray().size > LIMIT) values.clear()
        }
        LinkedHashMap(values)
    }

    fun apply(op: String, key: String?, value: String?): Boolean = synchronized(values) {
        snapshot()
        val before = LinkedHashMap(values)
        when (op) {
            "set" -> {
                if (key == null || value == null || key.isEmpty() || key.length > 1024 || value.encodeToByteArray().size > 1024 * 1024) return false
                values[key] = value
            }
            "remove" -> if (key == null || values.remove(key) == null) return false
            "clear" -> values.clear()
            else -> return false
        }
        val copy = encoded()
        if (copy.encodeToByteArray().size > LIMIT) {
            values.clear()
            values.putAll(before)
            return false
        }
        writer.execute { write(copy) }
        true
    }

    fun flush() = writer.submit {}.get()

    private fun encoded() = JsonObject(values.mapValues { JsonPrimitive(it.value) }).toString()

    private fun write(text: String) {
        runCatching {
            root.mkdirs()
            val temporary = File(root, file.name + ".tmp")
            temporary.writeText(text)
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }.onFailure {
            if (!reported) {
                reported = true
                failed?.invoke()
            }
        }
    }

    companion object {
        const val LIMIT = 10L * 1024 * 1024
        private val writer = Executors.newSingleThreadExecutor()

        fun root(dataDir: File) = File(dataDir, "mini-games/storage")
    }
}
