package ai.impo.ui

import androidx.compose.ui.res.stringResource
import ai.impo.R
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal fun linkedMessageText(text: String, links: List<MessageLink>, color: Color): AnnotatedString = buildAnnotatedString {
    append(text)
    val style = SpanStyle(color = color, textDecoration = TextDecoration.Underline)
    for (link in links) addStyle(style, link.start, link.end)
}

internal fun messageLinkAt(links: List<MessageLink>, layout: TextLayoutResult, position: Offset): MessageLink? {
    if (links.isEmpty()) return null
    val offset = layout.getOffsetForPosition(position)
    return links.firstOrNull { link ->
        (maxOf(link.start, offset - 1)..minOf(link.end - 1, offset)).any { layout.getBoundingBox(it).inflate(4f).contains(position) }
    }
}

internal fun openMessageLink(context: Context, link: MessageLink, openShared: ((String) -> Boolean)?, ask: (MessageLink) -> Unit) {
    if (link.kind != MessageLink.Kind.Url) return ask(link)
    if (openShared?.invoke(link.href) != true && !openInviteLink(context, link.href)) runCatching { openWeb(context, link.href) }
}

internal fun openInviteLink(context: Context, href: String): Boolean {
    ai.impo.client.FamilyEverydayRules.inviteCode(href) ?: return false
    return runCatching {
        context.startActivity(android.content.Intent(context, ai.impo.MainActivity::class.java).setAction(android.content.Intent.ACTION_VIEW)
            .setData(android.net.Uri.parse(href.trim())).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }.isSuccess
}

@Composable internal fun PhoneText(text: String, color: Color, style: TextStyle, modifier: Modifier = Modifier,
    textDecoration: TextDecoration? = null) {
    val context = LocalContext.current
    val visible = LocalTabVisible.current
    var selected by remember(text) { mutableStateOf<MessageLink?>(null) }
    val links = remember(text) { messageLinks(text).filter { it.kind == MessageLink.Kind.Phone } }
    val tint = LocalImpoColors.current.link
    val shown = remember(text, links, tint, visible) {
        buildAnnotatedString {
            append(text)
            if (visible) for (link in links) {
                addLink(LinkAnnotation.Clickable(link.href, TextLinkStyles(SpanStyle(color = tint, textDecoration = TextDecoration.Underline))) {
                    selected = link
                }, link.start, link.end)
            }
        }
    }
    Text(shown, modifier, color = color, style = style, textDecoration = textDecoration)
    LaunchedEffect(visible) { if (!visible) selected = null }
    selected?.let { MessageContactDialog(it, context) { selected = null } }
}

@Composable internal fun MessageContactDialog(link: MessageLink, context: Context, dismiss: () -> Unit) {
    val phone = link.kind == MessageLink.Kind.Phone
    AlertDialog(onDismissRequest = dismiss, title = { Text(link.text) },
        confirmButton = {
            TextButton({
                dismiss()
                runCatching { context.startActivity(Intent(if (phone) Intent.ACTION_DIAL else Intent.ACTION_SENDTO, Uri.parse(link.href))) }
            }, Modifier.testTag("message.link.open")) { Text(if (phone) stringResource(R.string.message_text_call) else stringResource(R.string.message_text_send_email)) }
        },
        dismissButton = {
            TextButton({
                dismiss()
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(link.text, link.text))
            }, Modifier.testTag("message.link.copy")) { Text(if (phone) stringResource(R.string.message_text_copy_number) else stringResource(R.string.message_text_copy_address)) }
        })
}

@Composable internal fun MessageQuoteBox(quote: String, modifier: Modifier = Modifier) {
    val preview = remember(quote) { QuotedDraft.preview(quote) }
    val description = stringResource(R.string.chat_parity_quoted, preview)
    Box(modifier.background(Sage, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 6.dp)
        .clearAndSetSemantics { contentDescription = description }) {
        Text(preview, color = Muted, fontSize = 14.sp, lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable internal fun FullMessageDialog(text: String, openShared: ((String) -> Boolean)?, close: () -> Unit) {
    val openURL by rememberUpdatedState(openShared)
    val context = LocalContext.current
    val ink = Ink.toArgb()
    val tint = LocalImpoColors.current.link.toArgb()
    var contact by remember { mutableStateOf<MessageLink?>(null) }
    var copied by remember { mutableStateOf(false) }
    contact?.let { MessageContactDialog(it, context) { contact = null } }
    DriveDocumentFrame(stringResource(R.string.chat_message_full_title), close, closeLabel = R.string.common_close, toolbar = {
        TextButton({
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, text))
            copied = true
        }, Modifier.testTag("message.full.copy")) { Text(stringResource(if (copied) R.string.message_actions_copied else R.string.common_copy)) }
    }) {
        AndroidView(modifier = Modifier.fillMaxSize().testTag("message.full.text"), factory = { viewContext ->
            val words = android.widget.TextView(viewContext).apply {
                textSize = ChatTextSp
                setTextColor(ink)
                setLinkTextColor(tint)
                val density = resources.displayMetrics.density
                setLineSpacing(4 * density, 1f)
                val side = (22 * density).toInt()
                setPadding(side, side / 2, side, side * 2)
                setTextIsSelectable(true)
                movementMethod = android.text.method.LinkMovementMethod.getInstance()
                this.text = android.text.SpannableString(text).apply {
                    for (link in messageLinks(text)) setSpan(object : android.text.style.ClickableSpan() {
                        override fun onClick(widget: android.view.View) = openMessageLink(context, link, openURL) { contact = it }
                    }, link.start, link.end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            android.widget.ScrollView(viewContext).apply { addView(words) }
        })
    }
}
