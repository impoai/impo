package ai.impo.minigames

import ai.impo.client.MiniGameRuntime
import ai.impo.client.PlayableMiniGame
import kotlinx.serialization.json.JsonPrimitive
import java.io.InputStream
import java.net.URI

internal class MiniGamePage(val origin: String, private val game: PlayableMiniGame, private val runtime: () -> ByteArray,
    private val engine: (String) -> InputStream? = { null }, private val launch: () -> String) {
    data class Served(val status: Int, val mime: String, val body: ByteArray, val headers: Map<String, String> = emptyMap()) {
        var stream: InputStream? = null
    }

    private val godot = game.game.runtime == MiniGameRuntime.Godot
    private val localOnly = game.camera || game.faceMotion != null
    private val modules = game.files.keys.filter { it.endsWith(".js") || it.endsWith(".json") }.sorted()

    fun intercept(url: String, method: String, mainFrame: Boolean): Served? {
        val address = runCatching { URI(url) }.getOrNull() ?: return refused
        if ("${address.scheme}://${address.rawAuthority}" != origin) {
            val host = address.host?.trimEnd('.') ?: return refused
            // A page that sees the camera reaches no server.
            if (localOnly || mainFrame || address.rawUserInfo != null || host.endsWith(".invalid", ignoreCase = true)) return refused
            return if (address.scheme == "https" || address.scheme == "wss") null else refused
        }
        val path = address.rawPath.orEmpty()
        if (method != "GET" || address.rawQuery != null || address.rawFragment != null || (mainFrame && path != "/")) return refused
        return when {
            path == "/" -> text(200, "text/html", page(), if (game.game.runtime.value >= 4) CSP.mapValues { (_, value) ->
                val policy = value.replace("connect-src https: wss:", "connect-src $origin https: wss:")
                if (localOnly) policy.replace(" https: wss:;", ";").replace(" https:;", ";")
                else if (godot) policy.replace("script-src 'self'", "script-src 'self' 'wasm-unsafe-eval'") else policy
            }.let { if (game.faceMotion == null) it else it + ("Permissions-Policy" to "camera=(), microphone=()") } else CSP)
            path == "/host.js" -> text(200, JS, HOST)
            path == "/launch.js" -> text(200, JS, "window.__igLaunch = " + launch() + ";\n")
            path == "/runtime.js" -> Served(200, JS, runtime(), COMMON)
            path == "/boot.js" -> text(200, JS, "__igBoot();\n")
            path.startsWith("/m/") -> path.removePrefix("/m/").takeIf { it in modules }?.let { text(200, JS, module(it)) } ?: missing
            (godot || game.tracking != null) && path.startsWith("/engine/") -> path.removePrefix("/engine/").takeIf { it in (if (godot) ENGINE else TRACKING) }?.let { file ->
                engine(file)?.let { bytes -> Served(200, if (file.endsWith(".wasm")) "application/wasm" else if (file.endsWith(".bin")) mime(file) else JS, ByteArray(0), COMMON).apply { stream = bytes } }
            } ?: missing
            path.startsWith("/pack/") -> path.removePrefix("/pack/").takeIf { it !in modules }?.let { file ->
                game.files[file]?.let { Served(200, mime(file), it, COMMON) }
            } ?: missing
            else -> missing
        }
    }

    private fun page(): String = buildString {
        append("<!doctype html><html><head><meta charset=\"utf-8\">")
        append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no,viewport-fit=cover\">")
        append("</head><body><canvas id=\"screen\"></canvas>")
        append("<script src=\"/host.js\"></script><script src=\"/launch.js\"></script><script src=\"/runtime.js\"></script>")
        if (godot) append("<script src=\"/engine/godot.js\"></script>")
        else if (game.tracking != null) append("<script src=\"/engine/tracking.js\"></script>")
        for (file in modules) append("<script src=\"/m/").append(file).append("\"></script>")
        append("<script src=\"/boot.js\"></script></body></html>")
    }

    private fun module(file: String): String {
        val source = game.files.getValue(file).decodeToString().removePrefix("﻿")
        val name = JsonPrimitive(file).toString()
        return if (file.endsWith(".json")) "__igDefineJson($name, ${JsonPrimitive(source)});\n"
        else "__igDefine($name, function (require, module, exports, __filename, __dirname) {\n$source\n});\n"
    }

    private fun text(status: Int, mime: String, body: String, extra: Map<String, String> = emptyMap()) =
        Served(status, mime, body.encodeToByteArray(), COMMON + extra)

    companion object {
        private const val JS = "text/javascript"
        private val ENGINE = setOf("godot.js", "godot.wasm", "godot.audio.worklet.js", "godot.audio.position.worklet.js")
        private val TRACKING = setOf("tracking.js", "vision-body.bin", "vision-hand-detector.bin", "vision-hand-landmark.bin")
        private val COMMON = mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff", "Referrer-Policy" to "no-referrer")
        val CSP = mapOf("Content-Security-Policy" to listOf(
            "default-src 'none'", "script-src 'self'", "style-src 'none'", "img-src 'self' data: blob: https:", "media-src 'self' data: blob: https:",
            "font-src 'self' https:", "connect-src https: wss:", "frame-src 'none'", "child-src 'none'", "worker-src 'none'", "object-src 'none'",
            "manifest-src 'none'", "base-uri 'none'", "form-action 'none'", "require-trusted-types-for 'script'", "trusted-types 'none'",
        ).joinToString("; "))
        private val SURFACE = listOf("margin" to "0", "padding" to "0", "width" to "100%", "height" to "100%", "overflow" to "hidden",
            "background" to "transparent", "touch-action" to "none", "-webkit-user-select" to "none", "user-select" to "none",
            "-webkit-touch-callout" to "none", "-webkit-tap-highlight-color" to "transparent", "overscroll-behavior" to "none")
        private val SCREEN = listOf("position" to "fixed", "left" to "0", "top" to "0", "width" to "100%", "height" to "100%", "display" to "block",
            "touch-action" to "none")
        private fun rules(target: String, rules: List<Pair<String, String>>) =
            rules.joinToString("") { (name, value) -> "$target.style.setProperty(${JsonPrimitive(name)},${JsonPrimitive(value)});" }
        val HOST = "'use strict';(function(){" + rules("document.documentElement", SURFACE) + rules("document.body", SURFACE) +
            rules("document.getElementById('screen')", SCREEN) +
            "var refuse=function(){throw new DOMException('Unavailable for catalog games','NotSupportedError');};" +
            "[[window.Element&&Element.prototype,'setHTML'],[window.Element&&Element.prototype,'setHTMLUnsafe']," +
            "[window.ShadowRoot&&ShadowRoot.prototype,'setHTML'],[window.ShadowRoot&&ShadowRoot.prototype,'setHTMLUnsafe']," +
            "[window.Document,'parseHTML'],[window.Document,'parseHTMLUnsafe']].forEach(function(entry){" +
            "if(entry[0]&&entry[1] in entry[0])try{Object.defineProperty(entry[0],entry[1],{value:refuse,writable:false,configurable:false});}catch(e){}" +
            "});})();\n"
        val refused = Served(403, "text/plain", ByteArray(0), COMMON)
        val missing = Served(404, "text/plain", ByteArray(0), COMMON)

        fun mime(path: String): String = when (path.substringAfterLast('.').lowercase()) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            else -> "application/octet-stream"
        }
    }
}
