package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.ChatImageItem
import ai.impo.client.ChatImageList
import ai.impo.client.ChatImageSender
import ai.impo.client.DeliveredFile
import ai.impo.client.image
import ai.impo.client.isVideo
import ai.impo.data.FaceCache
import ai.impo.displayName
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.io.File

private data class ImageLoad(val running: Running? = null, val failed: String? = null, val paused: String? = null, val quiet: Int = 0) {
    data class Running(val page: String, val mark: Any, val images: Int, val waited: Boolean = false)
}

@Composable internal fun ChatImageGallery(
    items: List<ChatImageItem>, start: String, assistant: String, historyMark: Any, loadingOlder: Boolean, loadOlder: (() -> Unit)?,
    download: suspend (DeliveredFile) -> File, showInChat: (String) -> Unit, close: () -> Unit, loadGap: ((Int) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val actions = rememberChatFileActionState(onLocated = close)
    val videoActions = rememberVideoActions(download)
    val saver = rememberPhotoSaver()
    val contentActions = LocalContentActions.current
    val timeContext = rememberChatTimeContext()
    var shown by remember { mutableStateOf(items) }
    var selection by remember { mutableStateOf(items.firstOrNull { it.id == start }?.id ?: items.firstOrNull { it.image != null }?.id.orEmpty()) }
    var origin by remember { mutableStateOf<String?>(null) }
    var load by remember { mutableStateOf(ImageLoad()) }
    var stored by remember { mutableStateOf<Map<String, File>>(emptyMap()) }
    var shareError by remember { mutableStateOf(false) }
    val pager = rememberPagerState(initialPage = items.indexOfFirst { it.id == selection }.coerceAtLeast(0)) { shown.size }
    val mark by rememberUpdatedState(historyMark)
    val closeNow by rememberUpdatedState(close)
    fun imageCount() = shown.count { it.image != null }

    LaunchedEffect(items) {
        if (items == shown) return@LaunchedEffect
        val previous = shown
        if (items.none { it.image != null }) { closeNow(); return@LaunchedEffect }
        val target = origin?.let { ChatImageList.continuation(selection, it, previous, items) }
            ?: selection.takeIf { id -> items.any { it.id == id } }
            ?: ChatImageList.nearest(selection, previous, items) ?: selection
        shown = items
        selection = target
        val index = items.indexOfFirst { it.id == target }.coerceAtLeast(0)
        if (pager.currentPage != index) pager.scrollToPage(index)
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.currentPage }.distinctUntilChanged().collect { index ->
            val next = shown.getOrNull(index) ?: return@collect
            if (shown.firstOrNull { it.id == selection }?.image != null && next.image == null) origin = selection
            selection = next.id
        }
    }
    LaunchedEffect(load.running?.page, loadingOlder) {
        val run = load.running ?: return@LaunchedEffect
        if (loadingOlder) { load = load.copy(running = run.copy(waited = true)); return@LaunchedEffect }
        if (!run.waited) delay(1500)
        val progressed = mark != run.mark
        val done = load.copy(running = null)
        load = when {
            !progressed -> done.copy(failed = run.page)
            imageCount() > run.images -> done.copy(quiet = 0)
            run.waited -> if (done.quiet + 1 >= 3) done.copy(paused = run.page, quiet = 0) else done.copy(quiet = done.quiet + 1)
            else -> done
        }
    }
    fun loader(item: ChatImageItem): (() -> Unit)? = when (item) {
        is ChatImageItem.Gap -> loadGap?.let { fetch -> { fetch(item.before) } }
        ChatImageItem.Earlier -> loadOlder
        else -> null
    }
    LaunchedEffect(selection, shown, load, loadingOlder) {
        if (load.running != null || loadingOlder) return@LaunchedEffect
        val position = shown.indexOfFirst { it.id == selection }.takeIf { it >= 0 } ?: return@LaunchedEffect
        val page = listOf(position, position - 1, position + 1).firstOrNull { shown.getOrNull(it)?.let { item -> item.image == null && loader(item) != null } == true } ?: return@LaunchedEffect
        val item = shown[page]
        if (load.failed == item.id || load.paused == item.id) return@LaunchedEffect
        val run = loader(item) ?: return@LaunchedEffect
        load = load.copy(running = ImageLoad.Running(item.id, mark, imageCount()))
        run()
    }

    var scale by remember(pager.currentPage) { mutableFloatStateOf(1f) }
    var offset by remember(pager.currentPage) { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val transform = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 5f)
        val moved = offset + pan
        val x = viewport.width * (scale - 1) / 2
        val y = viewport.height * (scale - 1) / 2
        offset = Offset(moved.x.coerceIn(-x, x), moved.y.coerceIn(-y, y))
    }
    val current = shown.getOrNull(pager.currentPage)?.image
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        ChatImageSurface {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    current?.let { image ->
                        Column(Modifier.padding(horizontal = 56.dp).semantics(mergeDescendants = true) { }.testTag("image.header"),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            val sender = when (val from = image.sender) {
                                ChatImageSender.Me -> stringResource(R.string.chat_images_me)
                                ChatImageSender.Agent -> assistant
                                is ChatImageSender.Member -> from.author.displayName
                            }
                            Text(sender, color = Ink, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            chatTimeLabel(image.createdAt, timeContext)?.let { Text(it, color = Muted, style = MaterialTheme.typography.labelMedium, maxLines = 1) }
                        }
                    }
                    ChatImageButton(ImpoIcons.X, stringResource(R.string.delivered_images_close_image_viewer),
                        modifier = Modifier.align(Alignment.CenterStart).background(RaisedPaper, CircleShape).testTag("image.close"),
                        onClick = close)
                }
                HorizontalPager(state = pager, key = { shown[it].id }, userScrollEnabled = scale <= 1f, beyondViewportPageCount = 2,
                    modifier = Modifier.weight(1f).onSizeChanged { viewport = it }) { page ->
                    val item = shown[page]
                    val image = item.image
                    if (image == null) ChatImageLoadingPage(when (item.id) { load.failed -> 1; load.paused -> 2; else -> 0 }) {
                        load = load.copy(failed = null, paused = null, quiet = 0)
                    } else if (image.file.isVideo) VideoPage(image.file, page == pager.currentPage, download)
                    else {
                        val active = page == pager.currentPage
                        Box(Modifier.fillMaxSize().then(if (active) Modifier.transformable(transform, canPan = { scale > 1f }) else Modifier)) {
                            DeliveredImage(image.file, download, maximumPixels = 2400, description = image.file.name, placeholder = image.file.previewFile, near = !active,
                                modifier = Modifier.graphicsLayer {
                                    scaleX = if (active) scale else 1f; scaleY = if (active) scale else 1f
                                    translationX = if (active) offset.x else 0f; translationY = if (active) offset.y else 0f
                                }, loaded = { stored = stored + (image.id to it); ImageCodeReader.read(image.file.fileId, it, first = true) })
                        }
                    }
                }
                ChatFileActionNotice(actions, Modifier.padding(12.dp))
                videoActions.notice?.let { Text(it, color = Muted, modifier = Modifier.padding(12.dp).testTag("video.notice")) }
                if (shareError) Text(stringResource(R.string.delivered_images_couldnt_open_the_share_sheet), color = Muted, modifier = Modifier.padding(12.dp))
                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (shown.size > 1) {
                        Row(Modifier.background(RaisedPaper, CircleShape)) {
                            ChatImageButton(ImpoIcons.ChevronLeft, stringResource(R.string.delivered_images_previous_image),
                                enabled = pager.currentPage > 0) { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }
                            ChatImageButton(ImpoIcons.ChevronRight, stringResource(R.string.delivered_images_next_image),
                                enabled = pager.currentPage < shown.lastIndex) { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    current?.let { image ->
                        val file = stored[image.id]
                        val video = image.file.isVideo
                        val code = ImageCodeReader.action(image.file.fileId)
                        Row(Modifier.background(RaisedPaper, CircleShape)) {
                            ChatImageButton(ImpoIcons.Share2, stringResource(R.string.delivered_images_save_or_share_image),
                                modifier = Modifier.testTag("image.share"), enabled = if (video) videoActions.busy == null else file != null) {
                                if (video) videoActions.share(image.file)
                                else if (file != null) {
                                    try {
                                        shareDelivered(context, image.file, file)
                                        shareError = false
                                    } catch (_: Exception) {
                                        shareError = true
                                    }
                                }
                            }
                            SaveToPhotosButton(saver, image.file, download, Modifier.size(48.dp), icon = ImpoIcons.Download)
                            if (code != null && contentActions != null) {
                                ChatImageButton(ImpoIcons.Maximize, stringResource(R.string.image_open_qr_code),
                                    modifier = Modifier.testTag("image.openCode")) { contentActions.openCode(code, close) }
                            }
                            ChatImageMore(image.id, showInChat = { showInChat(image.messageId); close() },
                                showInFiles = actions.actions(ChatFileSelection(image.file, download)).showInFiles)
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun PersonPhotoViewer(name: String, url: String, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val photo = remember(name, url) { DeliveredFile(url, name, "image/*", 0) }
    var scale by remember(url) { mutableFloatStateOf(1f) }
    var offset by remember(url) { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val transform = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 5f)
        val moved = offset + pan
        val x = viewport.width * (scale - 1) / 2
        val y = viewport.height * (scale - 1) / 2
        offset = Offset(moved.x.coerceIn(-x, x), moved.y.coerceIn(-y, y))
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        ChatImageSurface {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    Text(name, Modifier.padding(horizontal = 56.dp).testTag("image.header"), color = Ink,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ChatImageButton(ImpoIcons.X, stringResource(R.string.delivered_images_close_image_viewer),
                        modifier = Modifier.align(Alignment.CenterStart).background(RaisedPaper, CircleShape).testTag("image.close"),
                        onClick = close)
                }
                Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().onSizeChanged { viewport = it }.transformable(transform, canPan = { scale > 1f })) {
                    DeliveredImage(photo, { FaceCache.original(context, url) }, maximumPixels = 2400, description = name, shareable = false,
                        modifier = Modifier.graphicsLayer {
                            scaleX = scale; scaleY = scale
                            translationX = offset.x; translationY = offset.y
                        })
                }
            }
        }
    }
}

@Composable private fun ChatImageSurface(content: @Composable () -> Unit) {
    val view = LocalView.current
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window
        window?.let {
            WindowCompat.getInsetsController(it, view).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
    }
    val colors = DarkImpoColors
    CompositionLocalProvider(LocalImpoColors provides colors) {
        MaterialTheme(colorScheme = darkColorScheme(primary = colors.forest, onPrimary = colors.onForest,
            surface = colors.raisedPaper, onSurface = colors.ink, surfaceContainer = colors.raisedPaper)) {
            Surface(color = Color.Black, contentColor = colors.ink, modifier = Modifier.fillMaxSize().testTag("image.viewer"),
                content = content)
        }
    }
}

@Composable private fun ChatImageButton(icon: ImageVector, label: String, modifier: Modifier = Modifier,
    enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = modifier.size(48.dp), enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(contentColor = Ink, disabledContentColor = Ink.copy(alpha = .35f))) {
        Icon(icon, label, Modifier.size(20.dp))
    }
}

@Composable private fun ChatImageMore(imageId: String, showInChat: () -> Unit, showInFiles: (() -> Unit)?) {
    var open by remember(imageId) { mutableStateOf(false) }
    Box {
        ChatImageButton(ImpoIcons.Ellipsis, stringResource(R.string.message_actions_more),
            modifier = Modifier.testTag("image.more")) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.chat_images_show_in_chat)) },
                onClick = { open = false; showInChat() }, leadingIcon = { Icon(ImpoIcons.MessageCircle, null) },
                modifier = Modifier.testTag("image.showInChat"))
            if (showInFiles != null) {
                DropdownMenuItem(text = { Text(stringResource(R.string.drive_show_in_files)) },
                    onClick = { open = false; showInFiles() }, leadingIcon = { Icon(ImpoIcons.Folder, null) },
                    modifier = Modifier.testTag("image.showInFiles"))
            }
        }
    }
}

@Composable private fun ChatImageLoadingPage(phase: Int, retry: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp).testTag("image.loadingPage"), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
        when (phase) {
            0 -> {
                ImpoLoadingIndicator(Modifier.size(32.dp), stringResource(R.string.chat_images_loading_more))
                Text(stringResource(R.string.chat_images_loading_more), color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            1 -> {
                Icon(ImpoIcons.Image, null, Modifier.size(32.dp), tint = Muted)
                Text(stringResource(R.string.chat_images_couldnt_load_more), color = Ink, style = MaterialTheme.typography.bodyLarge)
                OutlinedButton(onClick = retry) { Text(stringResource(R.string.common_try_again)) }
            }
            else -> OutlinedButton(onClick = retry) { Text(stringResource(R.string.chat_images_load_more)) }
        }
    }
}

internal class ImageMenuActions(private val context: Context, private val scope: CoroutineScope, private val download: () -> (suspend (DeliveredFile) -> File),
    private val saver: PhotoSaver? = null) {
    private var opening by mutableStateOf<String?>(null)
    val loading: String? get() = opening ?: saver?.saving
    var error by mutableStateOf<String?>(null); private set
    fun copy(file: DeliveredFile) = run(file) { local -> copyDeliveredImage(context, file, local) }
    fun share(file: DeliveredFile) = run(file) { local -> shareDelivered(context, file, local) }
    fun save(file: DeliveredFile) { if (loading == null) { error = null; saver?.save(file, download()) } }
    private fun run(file: DeliveredFile, action: (File) -> Unit) {
        if (loading != null) return
        opening = file.fileId; error = null
        scope.launch {
            try { action(download()(file)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = appString(R.string.delivered_files_couldnt_open_1_s_check, file.name) }
            finally { opening = null }
        }
    }
}

@Composable internal fun rememberImageMenuActions(download: suspend (DeliveredFile) -> File): ImageMenuActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(download)
    val saver = rememberPhotoSaver()
    return remember(context, scope, saver) { ImageMenuActions(context, scope, { latest }, saver) }
}

private fun copyDeliveredImage(context: Context, file: DeliveredFile, stored: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", stored)
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: throw IllegalStateException("No clipboard")
    clipboard.setPrimaryClip(ClipData.newUri(context.contentResolver, file.name, uri))
}
