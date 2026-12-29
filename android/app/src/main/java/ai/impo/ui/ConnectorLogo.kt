package ai.impo.ui

import ai.impo.client.Connector
import ai.impo.client.NetworkTraffic
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.caverock.androidsvg.SVG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

private val connectorColors = listOf(
    Color(0xFF365E47), Color(0xFF355783), Color(0xFF694B82), Color(0xFF8A4C51),
    Color(0xFF7B522A), Color(0xFF326366), Color(0xFF664D43), Color(0xFF4E586C),
)

internal fun connectorColorIndex(toolkit: String): Int {
    var hash = 2_166_136_261u
    toolkit.lowercase().encodeToByteArray().forEach { hash = (hash xor it.toUByte().toUInt()) * 16_777_619u }
    return (hash % connectorColors.size.toUInt()).toInt()
}

@Composable internal fun ConnectorLogo(connector: Connector, size: Int) {
    ConnectorLogo(connector.toolkit, connector.name, connector.logoURL, size)
}

@Composable internal fun ConnectorLogo(toolkit: String, name: String, logoUrl: String?, size: Int) {
    val context = LocalContext.current
    var bitmap by remember(logoUrl) { mutableStateOf(ConnectorLogos.kept(logoUrl)) }
    LaunchedEffect(logoUrl) {
        if (bitmap == null && logoUrl != null) bitmap = ConnectorLogos.load(context.applicationContext, logoUrl)
    }
    val photo = bitmap
    val shape = RoundedCornerShape((size * .3f).dp)
    Box(Modifier.size(size.dp).clip(shape).background(if (photo == null) connectorColors[connectorColorIndex(toolkit)] else Color.White)
        .border(1.dp, Border, shape), contentAlignment = Alignment.Center) {
        if (photo != null) {
            Image(remember(photo) { photo.asImageBitmap() }, null, Modifier.fillMaxSize().padding((size * .14f).dp), contentScale = ContentScale.Fit)
        } else {
            Text(name.trim().take(1).ifEmpty { toolkit.take(1) }.uppercase(), color = Color.White, fontSize = (size * .45f).sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

private object ConnectorLogos {
    private const val MaxBytes = 512L * 1024
    private const val Pixels = 192
    private const val FailureDelay = 60_000L
    private val memory = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val failures = LruCache<String, Long>(256)
    private val lanes = Array(16) { Mutex() }
    private val io = Dispatchers.IO.limitedParallelism(4)
    private var http: OkHttpClient? = null

    fun kept(url: String?): Bitmap? = url?.let(memory::get)

    @Synchronized
    private fun client(context: Context): OkHttpClient = http ?: NetworkTraffic.shared.install(OkHttpClient.Builder())
        .cache(Cache(File(context.cacheDir, "connector-logos"), 12L * 1024 * 1024))
        .callTimeout(10, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            if (response.isSuccessful) response.newBuilder().header("Cache-Control", "public, max-age=604800").build() else response
        }.build().also { http = it }

    suspend fun load(context: Context, url: String): Bitmap? {
        val address = url.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return null
        return lanes[Math.floorMod(url.hashCode(), lanes.size)].withLock {
            kept(url)?.let { return@withLock it }
            if ((failures.get(url) ?: 0L) > SystemClock.elapsedRealtime()) return@withLock null
            withContext(io) {
                val request = Request.Builder().url(address).build()
                val http = client(context)
                val bytes = read(http, request) ?: read(http, request.newBuilder().cacheControl(CacheControl.FORCE_CACHE).build())
                val photo = bytes?.let { data ->
                    runCatching {
                        val header = String(data, 0, minOf(data.size, 8192), Charsets.UTF_8)
                        if (header.contains("<svg", ignoreCase = true)) renderSvg(SVG.getFromInputStream(data.inputStream()), Pixels)
                        else decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data)), Pixels)
                    }.getOrNull()
                }
                if (photo != null) memory.put(url, photo) else failures.put(url, SystemClock.elapsedRealtime() + FailureDelay)
                photo
            }
        }
    }

    private fun read(http: OkHttpClient, request: Request): ByteArray? = runCatching {
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val body = response.body ?: return@use null
            val source = body.source()
            if (body.contentLength() > MaxBytes || source.request(MaxBytes + 1)) return@use null
            source.readByteArray().takeIf { it.isNotEmpty() }
        }
    }.getOrNull()
}
