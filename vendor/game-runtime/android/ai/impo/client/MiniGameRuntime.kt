package ai.impo.client

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

data class MiniGameAsset(val bytes: Int, val type: String)

class GameRuntimeUpdate(val minimum: Int, val installed: MiniGameRuntime = MiniGameRuntime.current) : Exception("MG-RUNTIME") {
    val requiredVersion: String get() = MiniGameRuntime.displayVersion(minimum)
    val currentVersion: String get() = MiniGameRuntime.displayVersion(installed.value)
}

enum class MiniGameRuntime(val value: Int, val sdkVersion: String?) {
    Unsupported(0, null),
    Legacy(1, null), SDK11(2, "1.1"), SDK12(3, "1.2"), SDK13(4, "1.3"), SDK14(5, "1.4"), SDK15(6, "1.5"), SDK20(7, "2.0"), Host21(8, "2.1"), Host22(9, "2.2"), Godot(10, "2.3"), Host24(11, "2.4"), Tilt(13, "2.4+tilt"),
    Host26(16, "2.6"), Host26Tilt(17, "2.6+tilt"),
    Host26Face(18, "2.6+face"), Host26FaceTilt(19, "2.6+face+tilt");

    val supportsTilt: Boolean get() = this == Tilt || this == Host26Tilt || this == Host26FaceTilt
    val supportsFace: Boolean get() = this == Host26Face || this == Host26FaceTilt

    /** Optional capabilities are independent. Combined request profiles are never pack floors. */
    fun acceptsMinimum(minimum: Int): Boolean = when (minimum) {
        12, 14 -> supportsFace
        Tilt.value -> supportsTilt
        Host26.value -> value >= Host26.value
        else -> minimum in 1..minOf(value, Host24.value)
    }

    val packLimit: Int get() = (if (value >= 4) 64 else 8) * 1024 * 1024

    fun supports(minRuntime: Int, packRuntime: Int?): Boolean {
        val profile = packRuntime ?: minRuntime
        return acceptsMinimum(minRuntime) && profile in 1..minRuntime && pack(profile.toLong()) != null &&
            (packRuntime == null || minRuntime >= baseline.value)
    }

    internal fun accepts(config: JsonObject, files: Map<String, ByteArray>): Boolean {
        if (this == Godot) return config.text("requiresSDK") == sdkVersion && config.text("requiresGodot") == "4.6" && "sdkModules" !in config &&
            files.keys.none { it.endsWith(".js") && it != "game.js" } && assets(config, files)?.keys == setOf("assets/game.bin") &&
            files.getValue("assets/game.bin").let { it.size > 4 && it.decodeToString(0, 4) == "GDPC" }
        if (this == Unsupported || value > SDK20.value) return false
        val linked = "godot.js" in files
        val modules = files.keys.filter { it.startsWith("toy12/", true) || it.startsWith("toyNext/", true) }.toSet()
        if (this == Legacy) return "requiresSDK" !in config && "sdkModules" !in config && !linked && modules.isEmpty()
        if (config.text("requiresSDK") != sdkVersion || !linked) return false
        if (this == SDK11) return modules.isEmpty() && "sdkModules" !in config
        val names = (config["sdkModules"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { name -> name.isString }?.content ?: return false } ?: return false
        if (names.size > 256 || "math" !in names || names.toSet().size != names.size || names.any { !Regex("[a-z][a-z0-9]*").matches(it) } ||
            ("random" in names && "licenses/pcg.json" !in files) || "lobby.js" in files || "table-client.js" in files) return false
        val folder = if (this == SDK12) "toy12" else "toyNext"
        if (modules != names.map { "$folder/$it.js" }.toSet()) return false
        return this == SDK12 || (names == names.sorted() && assets(config, files) != null)
    }

    internal fun assets(config: JsonObject, files: Map<String, ByteArray>): Map<String, MiniGameAsset>? {
        if (value < 4) return emptyMap()
        val entries = config["assets"] as? JsonArray ?: return null
        if (entries.size > 96) return null
        val result = linkedMapOf<String, MiniGameAsset>()
        var total = 0
        for (entry in entries) {
            val item = entry as? JsonObject ?: return null
            val path = item.text("path") ?: return null
            val data = files[path] ?: return null
            val bytes = (item["bytes"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
            val type = item.text("type") ?: return null
            if (item.keys != setOf("path", "bytes", "type") || !ASSET.matches(path) || result.containsKey(path) ||
                !validPackAsset(path, data) || bytes != data.size || bytes !in 1..16 * 1024 * 1024 || type != assetType(path)) return null
            result[path] = MiniGameAsset(bytes, type)
            total += bytes
        }
        val code = files.filterKeys { it.endsWith(".js") || it.endsWith(".json") }
        if (result.keys.toList() != result.keys.sorted() || total > 48 * 1024 * 1024 ||
            code.values.any { it.size > 1024 * 1024 || runCatching { it.decodeToString(throwOnInvalidSequence = true) }.isFailure } ||
            code.values.sumOf { it.size.toLong() } > 8 * 1024 * 1024 || files.keys != code.keys + result.keys) return null
        return result
    }

    companion object {
        val baseline = SDK20
        @Volatile private var tiltAvailable = false
        @Volatile private var trackingAvailable = false
        @Volatile private var faceAvailable = false
        val current get() = when {
            trackingAvailable && faceAvailable -> if (tiltAvailable) Host26FaceTilt else Host26Face
            trackingAvailable -> if (tiltAvailable) Host26Tilt else Host26
            tiltAvailable -> Tilt
            else -> Host24
        }
        /** Called by the native adapter after checking the device and local backend. */
        fun enableFaceMotion() { faceAvailable = true }
        /** The app calls this once when the phone has a gyroscope. */
        fun enableTilt() { tiltAvailable = true }
        /** The app calls this once when its assets hold `minigames/tracking`. */
        fun enableTracking() { trackingAvailable = true }
        fun pack(profile: Long): MiniGameRuntime? = entries.find { it.value.toLong() == profile && (it.value in 1..SDK20.value || it == Godot) }
        fun displayVersion(revision: Int): String = if (revision == Legacy.value) "1.0"
            else entries.find { it.value == revision }?.sdkVersion ?: "r$revision"
        private val ASSET = Regex("""assets/(?:[a-z0-9_-]+/)*[a-z0-9_-]+\.(?:png|jpg|jpeg|webp|wav|mp3|bin)""")
        fun assetType(path: String): String = when (path.substringAfterLast('.')) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "wav" -> "audio/wav"
            "mp3" -> "audio/mpeg"
            else -> "application/octet-stream"
        }
        private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}
