package ai.impo.ui

import ai.impo.R
import ai.impo.client.googleMapsSearch
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.webkit.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val MapViewer = "https://impo-place-map.pages.dev/"
private const val MapProtocol = "impo.place-map.v1"

@Composable
internal fun ReplyMapCard(places: List<String>, fetch: (suspend (List<String>, Boolean) -> ByteArray)?) {
    val open = LocalUriHandler.current
    val dark = Paper.luminance() < .5f
    val read by rememberUpdatedState(fetch)
    val load by produceState<PlacesLoad<Bitmap>>(PlacesLoad.Loading, places, fetch != null, dark) {
        value = PlacesLoad.Loading
        val request = read ?: return@produceState
        value = try {
            val bytes = request(places, dark)
            val image = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
            if (image == null) PlacesLoad.Failed else PlacesLoad.Loaded(image)
        } catch (error: CancellationException) { throw error } catch (_: Exception) { PlacesLoad.Failed }
    }
    val parts = remember(places) { places.map { label -> label.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() } } }
    val area = parts.map { it.drop(1).joinToString(", ") }.distinct().singleOrNull()
    val title = area?.takeIf { it.isNotEmpty() } ?: places.singleOrNull() ?: stringResource(R.string.reply_map_title)
    val show = stringResource(R.string.reply_map_focus)
    val external = stringResource(R.string.reply_map_open)
    var selected by remember(places) { mutableStateOf<Int?>(null) }
    fun openPlace(index: Int) { runCatching { open.openUri(googleMapsSearch(places[index])) } }
    val shape = RoundedCornerShape(22.dp)
    Column(Modifier.fillMaxWidth().testTag("reply.map").clip(shape).background(Sage).border(0.5.dp, Border, shape)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = Ink, style = MaterialTheme.typography.titleSmall, maxLines = 2)
            Text(pluralStringResource(R.plurals.reply_map_count, places.size, places.size), color = Muted,
                style = MaterialTheme.typography.bodySmall)
        }
        when (val state = load) {
            is PlacesLoad.Loaded -> {
                val expand = stringResource(R.string.reply_map_expand)
                Box(Modifier.fillMaxWidth().aspectRatio(state.value.width.toFloat() / state.value.height)
                    .testTag("reply.map.expand").clickable(role = Role.Button, onClickLabel = expand) { selected = -1 }) {
                    Image(state.value.asImageBitmap(), expand, Modifier.fillMaxSize())
                    Icon(ImpoIcons.Maximize2, null, Modifier.align(Alignment.TopEnd).padding(8.dp).size(36.dp)
                        .background(RaisedPaper.copy(alpha = .95f), CircleShape).padding(9.dp), tint = Ink)
                }
            }
            PlacesLoad.Failed -> PlacesNote(stringResource(R.string.reply_map_unavailable), Modifier.padding(horizontal = 16.dp))
            PlacesLoad.Loading -> if (fetch != null) {
                Box(Modifier.fillMaxWidth().aspectRatio(400f / 304f).background(AccentMuted), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp), color = Forest, strokeWidth = 2.dp)
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
            val width = (maxWidth - 24.dp).coerceAtLeast(1.dp)
            HorizontalPager(state = rememberPagerState { places.size }, contentPadding = PaddingValues(horizontal = 12.dp),
                pageSpacing = 8.dp, pageSize = PageSize.Fixed(if (places.size == 1) width else (width * .89f).coerceAtMost(340.dp))) { index ->
                val lines = parts[index]
                val loaded = load is PlacesLoad.Loaded
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(RaisedPaper)
                    .padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = if (loaded) show else external) {
                        if (loaded) selected = index else openPlace(index)
                    }.padding(start = 12.dp, top = 8.dp, bottom = 8.dp).heightIn(min = 52.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(34.dp).background(Forest, CircleShape), contentAlignment = Alignment.Center) {
                            Text((index + 1).toString(), color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.titleSmall)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(lines.firstOrNull() ?: places[index], style = MaterialTheme.typography.labelLarge, color = Ink, maxLines = 2)
                            if (lines.size > 1) Text(lines.drop(1).joinToString(", "), style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 2)
                        }
                    }
                    IconButton(onClick = { openPlace(index) }) {
                        Icon(ImpoIcons.ArrowUpRight, "$external · ${places[index]}", Modifier.size(18.dp), tint = Forest)
                    }
                }
            }
        }
    }
    selected?.let { index ->
        Dialog(onDismissRequest = { selected = null }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            Surface(Modifier.fillMaxSize().testTag("reply.map.detail"), color = Paper) {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    PlacesHeader(title, null, back = { selected = null })
                    PlaceMapView(places, index, dark)
                }
            }
        }
    }
}

private enum class MapStatus { Loading, Ready, Failed }

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PlaceMapView(places: List<String>, index: Int, dark: Boolean) {
    val open = LocalUriHandler.current
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    val launch = remember(places, index, language, dark) {
        JSONObject().put("type", MapProtocol).put("places", JSONArray(places)).put("index", index)
            .put("language", language).put("appearance", if (dark) "dark" else "light").toString()
    }
    var state by remember(launch) { mutableStateOf(MapStatus.Loading) }
    LaunchedEffect(launch) {
        delay(18_000)
        if (state == MapStatus.Loading) state = MapStatus.Failed
    }
    if (state == MapStatus.Failed) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.reply_map_detail_error), color = Ink)
            places.forEachIndexed { i, place ->
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { runCatching { open.openUri(googleMapsSearch(place)) } }
                    .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}. $place", Modifier.weight(1f), color = Forest)
                    Icon(ImpoIcons.ArrowUpRight, stringResource(R.string.reply_map_open), Modifier.size(18.dp), tint = Forest)
                }
            }
        }
        return
    }
    key(launch) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
                WebView(context).apply {
                    settings.apply {
                        javaScriptEnabled = true
                        javaScriptCanOpenWindowsAutomatically = false
                        allowFileAccess = false
                        allowContentAccess = false
                        setGeolocationEnabled(false)
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        cacheMode = WebSettings.LOAD_NO_CACHE
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val target = request.url
                            if (!request.isForMainFrame || target.toString() == MapViewer) return false
                            val host = target.host.orEmpty()
                            if (request.hasGesture() && target.scheme == "https" && (host == "google.com" || host.endsWith(".google.com"))) {
                                runCatching { open.openUri(target.toString()) }
                            }
                            return true
                        }
                        override fun onPageFinished(view: WebView, url: String?) {
                            if (state != MapStatus.Loading) return
                            if (view.url != MapViewer || url != MapViewer) { state = MapStatus.Failed; return }
                            start(view)
                        }
                        private fun start(view: WebView) {
                            if (state != MapStatus.Loading || !view.isAttachedToWindow || view.url != MapViewer) return
                            view.evaluateJavascript("document.documentElement.dataset.placeMap === '$MapProtocol' && (window.postMessage($launch, '$MapViewer'), true)") {
                                if (it == "true") state = MapStatus.Ready
                                else if (it == "false") view.postDelayed({ start(view) }, 200)
                                else state = MapStatus.Failed
                            }
                        }
                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                            if (request.isForMainFrame) state = MapStatus.Failed
                        }
                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                            state = MapStatus.Failed
                            return true
                        }
                    }
                    loadUrl(MapViewer)
                }
            }, onRelease = { it.destroy() })
            if (state == MapStatus.Loading) CircularProgressIndicator(Modifier.size(28.dp), color = Forest)
        }
    }
}
