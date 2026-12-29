package ai.impo.ui

import ai.impo.userText
import ai.impo.text
import androidx.compose.ui.res.stringResource
import ai.impo.appString
import ai.impo.R
import androidx.compose.ui.semantics.role
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.clickable
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.http.SslError
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import ai.impo.client.BrowserCard
import ai.impo.client.BrowserCommand
import ai.impo.client.BrowserPreview
import ai.impo.client.PersonalBrowserSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.net.URI

/**
 * What a chat needs to show browser cards: open the viewer and read the current page preview.
 * [signInUsername] and [saveSignIn] back a card's sign-in form through the Vault.
 */
class BrowserCardHost(val open: () -> Unit, val preview: suspend () -> BrowserPreview?, val changes: kotlinx.coroutines.flow.Flow<Unit> = kotlinx.coroutines.flow.emptyFlow(),
    val signInUsername: (suspend (String) -> String?)? = null, val saveSignIn: (suspend (String, String, String) -> Unit)? = null)

/** Browserbase Live View rules shared by the WebView and its tests. */
internal object BrowserViewerPolicy {
    const val BRIDGE_ORIGIN = "https://www.browserbase.com"
    /** Matches iOS: only HTTPS browserbase.com pages, without credentials, may load in the live view. */
    fun allowsNavigation(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) && uri.rawUserInfo == null && (host == "browserbase.com" || host.endsWith(".browserbase.com"))
    }
    /** The address field accepts a bare domain, as on iOS. */
    fun websiteAddress(input: String): String = input.trim().let { if (it.contains("://")) it else "https://$it" }
    data class BridgeMessage(val url: String?, val disconnected: Boolean)
    /** Bridge messages are JSON objects with string fields; anything else is ignored. */
    fun bridgeMessage(raw: String?): BridgeMessage? {
        val value = runCatching { Json.parseToJsonElement(raw ?: return null).jsonObject }.getOrNull() ?: return null
        fun text(key: String) = (value[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val url = text("url")
        val disconnected = text("state") == "disconnected"
        return if (url == null && !disconnected) null else BridgeMessage(url, disconnected)
    }
}

/** [onSignIn] is present only on the live reply, as for reply links; older sign-in requests show a plain card. */
@Composable fun BrowserCards(cards: List<BrowserCard>, host: BrowserCardHost, onSignIn: ((String) -> Unit)? = null) {
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    // Read once, then again on each `browser` notice (contracts/sync.md).
    LaunchedEffect(host) {
        suspend fun load() {
            try {
                host.preview()?.image?.let { image ->
                    withContext(Dispatchers.Default) {
                        runCatching { Base64.decode(image, Base64.DEFAULT).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
                    }?.let { preview = it }
                }
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
        }
        load()
        host.changes.collect { load() }
    }
    cards.forEach { card -> key(card.browserId) {
        val signIn = card.signIn?.takeIf { onSignIn != null && host.saveSignIn != null }
        // iOS browser card: raised paper, 22dp corners, no edge.
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = LocalImpoColors.current.card) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(browserBlue()), contentAlignment = Alignment.Center) {
                        Icon(if (signIn != null) ImpoIcons.Lock else ImpoIcons.Globe, null, Modifier.size(21.dp), tint = Color.White)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(if (signIn != null) stringResource(R.string.personal_browser_sign_in_to_1_s, signIn.website) else stringResource(R.string.common_browser), style = MaterialTheme.typography.titleLarge, color = Ink)
                        Text(if (signIn != null) stringResource(R.string.personal_browser_saved_to_saved_logins_impo) else card.title,
                            style = MaterialTheme.typography.bodyMedium, color = Muted, maxLines = if (signIn != null) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (signIn != null) SignInForm(signIn.website, host) { onSignIn?.invoke(vaultSignInMessage(signIn.website)) }
                else preview?.let { image ->
                    Image(image.asImageBitmap(), null, Modifier.fillMaxWidth().height(184.dp).clip(RoundedCornerShape(14.dp)).clearAndSetSemantics { },
                        contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
                }
                if (signIn != null) Box(Modifier.fillMaxWidth().heightIn(min = 36.dp).clip(CircleShape).clickable(onClick = host.open).testTag("browser.card.open"),
                    contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.personal_browser_sign_in_myself_in_the), style = MaterialTheme.typography.bodyLarge, color = Muted)
                } else Surface(onClick = host.open, shape = CircleShape, color = Paper, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("browser.card.open")) {
                    Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.personal_browser_open_browser), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold), color = Ink)
                    }
                }
            }
        }
    } }
}

/** Saves the login to the Vault, then the card sends the follow-up. The password lives only in this form. */
@Composable private fun SignInForm(website: String, host: BrowserCardHost, saved: () -> Unit) {
    var username by remember(website) { mutableStateOf("") }
    var password by remember(website) { mutableStateOf("") }
    var reveal by remember(website) { mutableStateOf(false) }
    var loaded by remember(website) { mutableStateOf(false) }
    var saving by remember(website) { mutableStateOf(false) }
    var error by remember(website) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(website) {
        try { host.signInUsername?.invoke(website)?.let { if (username.isEmpty()) username = it } }
        catch (cancelled: CancellationException) { throw cancelled } catch (failure: Exception) { error = failure.userText(appString(R.string.personal_browser_couldnt_read_your_saved_logins)) }
        loaded = true
    }
    // iOS sign-in form: placeholder-only paper wells, then an ink Save capsule.
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SignInField(username, { username = it }, stringResource(R.string.personal_browser_username_email_or_phone), Modifier.testTag("browser.signIn.username"), !saving,
            KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false))
        SignInField(password, { password = it }, stringResource(R.string.common_password), Modifier.testTag("browser.signIn.password"), !saving,
            KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            if (reveal) VisualTransformation.None else PasswordVisualTransformation()) {
            Box(Modifier.size(32.dp).clip(CircleShape).clickable { reveal = !reveal }.semantics { contentDescription = if (reveal) appString(R.string.personal_browser_hide_password) else appString(R.string.personal_browser_show_password) },
                contentAlignment = Alignment.Center) { Icon(if (reveal) ImpoIcons.EyeOff else ImpoIcons.Eye, null, Modifier.size(18.dp), tint = Muted) }
        }
        error?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("browser.signIn.error")) }
        val enabled = loaded && !saving && password.isNotEmpty() && password.length <= 1024 && username.length <= 512
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).graphicsLayer { alpha = if (password.isEmpty() || !loaded) .5f else 1f }.clip(CircleShape).background(Ink)
            .clickable(enabled = enabled) {
                val save = host.saveSignIn ?: return@clickable
                saving = true; error = null
                scope.launch {
                    try { save(website, username, password); password = ""; saved() }
                    catch (cancelled: CancellationException) { throw cancelled } catch (failure: Exception) { error = failure.userText(appString(R.string.personal_browser_couldnt_save_this_login)) }
                    finally { saving = false }
                }
            }.semantics { role = androidx.compose.ui.semantics.Role.Button }.testTag("browser.signIn.save"), contentAlignment = Alignment.Center) {
            if (saving) ImpoLoadingIndicator(Modifier.size(24.dp), stringResource(R.string.personal_browser_saving))
            else Text(stringResource(R.string.personal_browser_save_and_sign_in), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold), color = Paper)
        }
    }
}
/** The iOS system blue of the browser tile, per appearance. */
@Composable private fun browserBlue() = if (LocalImpoColors.current === DarkImpoColors) Color(0xFF0A84FF) else Color(0xFF007AFF)

@Composable private fun SignInField(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier, enabled: Boolean,
    keyboard: KeyboardOptions, transformation: VisualTransformation = VisualTransformation.None, trailing: (@Composable () -> Unit)? = null) {
    androidx.compose.foundation.text.BasicTextField(value, onChange, modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Ink), keyboardOptions = keyboard, visualTransformation = transformation,
        cursorBrush = androidx.compose.ui.graphics.SolidColor(Forest),
        decorationBox = { field ->
            Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).clip(RoundedCornerShape(12.dp)).background(Paper).padding(start = 14.dp, end = if (trailing != null) 6.dp else 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = ChatTertiary, maxLines = 1)
                    field()
                }
                trailing?.invoke()
            }
        })
}

internal fun browserMinutesLeft(leftMs: Long): Int? = when {
    leftMs <= 0 || leftMs > 120_000 -> null
    leftMs > 60_000 -> 2
    else -> 1
}

/** Full-screen personal browser. It attaches while the app is in the foreground and detaches when it leaves. */
@Composable fun PersonalBrowserScreen(session: PersonalBrowserSession?, close: () -> Unit) {
    if (session == null) {
        Column(Modifier.fillMaxSize()) {
            PageHeader(appString(R.string.common_browser), back = close)
            EmptyState(appString(R.string.personal_browser_your_browser_isnt_available), appString(R.string.personal_browser_sign_in_again_to_open), icon = ImpoIcons.Globe)
        }
        return
    }
    val browser by session.state.collectAsStateWithLifecycle()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val active = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val scope = rememberCoroutineScope()
    var runId by remember { mutableIntStateOf(0) }
    var liveRevision by remember { mutableIntStateOf(0) }
    var showKeyboard by remember { mutableStateOf(false) }
    var secureInput by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var showAddress by remember { mutableStateOf(false) }
    var resetConfirmation by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var wasActive by remember { mutableStateOf(false) }
    val human = browser.humanControl
    LaunchedEffect(session, runId, active) { if (active) session.run() }
    LaunchedEffect(active) {
        if (active) wasActive = true
        else if (wasActive) { text = ""; showKeyboard = false; session.detach() }
    }
    LaunchedEffect(human) { if (!human) { showKeyboard = false; text = "" } }
    DisposableEffect(session) { onDispose { session.detach() } }
    val expiresAt = browser.status?.takeIf { it.status == "ready" }?.expiresAt
    val minutesLeft by produceState<Int?>(null, expiresAt) {
        value = null
        val end = expiresAt?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: return@produceState
        while (true) {
            val left = end - System.currentTimeMillis()
            value = browserMinutesLeft(left)
            if (left <= 0) return@produceState
            delay(if (left > 120_000) left - 120_000 else if (left > 60_000) left - 60_000 else left)
        }
    }
    val viewer = browser.viewer
    val blocked = viewer != null && !BrowserViewerPolicy.allowsNavigation(viewer.url)
    val error = browser.error?.text() ?: if (blocked) appString(R.string.personal_browser_couldnt_open_this_browser_view) else null

    Column(Modifier.fillMaxSize().frostedBackground()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 18.dp, bottom = 18.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box {
                RoundButton(ImpoIcons.Ellipsis, appString(R.string.personal_browser_browser_options), Modifier.testTag("browser.options")) { menuOpen = true }
                DropdownMenu(menuOpen, { menuOpen = false }, containerColor = RaisedPaper) {
                    DropdownMenuItem({ Text(appString(R.string.personal_browser_go_to_website)) }, { menuOpen = false; showAddress = true }, enabled = browser.canControl,
                        leadingIcon = { Icon(ImpoIcons.Globe, null, Modifier.size(18.dp)) })
                    DropdownMenuItem({ Text(appString(R.string.personal_browser_refresh_connection)) }, { menuOpen = false; liveRevision++; scope.launch { session.refreshConnection() } },
                        leadingIcon = { Icon(ImpoIcons.RefreshCw, null, Modifier.size(18.dp)) })
                    viewer?.pages.orEmpty().forEach { page ->
                        DropdownMenuItem({ Text(page.title.ifBlank { appString(R.string.personal_browser_browser_tab) }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            { menuOpen = false; scope.launch { session.refreshConnection(page.id) } })
                    }
                    val destructive = LocalImpoColors.current.destructive
                    DropdownMenuItem({ Text(appString(R.string.personal_browser_clear_browser_data), color = destructive) }, { menuOpen = false; resetConfirmation = true },
                        leadingIcon = { Icon(ImpoIcons.Trash2, null, Modifier.size(18.dp), tint = destructive) })
                }
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(if (human) appString(R.string.personal_browser_youre_in_control) else browser.status?.title?.takeIf { it.isNotBlank() } ?: appString(R.string.personal_browser_your_browser),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = Ink, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("browser.title"))
                TextButton(onClick = { if (human) showAddress = true }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.heightIn(min = 32.dp).testTag("browser.domain")) {
                    Text(when (browser.status?.status) {
                        "ready" -> browser.domain.ifBlank { appString(R.string.personal_browser_your_browser) }
                        "idle" -> appString(R.string.personal_browser_session_ended)
                        "failed" -> appString(R.string.personal_browser_could_not_connect)
                        "closing" -> appString(R.string.personal_browser_saving_your_browser)
                        else -> appString(R.string.personal_browser_connecting)
                    },
                        fontSize = 13.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            RoundButton(if (human) ImpoIcons.Check else ImpoIcons.X, if (human) appString(R.string.personal_browser_done_using_browser) else appString(R.string.personal_browser_close_browser),
                Modifier.testTag("browser.done"), enabled = !browser.busy) {
                if (human && browser.status?.submissionId != null) scope.launch { if (session.control("resume")) { showKeyboard = false; text = "" } }
                else close()
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp).clip(RoundedCornerShape(20.dp)).background(RaisedPaper),
            contentAlignment = Alignment.Center) {
            if (viewer != null && !blocked) key(viewer.url, liveRevision) {
                val interactive = human && !browser.busy
                AndroidView(factory = { BrowserLiveWebView(it, session::setLocation, session::disconnected).apply { open(viewer.url) } },
                    update = { it.interactive = interactive; it.setTouchMode(browser.touchMode) },
                    onRelease = { it.release() },
                    modifier = Modifier.fillMaxSize().testTag("browser.viewer").semantics { contentDescription = appString(R.string.personal_browser_your_browser) })
            } else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (error == null) {
                    ImpoLoadingIndicator(Modifier.size(32.dp))
                    Text(appString(R.string.personal_browser_opening_your_browser), color = Muted, modifier = Modifier.testTag("browser.loading"))
                } else Icon(ImpoIcons.Globe, null, Modifier.size(44.dp), tint = QuietIcon.copy(alpha = .6f))
            }
        }

        minutesLeft?.let { left ->
            Text(ai.impo.appQuantity(R.plurals.browser_ends_soon, left, left), style = MaterialTheme.typography.bodySmall, color = Ink,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).testTag("browser.ending").semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (error != null) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("browser.error"), verticalAlignment = Alignment.CenterVertically) {
            Text(error, style = MaterialTheme.typography.bodySmall, color = Ink, modifier = Modifier.weight(1f))
            TextButton(onClick = { liveRevision++; runId++ }, modifier = Modifier.testTag("browser.retry")) {
                Text(appString(R.string.common_retry), style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold))
            }
        }
        if (showKeyboard && human) BrowserKeyboard(text, { text = it.take(4096) }, secureInput, { secureInput = !secureInput }, browser.canControl,
            send = { scope.launch { if (session.input(BrowserCommand.Text(text))) text = "" } },
            key = { key -> scope.launch { session.input(BrowserCommand.Key(key)) } })
        val secondary = LocalImpoColors.current.sage
        Row(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (browser.status?.submissionId != null) {
                Surface(onClick = { scope.launch { session.control("stop") } }, shape = CircleShape, color = secondary, modifier = Modifier.testTag("browser.stop")) {
                    Row(Modifier.heightIn(min = 50.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(ImpoIcons.Square, null, Modifier.size(18.dp), tint = Ink)
                        Text(appString(R.string.personal_browser_stop_current_action), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), color = Ink)
                    }
                }
            } else {
                Surface(onClick = { scope.launch { session.input(BrowserCommand.Back) } }, enabled = browser.canControl, shape = CircleShape, color = secondary,
                    modifier = Modifier.size(50.dp).testTag("browser.back").semantics { contentDescription = appString(R.string.common_back) }) {
                    Box(contentAlignment = Alignment.Center) { Icon(ImpoIcons.ChevronLeft, null, Modifier.size(22.dp), tint = Ink.copy(alpha = if (browser.canControl) 1f else .4f)) }
                }
            }
            Spacer(Modifier.weight(1f))
            if (human) Row(Modifier.clip(CircleShape).background(secondary), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { showKeyboard = !showKeyboard }, modifier = Modifier.size(62.dp, 50.dp).testTag("browser.keyboard")) {
                    Icon(ImpoIcons.Keyboard, appString(R.string.personal_browser_keyboard), tint = if (showKeyboard) LocalImpoColors.current.link else Ink)
                }
                Box(Modifier.size(1.dp, 22.dp).background(Border))
                IconButton(onClick = session::toggleTouchMode, modifier = Modifier.size(62.dp, 50.dp).testTag("browser.touchMode")) {
                    Icon(if (browser.touchMode) ImpoIcons.Hand else ImpoIcons.MousePointer2, if (browser.touchMode) appString(R.string.personal_browser_touch_mode) else appString(R.string.personal_browser_pointer_mode), tint = Ink)
                }
            } else {
                val colors = LocalImpoColors.current
                Button(onClick = { scope.launch { session.control("take") } }, enabled = !browser.busy && browser.status?.status == "ready",
                    shape = CircleShape, contentPadding = PaddingValues(horizontal = 24.dp), modifier = Modifier.heightIn(min = 50.dp).testTag("browser.take"),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.forest, contentColor = colors.onForest,
                        disabledContainerColor = colors.forest.copy(alpha = .45f), disabledContentColor = colors.onForest)) {
                    Text(appString(R.string.personal_browser_take_control), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
                }
            }
        }
    }

    if (showAddress) AlertDialog(onDismissRequest = { showAddress = false }, title = { Text(appString(R.string.personal_browser_go_to_website)) },
        text = {
            OutlinedTextField(address, { address = it }, placeholder = { Text("https://example.com") }, singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth().testTag("browser.address"))
        },
        confirmButton = { TextButton(onClick = {
            showAddress = false
            val url = BrowserViewerPolicy.websiteAddress(address)
            scope.launch { session.input(BrowserCommand.Navigate(url)) }
        }, enabled = address.isNotBlank(), modifier = Modifier.testTag("browser.address.go")) { Text(appString(R.string.personal_browser_go)) } },
        dismissButton = { TextButton(onClick = { showAddress = false }) { Text(appString(R.string.common_cancel)) } })
    if (resetConfirmation) AlertDialog(onDismissRequest = { resetConfirmation = false }, title = { Text(appString(R.string.personal_browser_clear_saved_cookies_and_website_question)) },
        confirmButton = { TextButton(onClick = {
            resetConfirmation = false
            scope.launch { if (session.control("reset")) close() }
        }, modifier = Modifier.testTag("browser.reset.confirm")) { Text(appString(R.string.personal_browser_clear_browser_data), color = LocalImpoColors.current.destructive) } },
        dismissButton = { TextButton(onClick = { resetConfirmation = false }) { Text(appString(R.string.common_cancel)) } })
}

@Composable private fun RoundButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, modifier: Modifier = Modifier,
    enabled: Boolean = true, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, shape = CircleShape, color = RaisedPaper, border = androidx.compose.foundation.BorderStroke(1.dp, Border),
        modifier = modifier.size(44.dp).semantics { contentDescription = label }) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(20.dp), tint = LocalImpoColors.current.iconStrong) }
    }
}

@Composable private fun BrowserKeyboard(text: String, onText: (String) -> Unit, secure: Boolean, toggleSecure: () -> Unit, enabled: Boolean,
    send: () -> Unit, key: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val colors = LocalImpoColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Password input is masked and kept out of keyboard learning; text is sent only when committed.
            OutlinedTextField(text, onText, placeholder = { Text(appString(R.string.personal_browser_type_in_the_selected_field)) }, singleLine = true, shape = RoundedCornerShape(12.dp),
                visualTransformation = if (secure) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
                    keyboardType = if (secure) KeyboardType.Password else KeyboardType.Text),
                colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = colors.sage, focusedContainerColor = colors.sage, unfocusedBorderColor = Color.Transparent),
                modifier = Modifier.weight(1f).focusRequester(focus).testTag("browser.text"))
            FilledIconButton(onClick = send, enabled = text.isNotEmpty() && enabled, modifier = Modifier.size(46.dp).testTag("browser.sendText"),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = colors.forest, contentColor = colors.onForest,
                    disabledContainerColor = colors.forest.copy(alpha = .45f), disabledContentColor = colors.onForest)) {
                Icon(ImpoIcons.ArrowUp, appString(R.string.personal_browser_send_text), Modifier.size(20.dp))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = toggleSecure, modifier = Modifier.testTag("browser.secure")) {
                Icon(if (secure) ImpoIcons.Lock else ImpoIcons.LockOpen, if (secure) appString(R.string.personal_browser_password_input_on) else appString(R.string.personal_browser_password_input_off), tint = Ink)
            }
            Spacer(Modifier.weight(1f))
            listOf("Tab" to R.string.personal_browser_tab, "Backspace" to R.string.personal_browser_backspace, "Enter" to R.string.personal_browser_enter).forEach { (name, label) ->
                TextButton(onClick = { key(name) }, enabled = enabled, modifier = Modifier.heightIn(min = 44.dp).widthIn(min = 50.dp).testTag("browser.key.$name")) {
                    Text(name, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium))
                }
            }
        }
    }
}

/**
 * The Live View, with iOS's security posture: HTTPS browserbase.com navigation only, no file or content
 * access, no pop-ups, downloads or permission grants, and a bridge that only the Browserbase origin can reach.
 * Native text and keys go through the Impo API, never through this page.
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor", "ClickableViewAccessibility")
private class BrowserLiveWebView(context: Context, private val location: (String) -> Unit, private val disconnected: () -> Unit) : WebView(context) {
    var interactive = false
    private var released = false
    private val documentStart = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    private var touchMode: Boolean? = null
    init {
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture = true
            cacheMode = WebSettings.LOAD_NO_CACHE
            safeBrowsingEnabled = true
        }
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        isVerticalScrollBarEnabled = false; isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
        setDownloadListener { _, _, _, _, _ -> }
        // Watching (agent control or a pending command) leaves the page untouchable, as on iOS.
        setOnTouchListener { _, _ -> !interactive }
        val rules = setOf(BrowserViewerPolicy.BRIDGE_ORIGIN)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) WebViewCompat.addWebMessageListener(this, "impoBrowser", rules) { _, message, origin, _, _ ->
            if (released || origin.toString().trimEnd('/') != BrowserViewerPolicy.BRIDGE_ORIGIN) return@addWebMessageListener
            val value = BrowserViewerPolicy.bridgeMessage(message.data) ?: return@addWebMessageListener
            value.url?.let(location)
            if (value.disconnected) disconnected()
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) WebViewCompat.addDocumentStartJavaScript(this, BRIDGE, rules)
        webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) { request.deny() }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = !BrowserViewerPolicy.allowsNavigation(request.url.toString())
            @Deprecated("Required for older WebView versions")
            override fun shouldOverrideUrlLoading(view: WebView, url: String) = !BrowserViewerPolicy.allowsNavigation(url)
            override fun onPageFinished(view: WebView, url: String) {
                // Older WebViews without document-start scripts get the bridge in the main frame once it loads.
                if (!documentStart && !released && url.startsWith(BrowserViewerPolicy.BRIDGE_ORIGIN + "/")) evaluateJavascript(BRIDGE, null)
                touchMode?.let { applyTouchMode(it) }
            }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) { if (request.isForMainFrame && !released) disconnected() }
            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) { handler.cancel(); if (!released) disconnected() }
            // A crashed renderer must not take the app with it; Refresh connection creates a new view.
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { if (!released) disconnected(); return true }
        }
    }
    fun open(url: String) { if (BrowserViewerPolicy.allowsNavigation(url)) loadUrl(url) else disconnected() }
    fun setTouchMode(value: Boolean) { if (touchMode != value) { touchMode = value; applyTouchMode(value) } }
    private fun applyTouchMode(value: Boolean) { if (!released) evaluateJavascript("window.impoTouchMode = $value;", null) }
    /** Leaves nothing behind: the app's only other WebView blocks network loads and storage, so this matches iOS's non-persistent store. */
    fun release() {
        released = true
        stopLoading()
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) WebViewCompat.removeWebMessageListener(this, "impoBrowser")
        loadUrl("about:blank")
        clearHistory(); clearCache(true)
        WebStorage.getInstance().deleteAllData()
        CookieManager.getInstance().removeAllCookies(null)
        destroy()
    }
    companion object {
        // Compatibility shim for the tested Browserbase canvas viewer, shared with iOS. Native input stays on the Impo API.
        val BRIDGE = """
        if (location.protocol === 'https:' && location.hostname === 'www.browserbase.com' && !window.impoBridgeInstalled) {
          window.impoBridgeInstalled = true;
          if (window.impoTouchMode === undefined) window.impoTouchMode = true;
          const post = message => { try { impoBrowser.postMessage(JSON.stringify(message)); } catch (_) {} };
          let canvas = null, lastURL = '', start = null, previous = null, moved = false;
          const roots = root => [root, ...[...root.querySelectorAll('*')].flatMap(node => node.shadowRoot ? roots(node.shadowRoot) : [])];
          setInterval(() => {
            for (const root of roots(document)) {
              if (!root.querySelector('[data-impo-style]')) {
                const style = document.createElement('style'); style.dataset.impoStyle = 'true';
                style.textContent = '.screencast-navigation{display:none!important}.screencast-viewport{border-radius:0!important}';
                (root.head || root).appendChild(style);
              }
              const name = 'Use mouse';
              const button = [...root.querySelectorAll('button')].find(b => b.title === name || b.getAttribute('aria-label') === name);
              if (button && !button.disabled) button.click();
              const address = root.querySelector('input[aria-label="Address bar"],input[title="Address bar"]');
              if (address && address.value !== lastURL) { lastURL = address.value; post({url:lastURL}); }
            }
          }, 700);
          for (const touch of ['touchstart','touchmove','touchend','touchcancel']) {
            document.addEventListener(touch, event => {
              if (touch === 'touchstart') {
                canvas = event.composedPath().find(node => node.tagName === 'CANVAS');
                start = event.changedTouches[0]; previous = start; moved = false;
              }
              const point = event.changedTouches[0]; if (!canvas || !point) return;
              event.preventDefault();
              const mouse = type => canvas.dispatchEvent(new MouseEvent(type, {bubbles:true,composed:true,cancelable:true,
                clientX:point.clientX,clientY:point.clientY,button:0,detail:1,buttons:type === 'mouseup' ? 0 : 1}));
              if (!window.impoTouchMode) {
                mouse(touch === 'touchstart' ? 'mousedown' : touch === 'touchmove' ? 'mousemove' : 'mouseup');
              } else if (touch === 'touchmove' && start && previous) {
                if (Math.hypot(point.clientX-start.clientX,point.clientY-start.clientY) > 6) moved = true;
                if (moved) canvas.dispatchEvent(new WheelEvent('wheel', {bubbles:true,cancelable:true,
                  clientX:point.clientX,clientY:point.clientY,deltaX:previous.clientX-point.clientX,deltaY:previous.clientY-point.clientY}));
                previous = point;
              } else if (touch === 'touchend' && !moved) { mouse('mousedown'); mouse('mouseup'); }
              if (touch === 'touchend' || touch === 'touchcancel') { canvas = null; start = null; previous = null; }
            }, {capture:true,passive:false});
          }
          window.addEventListener('message', event => {
            if (event.data === 'browserbase-disconnected') post({state:'disconnected'});
          });
        }
        """.trimIndent()
    }
}
