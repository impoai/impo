package ai.impo.ui

import ai.impo.appString
import ai.impo.R
import ai.impo.text
import ai.impo.label
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.text.style.ClickableSpan
import android.widget.FrameLayout
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import io.noties.markwon.MarkwonVisitor
import io.noties.markwon.MarkwonConfiguration
import io.noties.markwon.LinkResolver
import io.noties.markwon.MarkwonSpansFactory
import io.noties.markwon.core.CoreProps
import io.noties.markwon.core.spans.LinkSpan
import org.commonmark.node.Link
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.graphics.Typeface
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.ext.latex.JLatexMathPlugin
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.inlineparser.MarkwonInlineParserPlugin
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.*
import org.commonmark.node.Text as MarkdownText
import org.commonmark.parser.Parser
import kotlin.math.ceil
import kotlin.math.max

/** A selection owns a frozen snapshot even if a stream finishes or replaces its text. */
internal class ResponseSnapshot(initial: String = "") {
    private var latest = initial
    private var held: String? = null
    val displayed: String get() = held ?: latest
    val selecting: Boolean get() = held != null
    fun receive(value: String): String { latest = value; return displayed }
    fun begin(): String { if (held == null) held = latest; return displayed }
    fun end(): String { held = null; return latest }
}

internal data class MathEquation(val original: String, val body: String, val display: Boolean, val complete: Boolean)
internal data class ProtectedMath(val text: String, val equations: Map<String, MathEquation>) {
    fun restore(value: String): String = equations.entries.fold(value) { result, (token, equation) -> result.replace(token, equation.original) }
    fun markdown(value: String): String = equations.entries.fold(value) { result, (token, equation) ->
        result.replace(token, when {
            !equation.complete -> equation.original.replace("\\", "\\\\").replace("$", "\\$")
            equation.display -> "\n\n$$\n${equation.body}\n$$\n\n"
            else -> "$$${equation.body}$$"
        })
    }
}

/** Recognize math before CommonMark. Code, currency and unfinished equations remain literal. */
internal fun protectResponseMath(source: String): ProtectedMath {
    var prefix = "IMPOMATHTOKEN"
    while (source.contains(prefix)) prefix += "X"
    val equations = linkedMapOf<String, MathEquation>()
    val output = StringBuilder()
    var i = 0
    var fence: Pair<Char, Int>? = null
    fun escaped(index: Int): Boolean { var cursor = index - 1; var count = 0; while (cursor >= 0 && source[cursor] == '\\') { count++; cursor-- }; return count % 2 == 1 }
    fun matches(value: String, index: Int) = source.startsWith(value, index)
    while (i < source.length) {
        if (i == 0 || source[i - 1] == '\n') {
            val end = source.indexOf('\n', i).takeIf { it >= 0 } ?: source.length
            val line = source.substring(i, end)
            val spaces = line.takeWhile { it == ' ' }.length
            val trimmed = line.drop(spaces)
            val first = trimmed.firstOrNull()
            val run = trimmed.takeWhile { it == first }.length
            if (spaces <= 3 && first in listOf('`', '~') && run >= 3) {
                if (fence == null) fence = first!! to run
                else if (first == fence!!.first && run >= fence!!.second && trimmed.drop(run).isBlank()) fence = null
                output.append(line); i = end
                if (i < source.length) { output.append('\n'); i++ }
                continue
            }
            if (fence != null || spaces >= 4 || line.startsWith('\t')) {
                output.append(line); i = end
                if (i < source.length) { output.append('\n'); i++ }
                continue
            }
        }
        if (source[i] == '`' && !escaped(i)) {
            val count = source.substring(i).takeWhile { it == '`' }.length
            var end = i + count
            while (end < source.length) {
                if (source[end] == '`') {
                    val closing = source.substring(end).takeWhile { it == '`' }.length
                    end += closing
                    if (closing == count) break
                } else end++
            }
            output.append(source.substring(i, end)); i = end; continue
        }
        var consumed = false
        for ((open, close, display) in listOf(Triple("\\[", "\\]", true), Triple("\\(", "\\)", false), Triple("$$", "$$", true), Triple("$", "$", false))) {
            if (!matches(open, i) || escaped(i)) continue
            val start = i + open.length
            if (start >= source.length) continue
            if (open == "$" && (source[start].isWhitespace() || source[start] == '$')) continue
            var end = start
            while (end < source.length) {
                if (!display && (source[end] == '\n' || source[end] == '`')) break
                if (matches(close, end) && !escaped(end)) {
                    if (end == start || (open == "$" && (source[end - 1].isWhitespace() || source.getOrNull(end + 1)?.isDigit() == true))) break
                    val token = "${prefix}${equations.size}END"
                    equations[token] = MathEquation(source.substring(i, end + close.length), source.substring(start, end), display, true)
                    output.append(token); i = end + close.length; consumed = true; break
                }
                end++
            }
            if (!consumed && open != "$") {
                val token = "${prefix}${equations.size}END"
                equations[token] = MathEquation(source.substring(i, end), source.substring(start, end), display, false)
                output.append(token); i = end; consumed = true
            }
            if (consumed) break
        }
        if (!consumed) {
            // Markwon's math extension uses $$ for inline math; escape only literal dollars.
            if (source[i] == '$' && !escaped(i)) output.append('\\')
            output.append(source[i]); i++
        }
    }
    return ProtectedMath(output.toString(), equations)
}

internal fun isSafeResponseLink(link: String): Boolean = runCatching {
    val uri = java.net.URI(link)
    uri.scheme?.lowercase() in setOf("https", "http") && !uri.host.isNullOrBlank()
}.getOrDefault(false)

/**
 * `[label](ai.impo://photos/<deviceId>/<ids>)` in a reply (contracts/photo-life.md, Photo links): a link opens only when it
 * names this phone's registered device ([device], read at each render) and has photos; any other photo link is its label
 * as plain text. [open] shows the photos, only those the photo access still lets Impo read.
 */
class PhotoLinks(val device: () -> String?, val open: (label: String, ids: List<String>) -> Unit) {
    fun ids(link: String): List<String>? {
        val own = device()?.lowercase() ?: return null
        val (named, ids) = ai.impo.photos.PhotoLifeRules.photoLinkTarget(link.trim().removePrefix("<").removeSuffix(">")) ?: return null
        return ids.takeIf { named == own && it.isNotEmpty() }
    }
}

/** The photo links of the replies below; null (Web-like text) where this build has no photo index or a Family is open. */
val LocalPhotoLinks = compositionLocalOf<PhotoLinks?> { null }

val LocalRewindLinks = compositionLocalOf<((ai.impo.client.RewindLink) -> Unit)?> { null }

/** `[label](ai.impo://reply)` sends its label as the user's next message (`contracts/reply-parts.md`). */
internal fun isReplyLink(link: String): Boolean = link.trim().removePrefix("<").removeSuffix(">").equals("ai.impo://reply", ignoreCase = true)

/** A reply whose last block is a list made only of reply links: the text before it, and the labels in list order. */
internal data class ReplyChips(val body: String, val labels: List<String>)
private val replyLinkItem = Regex("^ {0,3}(?:[-*+]|\\d{1,9}[.)])[ \t]+(\\[(?:[^\\[\\]\\\\]|\\\\.)+]\\(\\s*<?ai\\.impo://reply>?\\s*\\))\\s*$", RegexOption.IGNORE_CASE)
private val listItemStart = Regex("^ {0,3}(?:[-*+]|\\d{1,9}[.)])(?:[ \t]|$)")
private val fenceLine = Regex("^ {0,3}(`{3,}|~{3,})")
private val quoteLine = Regex("^ {0,3}>")
private val quoteInterrupt = Regex("^ {0,3}(?:[-*+][ \t]|\\d{1,9}[.)][ \t]|#{1,6}(?:[ \t]|$)|`{3,}|~{3,}|(?:[-*_][ \t]*){3,}$)")
internal fun trailingReplyLinks(source: String): ReplyChips? {
    val lines = source.trimEnd().split('\n')
    var start = lines.size
    while (start > 0 && (lines[start - 1].isBlank() || replyLinkItem.matches(lines[start - 1]))) start--
    val items = lines.subList(start, lines.size).filter { it.isNotBlank() }
    if (items.isEmpty()) return null
    // The line above must end the list: another item or an indented continuation means a mixed list.
    lines.getOrNull(start - 1)?.let { above -> if (listItemStart.containsMatchIn(above) || above.first().isWhitespace()) return null }
    // A list inside an unclosed fence is code.
    var fence: String? = null
    lines.subList(0, start).forEach { line -> fenceLine.find(line)?.groupValues?.get(1)?.let { marker ->
        if (fence == null) fence = marker else if (marker.first() == fence!!.first() && marker.length >= fence!!.length && line.trim() == marker) fence = null
    } }
    if (fence != null) return null
    return ReplyChips(lines.subList(0, start).joinToString("\n").trimEnd(), items.map { plainResponseText(replyLinkItem.find(it)!!.groupValues[1]) })
}

internal enum class ResponseBlockKind { MARKDOWN, CODE, TABLE, MATH, QUOTE }
/** [copy] is a QUOTE block's readable text for its Copy button. */
internal data class ResponseBlock(val kind: ResponseBlockKind, val text: String, val language: String = "", val columns: Int = 1, val copy: String = "")
private fun tableCells(line: String) = line.trim().removePrefix("|").removeSuffix("|").split(Regex("(?<!\\\\)\\|"))
internal fun responseBlocks(source: String): List<ResponseBlock> {
    val protected = protectResponseMath(source)
    val result = mutableListOf<ResponseBlock>()
    fun markdownBlocks(value: String) {
        val lines = value.split('\n'); val prose = mutableListOf<String>(); var index = 0; var inList = false
        fun flush() { if (prose.any { it.isNotBlank() }) result += ResponseBlock(ResponseBlockKind.MARKDOWN, protected.markdown(prose.joinToString("\n"))); prose.clear() }
        while (index < lines.size) {
            val match = Regex("^ {0,3}(`{3,}|~{3,})(.*)$").find(lines[index])
            if (match != null) {
                flush(); val marker = match.groupValues[1]; val body = mutableListOf<String>(); index++
                while (index < lines.size && !Regex("^ {0,3}${Regex.escape(marker.first().toString())}{${marker.length},}\\s*$").matches(lines[index])) body += lines[index++]
                if (index < lines.size) index++
                result += ResponseBlock(ResponseBlockKind.CODE, protected.restore(body.joinToString("\n")), match.groupValues[2].trim())
                continue
            }
            if ((lines[index].startsWith("    ") || lines[index].startsWith('\t')) && (index == 0 || lines[index - 1].isBlank())) {
                flush(); val body = mutableListOf<String>()
                while (index < lines.size && (lines[index].startsWith("    ") || lines[index].startsWith('\t') || lines[index].isBlank())) {
                    body += lines[index].removePrefix("    ").removePrefix("\t"); index++
                }
                result += ResponseBlock(ResponseBlockKind.CODE, protected.restore(body.joinToString("\n").trimEnd('\n')))
                continue
            }
            if (index + 1 < lines.size && lines[index].contains('|') && tableCells(lines[index + 1]).all { Regex(":?-{3,}:?").matches(it.trim()) }) {
                flush(); val table = mutableListOf(lines[index], lines[index + 1]); val columns = tableCells(lines[index]).size; index += 2
                while (index < lines.size && lines[index].contains('|') && lines[index].isNotBlank()) table += lines[index++]
                result += ResponseBlock(ResponseBlockKind.TABLE, protected.markdown(table.joinToString("\n")), columns = columns)
                continue
            }
            // A top-level blockquote is its own block so it can carry a Copy button. An indented
            // quote under a list item belongs to that item.
            val line = lines[index]
            if (line.isNotBlank()) inList = if (listItemStart.containsMatchIn(line)) true else inList && line.first().isWhitespace()
            if (quoteLine.containsMatchIn(line) && !(inList && line.first().isWhitespace())) {
                flush(); inList = false; val body = mutableListOf(line); index++
                while (index < lines.size && lines[index].isNotBlank()) {
                    val next = lines[index]
                    // A lazy line continues the quote's paragraph unless it starts another block.
                    if (!quoteLine.containsMatchIn(next) && (quoteLine.replace(body.last(), "").isBlank() || quoteInterrupt.containsMatchIn(next))) break
                    body += next; index++
                }
                val markdown = body.joinToString("\n")
                result += ResponseBlock(ResponseBlockKind.QUOTE, protected.markdown(markdown), copy = plainResponseText(protected.restore(markdown)))
                continue
            }
            prose += lines[index++]
        }
        flush()
    }
    var remainder = protected.text
    while (remainder.isNotEmpty()) {
        val next = protected.equations.entries.filter { it.value.display && it.value.complete }.mapNotNull { entry -> remainder.indexOf(entry.key).takeIf { it >= 0 }?.let { Triple(it, entry.key, entry.value) } }.minByOrNull { it.first }
        if (next == null) { markdownBlocks(remainder); break }
        markdownBlocks(remainder.substring(0, next.first))
        result += ResponseBlock(ResponseBlockKind.MATH, "$$\n${next.third.body}\n$$")
        remainder = remainder.substring(next.first + next.second.length)
    }
    return result
}

internal fun plainResponseText(source: String): String {
    val math = protectResponseMath(source)
    val parser = Parser.builder().extensions(listOf(TablesExtension.create(), StrikethroughExtension.create())).build()
    fun read(node: Node): String {
        fun children(): String { val out = StringBuilder(); var child = node.firstChild; while (child != null) { out.append(read(child)); child = child.next }; return out.toString() }
        return when (node) {
            is MarkdownText -> node.literal
            is Code -> node.literal
            is FencedCodeBlock -> node.literal + "\n"
            is IndentedCodeBlock -> node.literal + "\n"
            is SoftLineBreak, is HardLineBreak -> "\n"
            is Heading, is Paragraph -> children() + "\n\n"
            is ThematicBreak -> "—\n\n"
            is ListItem -> "• ${children().trim()}\n"
            is HtmlInline -> node.literal
            is HtmlBlock -> node.literal + "\n"
            else -> when (node.javaClass.simpleName) { "TableCell" -> children() + "\t"; "TableRow" -> children().trimEnd('\t') + "\n"; else -> children() }
        }
    }
    return math.restore(read(parser.parse(math.text))).trim()
}

internal class ResponsePhone(val link: MessageLink) : CustomNode()

internal fun linkResponsePhones(node: Node) =
    linkResponseText(node, { text -> messageLinks(text.literal).filter { it.kind == MessageLink.Kind.Phone } }, ::ResponsePhone)

internal fun linkResponseAddresses(node: Node) = linkResponseText(node, { text ->
    val next = text.next
    replyAddresses(text.literal, joined = next != null && next !is SoftLineBreak && next !is HardLineBreak)
}) { link -> Link(link.href, null).apply { appendChild(MarkdownText(link.text)) } }

private fun linkResponseText(node: Node, find: (MarkdownText) -> List<MessageLink>, make: (MessageLink) -> Node) {
    when (node) {
        is Link, is org.commonmark.node.Image -> Unit
        is MarkdownText -> {
            val text = node.literal
            val links = find(node)
            if (links.isEmpty()) return
            var last = 0
            for (link in links) {
                if (last < link.start) node.insertBefore(MarkdownText(text.substring(last, link.start)))
                node.insertBefore(make(link))
                last = link.end
            }
            if (last < text.length) node.insertBefore(MarkdownText(text.substring(last)))
            node.unlink()
        }
        else -> {
            var child = node.firstChild
            while (child != null) {
                val next = child.next
                linkResponseText(child, find, make)
                child = next
            }
        }
    }
}

/**
 * [replyParts] turns on a chat reply's parts (`contracts/reply-parts.md`): a Copy button on each
 * top-level blockquote and reply links. [onReplyLink] sends a link's label; null renders the links disabled.
 * [menuText] is what the long-press menu copies and shares when [text] is one piece of a longer answer
 * (text between widgets); by default it is [text].
 */
@Composable
fun RichResponse(text: String, modifier: Modifier = Modifier, streaming: Boolean = false, onSelectionChanged: (Boolean) -> Unit = {}, showActions: Boolean = true,
    messageActions: ResponseMessageActions? = null, selectable: Boolean = true, onMenuClosed: () -> Unit = {},
    replyParts: Boolean = false, onReplyLink: ((String) -> Unit)? = null, menuText: String? = null, selection: MessageSelection? = null, part: Int = 0,
    chat: Boolean = false, phoneLinks: Boolean = false) {
    val context = LocalContext.current
    val visible = LocalTabVisible.current
    val colors = LocalImpoColors.current
    val snapshot = remember { ResponseSnapshot(text) }
    val holds = remember { ResponseHolds() }
    val native = remember { arrayOfNulls<ResponseNativeView>(1) }
    var selectionVersion by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf<String?>(null) }
    var menuActions by remember { mutableStateOf<ResponseMessageActions?>(null) }
    var phone by remember { mutableStateOf<MessageLink?>(null) }
    LaunchedEffect(visible) { if (!visible) phone = null }
    // Observe selection changes in composition, not just AndroidView.update:
    // ending native selection must derive the latest queued stream snapshot.
    val displayed = remember(text, selectionVersion) { snapshot.receive(text) }
    val selectionListener by rememberUpdatedState(onSelectionChanged)
    DisposableEffect(Unit) { onDispose { selectionListener(false) } }
    if (selection != null) DisposableEffect(selection, part) {
        selection.register(part, { started -> native[0]?.selectWhole(started) ?: started(false) }) { native[0]?.messageTextViews().orEmpty() }
        onDispose { selection.unregister(part) }
    }
    fun hold(change: ResponseHolds.() -> Unit) {
        val was = holds.held
        holds.change()
        if (holds.held == was) return
        if (holds.held) snapshot.begin() else snapshot.end()
        selectionVersion++
        selectionListener(holds.held)
    }
    fun closeMenu() { if (menu != null) onMenuClosed(); menu = null }
    val haptics = rememberHaptics()
    fun copy(value: String) { haptics.tap(); copyResponse(context, value) }
    fun share(value: String) = shareResponse(context, value)
    val composition = rememberCompositionContext()
    val chips = remember(displayed, replyParts) { if (replyParts) trailingReplyLinks(displayed) else null }
    val sendReply by rememberUpdatedState(onReplyLink)
    val menuSource by rememberUpdatedState(menuText)
    val photoLinks = LocalPhotoLinks.current
    val rewindLinks by rememberUpdatedState(LocalRewindLinks.current)
    val rewindLinked = rewindLinks != null
    val driveLinks by rememberUpdatedState(LocalDriveLinks.current)
    val driveLinked = driveLinks != null
    Column(modifier) {
        key(colors) { AndroidView(
            factory = { ResponseNativeView(it, colors) },
            update = { view ->
                native[0] = view
                view.setPageVisible(visible)
                view.composition = composition
                view.replyParts = replyParts
                view.chat = chat
                view.replyLink = onReplyLink?.let { { label: String -> sendReply?.invoke(label) } }
                view.photoLinks = photoLinks
                view.rewindLink = if (rewindLinked) ({ link: ai.impo.client.RewindLink -> rewindLinks?.invoke(link) }) else null
                view.driveLink = if (driveLinked) ({ link: ai.impo.client.DriveLink, label: String -> driveLinks?.openReply?.invoke(link, label) }) else null
                view.menuRequested = if (showActions && visible) ({ menuActions = messageActions; menu = snapshot.begin().let { menuSource ?: it }; hold { menuOpen = true } }) else null
                view.selectionEnabled = selectable && !showActions
                view.linksEnabled = selectable && visible
                view.openPhone = if (phoneLinks && !streaming) ({ link -> phone = link }) else null
                view.selectionChanged = { active -> hold { selecting = active } }
                view.render(chips?.body ?: displayed)
            },
            modifier = Modifier.fillMaxWidth().messageMenuAnchor(),
        ) }
        if (onReplyLink != null) chips?.let { ReplyChipRow(it.labels, onReplyLink) }
        val links = driveLinks
        if (showActions && links != null) {
            val files = remember(displayed) { ai.impo.client.DriveLink.all(displayed) }
            val notice = files.firstNotNullOfOrNull { (_, link) -> links.replyStatus(link)?.let { link to it } }
            if (notice != null) {
                val (link, status) = notice
                val label = stringResource(status.label)
                val noticeModifier = Modifier.testTag(status.tag).semantics { liveRegion = LiveRegionMode.Polite }
                if (status == DriveLinkStatus.TemporaryFailure) {
                    ComposerNoticeCard(label, noticeModifier, stringResource(R.string.common_retry) to { links.show(link) }, "drive.link.retry")
                } else {
                    Text(label, noticeModifier, color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    menu?.let { frozen -> MessageActionsDialog(frozen, menuActions,
        dismiss = { closeMenu(); hold { menuOpen = false } }, copy = { copy(frozen) },
        select = {
            closeMenu()
            hold { menuOpen = false; starting = true }
            val view = native[0]
            if (view == null) hold { starting = false } else view.selectPressed { hold { starting = false } }
        },
        share = { share(frozen) }) }
    phone?.let { MessageContactDialog(it, context) { phone = null } }
}

private class ResponseHolds {
    var menuOpen = false
    var starting = false
    var selecting = false
    val held: Boolean get() = menuOpen || starting || selecting
}

/** Reply links at the end of a reply: quiet secondary chips that wrap, in list order. */
@OptIn(ExperimentalLayoutApi::class)
@Composable private fun ReplyChipRow(labels: List<String>, send: ((String) -> Unit)?) {
    val haptics = rememberHaptics()
    FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("reply.chips"), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.forEachIndexed { index, label ->
            // iOS ChoiceChipStyle: 44dp sage capsule, 15sp regular, 12dp sides; an inactive chip fades to 45%.
            Button({ haptics.tap(); send?.invoke(label) }, Modifier.heightIn(min = 44.dp).testTag("reply.chip.$index"), enabled = send != null, shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = Sage, contentColor = Ink, disabledContainerColor = Sage.copy(alpha = .45f), disabledContentColor = Ink.copy(alpha = .45f)),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                Text(label, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

internal fun copyResponse(context: Context, value: String) = copyPlainText(context, plainResponseText(value))
internal fun copyPlainText(context: Context, value: String) =
    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(appString(R.string.rich_response_impo_response), value))
internal fun shareResponse(context: Context, value: String) =
    sharePlainText(context, plainResponseText(value))
internal fun sharePlainText(context: Context, value: String) =
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, value) }, appString(R.string.rich_response_share_message)))

/**
 * One Markdown renderer per palette and display scale, shared by every response view. Markwon
 * instances are reusable; building one per view (plugins, LaTeX, tables) cost CPU on every list row.
 * Per-view options come from [target], which is set only while that view renders on the main thread.
 */
private class ResponseRenderer(context: Context, colors: ImpoColors, density: Float, fontScale: Float) {
    var target: ResponseNativeView? = null
    val markwon: Markwon = Markwon.builder(context)
        .usePlugin(TablePlugin.create { builder ->
            builder.tableBorderColor(colors.border.toArgb()).tableBorderWidth(density.toInt().coerceAtLeast(1))
                .tableCellPadding((8 * density).toInt()).tableHeaderRowBackgroundColor(colors.code.toArgb())
                .tableOddRowBackgroundColor(colors.code.copy(alpha = .35f).toArgb()).tableEvenRowBackgroundColor(android.graphics.Color.TRANSPARENT)
        })
        .usePlugin(StrikethroughPlugin.create())
        .usePlugin(MarkwonInlineParserPlugin.create())
        .usePlugin(JLatexMathPlugin.create(16f * density * fontScale) { builder -> builder.inlinesEnabled(true); builder.errorHandler { latex, _ -> FormulaFallback(latex, 16f * density * fontScale, colors.ink.toArgb()) }; builder.theme().textColor(colors.ink.toArgb()).blockFitCanvas(false) })
        .usePlugin(object : AbstractMarkwonPlugin() {
            override fun beforeRender(node: Node) {
                linkResponseAddresses(node)
                if (target?.openPhone != null) linkResponsePhones(node)
            }
            override fun configureConfiguration(builder: MarkwonConfiguration.Builder) {
                builder.linkResolver(object : LinkResolver {
                    override fun resolve(view: View, link: String) {
                        // The clicked text's own response view decides; the renderer is shared.
                        if (generateSequence(view.parent) { it.parent }.filterIsInstance<ResponseNativeView>().firstOrNull()?.linksEnabled == false) return
                        val uri = Uri.parse(link)
                        if (!isSafeResponseLink(link)) return
                        if (openInviteLink(view.context, link)) return
                        runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                })
            }
            // A reply link is link-colored text that sends its label while active, plain text otherwise.
            override fun configureVisitor(builder: MarkwonVisitor.Builder) {
                builder.on(ResponsePhone::class.java) { visitor, number ->
                    val owner = target
                    val start = visitor.length()
                    visitor.builder().append(number.link.text)
                    visitor.builder().setSpan(ReplyLinkSpan(number.link.text, visitor.configuration().theme()) {
                        if (owner?.linksEnabled == true) owner.openPhone?.invoke(number.link)
                    }, start, visitor.length())
                }
                builder.on(Link::class.java) { visitor, link ->
                    val start = visitor.length()
                    visitor.visitChildren(link)
                    val photos = target?.photoLinks
                    val photoIds = photos?.ids(link.destination)
                    val reader = target
                    if (reader != null && linkNeedsUpdate(link.destination)) reader.linkNeedsUpdate = true
                    val rewind = if (reader?.rewindLink != null) ai.impo.client.RewindLink.parse(link.destination) else null
                    val drive = if (reader?.driveLink != null) ai.impo.client.DriveLink.parse(link.destination) else null
                    if (photos != null && photoIds != null) {
                        val label = visitor.builder().subSequence(start, visitor.length()).toString()
                        visitor.builder().setSpan(ReplyLinkSpan(label, visitor.configuration().theme()) { photos.open(it, photoIds) }, start, visitor.length())
                    } else if (reader != null && rewind != null) {
                        val label = visitor.builder().subSequence(start, visitor.length()).toString()
                        visitor.builder().setSpan(ReplyLinkSpan(label, visitor.configuration().theme()) { reader.rewindLink?.invoke(rewind) }, start, visitor.length())
                    } else if (reader != null && drive != null) {
                        val label = visitor.builder().subSequence(start, visitor.length()).toString()
                        visitor.builder().setSpan(ReplyLinkSpan(label, visitor.configuration().theme()) { reader.driveLink?.invoke(drive, it) }, start, visitor.length())
                    } else if (!isReplyLink(link.destination)) {
                        CoreProps.LINK_DESTINATION.set(visitor.renderProps(), link.destination)
                        visitor.setSpansForNodeOptional(link, start)
                    } else {
                        val owner = target
                        if (owner != null && owner.replyParts && owner.replyLink != null) {
                            val label = visitor.builder().subSequence(start, visitor.length()).toString()
                            visitor.builder().setSpan(ReplyLinkSpan(label, visitor.configuration().theme()) { owner.replyLink?.invoke(it) }, start, visitor.length())
                        }
                    }
                }
            }
            // A link to a Sandbox path or another non-web destination cannot open on the device
            // (delivered files appear as cards instead), so it renders as its text only.
            override fun configureSpansFactory(builder: MarkwonSpansFactory.Builder) {
                builder.appendFactory(org.commonmark.node.BlockQuote::class.java) { _, _ -> android.text.style.ForegroundColorSpan(colors.muted.toArgb()) }
                builder.setFactory(Link::class.java) { configuration, props ->
                    val destination = CoreProps.LINK_DESTINATION.require(props)
                    if (isSafeResponseLink(destination)) LinkSpan(configuration.theme(), destination, configuration.linkResolver()) else null
                }
            }
            override fun configureTheme(builder: MarkwonTheme.Builder) {
                // iOS ResponseTypography: headings 21/19/17sp medium, muted bullets, a strong-hairline quote rule.
                builder.linkColor(colors.link.toArgb()).headingTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
                    .headingTextSizeMultipliers(floatArrayOf(1.3125f, 1.1875f, 1.0625f, 1.0625f, 1.0625f, 1.0625f))
                    .headingBreakHeight(0)
                    .listItemColor(colors.muted.toArgb()).bulletWidth((5 * density).toInt())
                    .codeBackgroundColor(colors.code.toArgb()).codeBlockBackgroundColor(colors.raisedPaper.toArgb())
                    .blockQuoteWidth((2 * density).toInt().coerceAtLeast(1)).blockQuoteColor(colors.borderStrong.toArgb())
            }
        }).build()

    fun render(owner: ResponseNativeView, view: TextView, markdown: String) {
        target = owner
        try { markwon.setMarkdown(view, markdown) } finally { target = null }
    }

    companion object {
        private data class Key(val colors: ImpoColors, val density: Float, val fontScale: Float)
        private val cache = LinkedHashMap<Key, ResponseRenderer>(4, .75f, true)
        /** Main thread only, like the views that use it. */
        fun of(context: Context, colors: ImpoColors): ResponseRenderer {
            val resources = context.resources
            val key = Key(colors, resources.displayMetrics.density, resources.configuration.fontScale)
            return cache.getOrPut(key) { ResponseRenderer(context.applicationContext, colors, key.density, key.fontScale) }.also {
                while (cache.size > 4) cache.remove(cache.keys.first())
            }
        }
    }
}

private class ResponseNativeView(context: Context, private val colors: ImpoColors) : LinearLayout(context) {
    var selectionChanged: (Boolean) -> Unit = {}
    var menuRequested: (() -> Unit)? = null
    var selectionEnabled = true
    var linksEnabled = true
    var openPhone: ((MessageLink) -> Unit)? = null
    var replyParts = false
    var linkNeedsUpdate = false
    var chat = false
    /** Sends a reply link's label; null while the links are inactive. */
    var replyLink: ((String) -> Unit)? = null
    /** Opens this phone's photo links; null renders them as text. */
    var photoLinks: PhotoLinks? = null
    var rewindLink: ((ai.impo.client.RewindLink) -> Unit)? = null
    var driveLink: ((ai.impo.client.DriveLink, String) -> Unit)? = null
    var composition: CompositionContext? = null
    private var pressed: MessageTextView? = null
    fun setPageVisible(visible: Boolean) { if (!visible) { messageTextViews().forEach { it.endSelection() }; clearFocus() } }
    fun selectPressed(started: (Boolean) -> Unit) {
        val blocks = messageTextViews()
        val view = pressed?.takeIf { it in blocks && it.isAttachedToWindow }
        pressed = null
        if (view != null) view.selectPressedParagraph(started) else selectWholeMessage(blocks, started)
    }
    private var source: String? = null
    private var whole: MessageTextView? = null
    fun selectWhole(started: (Boolean) -> Unit) {
        val readable = messageTextViews().filter { it.text.isNotBlank() }
        val shown = source
        if (readable.size <= 1 || shown == null || whole != null) return selectWholeMessage(readable, started)
        val view = textBlock()
        val markdown = responseBlocks(shown).joinToString("\n\n") { block ->
            if (block.kind != ResponseBlockKind.CODE) block.text
            else "`".repeat(maxOf(3, (Regex("`+").findAll(block.text).maxOfOrNull { it.value.length } ?: 0) + 1)).let { fence -> "$fence${block.language}\n${block.text}\n$fence" }
        }
        runCatching { renderer.render(this, view, markdown); view.text = studyBlockGaps(view.text, (16 * density).toInt() - (view.lineHeight - view.paint.getFontMetricsInt(null)).coerceAtLeast(0)) }
            .onFailure { view.text = plainResponseText(shown) }
        removeAllViews()
        whole = view
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        view.selectAllInPlace { selected -> if (!selected) leaveWhole(); started(selected) }
    }
    private fun leaveWhole() {
        if (whole == null) return
        whole = null
        rendered = null
        source?.let(::render)
    }
    private fun textBlock(): MessageTextView = MessageTextView(context).apply {
        val size = if (chat) ChatTextSp else 16f
        textSize = size; setTextColor(colors.ink.toArgb()); setLinkTextColor(colors.link.toArgb()); selectionColor(colors.forest.toArgb())
        includeFontPadding = false; lineHeight = (size * (if (chat) ChatReplyLeading else 1.7f) * density * fontScale).toInt()
        setTextIsSelectable(selectionEnabled)
        selectionChanged = { active ->
            this@ResponseNativeView.selectionChanged(active)
            if (!active && whole === this) this@ResponseNativeView.post { leaveWhole() }
        }
        setPadding(0, (4 * density).toInt(), 0, (10 * density).toInt())
        if (this@ResponseNativeView.menuRequested != null) menuRequested = { pressed = this; this@ResponseNativeView.menuRequested?.invoke() }
    }
    private var rendered: List<Any?>? = null
    private val density = resources.displayMetrics.density
    private val fontScale = resources.configuration.fontScale
    private val renderer = ResponseRenderer.of(context, colors)
    init { orientation = VERTICAL; layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT) }
    fun render(source: String) {
        // A photo link becomes a link once this phone's device id is known.
        val key = listOf(source, replyParts && replyLink != null, photoLinks?.device(), rewindLink != null, driveLink != null, chat, openPhone != null)
        this.source = source
        if (rendered == key || whole != null) return
        rendered = key
        removeAllViews()
        linkNeedsUpdate = false
        responseBlocks(source).forEach { block ->
            val view = textBlock()
            if (block.kind == ResponseBlockKind.CODE) {
                // iOS code block: 14sp at 21sp leading, 12dp inset.
                view.typeface = Typeface.MONOSPACE; view.textSize = 14f; view.text = block.text
                view.lineHeight = (21f * density * fontScale).toInt()
                view.setPadding((12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt())
            } else runCatching { renderer.render(this, view, block.text); view.text = studyBlockGaps(view.text, (16 * density).toInt() - (view.lineHeight - view.paint.getFontMetricsInt(null)).coerceAtLeast(0)) }.onFailure { view.text = block.text }
            if (block.kind == ResponseBlockKind.MARKDOWN || (block.kind == ResponseBlockKind.QUOTE && !replyParts)) addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            else if (block.kind == ResponseBlockKind.QUOTE) {
                // The Copy button sits at the quote's top trailing corner; the text keeps clear of it.
                val frame = FrameLayout(context)
                view.setPaddingRelative(0, view.paddingTop, (44 * density).toInt(), view.paddingBottom)
                frame.addView(view, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                val copy = ComposeView(context).apply {
                    composition?.let { setParentCompositionContext(it) }
                    setContent { CopyAction("reply.quote.copy", copiedLabel = appString(R.string.rich_response_copied)) { copyPlainText(context, block.copy) } }
                }
                frame.addView(copy, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { topMargin = (-8 * density).toInt() })
                addView(frame, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            } else {
                val scroll = HorizontalScrollView(context).apply { isFillViewport = true; isHorizontalScrollBarEnabled = true }
                // iOS code block: surface fill, hairline border and 10dp corners.
                if (block.kind == ResponseBlockKind.CODE) {
                    val palette = colors
                    scroll.background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 10 * density; setColor(palette.raisedPaper.toArgb()); setStroke(density.toInt().coerceAtLeast(1), palette.border.toArgb())
                    }
                    scroll.clipToOutline = true
                }
                if (block.kind == ResponseBlockKind.TABLE) {
                    view.textSize = 14f
                    view.lineHeight = (21f * density * fontScale).toInt()
                    val rows = block.text.lines().filterIndexed { index, _ -> index != 1 }.map(::tableCells)
                    val cellWidth = rows.flatten().maxOfOrNull { view.paint.measureText(it.trim()) } ?: 0f
                    view.minWidth = (block.columns * (cellWidth + 24 * density).coerceIn(72 * density, 150 * density)).toInt()
                    scroll.isFocusable = true
                    scroll.contentDescription = appString(R.string.parity_reply_table)
                }
                if (block.kind == ResponseBlockKind.CODE) {
                    view.setHorizontallyScrolling(true)
                    view.minWidth = ceil(block.text.lines().maxOfOrNull { view.paint.measureText(it) } ?: 0f).toInt() + (24 * density).toInt()
                }
                if (block.kind == ResponseBlockKind.MATH) { view.setHorizontallyScrolling(true); view.minWidth = (resources.displayMetrics.widthPixels - 64 * density).toInt() }
                scroll.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                val content = if (block.kind == ResponseBlockKind.CODE) LinearLayout(context).apply {
                    orientation = VERTICAL
                    addView(ComposeView(context).apply {
                        composition?.let { setParentCompositionContext(it) }
                        setContent {
                            var copied by remember { mutableStateOf(false) }
                            LaunchedEffect(copied) { if (copied) { kotlinx.coroutines.delay(2_000); copied = false } }
                            Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(block.language.ifBlank { stringResource(R.string.parity_code) }, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                                TextButton({ copyPlainText(context, block.text); copied = true }, Modifier.testTag("reply.code.copy")) {
                                    Text(stringResource(if (copied) R.string.rich_response_copied else R.string.parity_copy_code))
                                }
                            }
                        }
                    }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                    addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                } else scroll
                addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = (8 * density).toInt() })
            }
        }
        if (linkNeedsUpdate) addView(android.widget.TextView(context).apply {
            text = appString(R.string.rich_response_link_needs_update)
            textSize = 13f
            setTextColor(colors.muted.toArgb())
        })
    }
}

/** A reply link: styled like other links, and it sends its label instead of opening anything. */
private class ReplyLinkSpan(private val label: String, private val theme: MarkwonTheme, private val send: (String) -> Unit) : ClickableSpan() {
    override fun onClick(widget: View) = send(label)
    override fun updateDrawState(ds: TextPaint) = theme.applyLinkStyle(ds)
}

/** The blank line between Markdown blocks is the study's 16dp prose gap, not a full 1.7 line. */
private fun studyBlockGaps(text: CharSequence, gap: Int): CharSequence {
    val result = android.text.SpannableStringBuilder(text)
    for (index in 0 until result.length - 1) if (result[index] == '\n' && result[index + 1] == '\n') {
        result.setSpan(android.text.style.LineHeightSpan { _, _, _, _, _, metrics ->
            metrics.ascent = metrics.descent - gap; metrics.top = metrics.ascent; metrics.bottom = metrics.descent
        }, index + 1, index + 2, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    return result
}

/** Unsupported TeX remains readable instead of becoming an empty drawable. */
private class FormulaFallback(private val source: String, size: Float, textColor: Int) : Drawable() {
    private val paint = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = size; color = textColor; typeface = Typeface.MONOSPACE }
    override fun getIntrinsicWidth(): Int = ceil(paint.measureText(source)).toInt().coerceAtLeast(1)
    override fun getIntrinsicHeight(): Int = ceil(paint.fontMetrics.descent - paint.fontMetrics.ascent).toInt().coerceAtLeast(1)
    override fun draw(canvas: Canvas) { canvas.drawText(source, bounds.left.toFloat(), bounds.top - paint.fontMetrics.ascent, paint) }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Deprecated in Android") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
