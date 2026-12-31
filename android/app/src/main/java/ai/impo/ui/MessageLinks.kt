package ai.impo.ui

internal data class MessageLink(val start: Int, val end: Int, val text: String, val kind: Kind, val href: String) {
    enum class Kind { Url, Email, Phone }
}

internal fun toymixCaption(text: String, id: String): String? {
    val lines = text.trim().lines()
    if (lines.size > 3 || lines.first().startsWith(">")) return null
    val index = lines.indexOfFirst { ai.impo.client.ToymixLink.of(it.trim())?.game == id }
    if (index < 0) return null
    return lines.filterIndexed { i, _ -> i != index }.joinToString("\n").trim()
        .takeIf { it.length <= 240 && messageLinks(it).isEmpty() }
}

private const val UrlChars = "A-Za-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%"
private const val Label = "[A-Za-z0-9](?:[A-Za-z0-9\\-]*[A-Za-z0-9])?"
private const val Area = "(?:\\+[0-9]{1,3}[ -]?)?\\([0-9]{2,4}\\)[ -]?"
private val areaPrefix = Regex("^$Area")
private val dialableDigits = Regex("(?:1[3-9][0-9]{9}|(?:400|800)[0-9]{7}|0[0-9]{9,11})")
private val candidate = java.util.regex.Pattern.compile(
    "([Hh][Tt][Tt][Pp][Ss]?://[$UrlChars]+)" +
        "|([A-Za-z0-9._%+\\-]+@$Label(?:\\.$Label){0,20}\\.[A-Za-z]{2,})" +
        "|((?:$Label\\.){1,20}[A-Za-z]{2,}(?::[0-9]{1,5})?(?:[/?#][$UrlChars]*)?)" +
        "|((?:$Area|\\+?)[0-9](?:[ -]?[0-9]){0,29})")

internal val messageLinkTopLevelDomains = ("com net org edu gov mil info biz io ai app dev co me cn hk tw mo jp kr sg my th vn ph in au nz uk us ca de fr it es nl " +
    "se fi dk ch ru br mx eu asia xyz top site online store shop tech cloud link live news blog wiki page art vip club " +
    "ink work design email fm tv cc ly gg so to im la").split(' ').toSet()

private const val Before = "@._-/+%&=~#$\\¥￥€£"
private const val Trailing = ".,;:!?'\"*"
private fun Char?.isAsciiAlnum() = this != null && (this in '0'..'9' || this in 'A'..'Z' || this in 'a'..'z')
private fun Char?.joins() = isAsciiAlnum() || (this != null && this in Before)

internal fun messageLinks(text: String): List<MessageLink> {
    val links = mutableListOf<MessageLink>()
    val matcher = candidate.matcher(text)
    var start = 0
    while (start < text.length) {
        val first = text[start]
        if (text.getOrNull(start - 1).joins() || !(first.isAsciiAlnum() || first == '+' || first == '(')) { start++; continue }
        matcher.region(start, text.length)
        val link = if (!matcher.lookingAt()) null else {
            val kind = when { matcher.group(2) != null -> MessageLink.Kind.Email; matcher.group(4) != null -> MessageLink.Kind.Phone; else -> MessageLink.Kind.Url }
            val end = if (kind == MessageLink.Kind.Url) trimmedEnd(text, start, matcher.end()) else matcher.end()
            accept(text, start, end, kind, scheme = matcher.group(1) != null)
        }
        if (link != null) links += link
        start = link?.end ?: (start + 1)
    }
    return links
}

private val replyAddress = Regex("https?://(?:[\\w\\-]+\\.)+([\\w\\-]+)(?::[0-9]{1,5})?([/?#].*)?", RegexOption.IGNORE_CASE)

internal fun replyAddresses(text: String, joined: Boolean = false): List<MessageLink> {
    if ("://" !in text) return emptyList()
    return messageLinks(text).filter { link ->
        if (link.kind != MessageLink.Kind.Url) return@filter false
        val address = replyAddress.matchEntire(link.text) ?: return@filter false
        val complete = text[link.end - 1].isAsciiAlnum()
        val next = text.getOrNull(link.end) ?: return@filter complete || !joined
        when {
            next == '\\' || next == '{' -> false
            next <= '\u007f' || !next.isLetterOrDigit() -> true
            else -> next >= '\u2e80' && complete && (address.groups[2] != null || address.groupValues[1].lowercase() in messageLinkTopLevelDomains)
        }
    }
}

private fun trimmedEnd(text: String, start: Int, end: Int): Int {
    var to = end
    while (to > start) {
        val c = text[to - 1]
        val part = text.substring(start, to)
        if (c in Trailing || (c == ')' && part.count { it == '(' } < part.count { it == ')' }) ||
            (c == ']' && part.count { it == '[' } < part.count { it == ']' })) to-- else break
    }
    return to
}

private fun accept(text: String, start: Int, end: Int, kind: MessageLink.Kind, scheme: Boolean): MessageLink? {
    val value = text.substring(start, end)
    val next = text.getOrNull(end)
    return when (kind) {
        MessageLink.Kind.Phone -> {
            if (next.isAsciiAlnum() || ((next == '.' || next == ',') && text.getOrNull(end + 1)?.let { it in '0'..'9' } == true)) return null
            val plus = value.startsWith('+')
            val area = areaPrefix.find(value)
            val number = value.drop(area?.value?.length ?: if (plus) 1 else 0)
            val groups = number.split(' ', '-')
            val digits = value.filter { it in '0'..'9' }
            val followingGroups = if (area == null) groups.drop(1) else groups
            if (digits.length !in 7..15 || followingGroups.any { it.length < if (plus) 2 else 3 }) return null
            if (!plus && area == null && groups.size == 1 && !dialableDigits.matches(digits)) return null
            MessageLink(start, end, value, kind, "tel:${if (plus) "+" else ""}$digits")
        }
        MessageLink.Kind.Email -> if (next.isAsciiAlnum() || next == '@') null else MessageLink(start, end, value, kind, "mailto:$value")
        MessageLink.Kind.Url -> {
            if (next.isAsciiAlnum() || next == '@') return null
            if (scheme) {
                val at = value.indexOf("://") + 3
                if (!value.getOrNull(at).isAsciiAlnum()) return null
                return MessageLink(start, end, value, kind, value.substring(0, at).lowercase() + value.substring(at))
            }
            val host = value.split(':', '/', '?', '#').first()
            if (!host.startsWith("www.", ignoreCase = true) && host.substringAfterLast('.').lowercase() !in messageLinkTopLevelDomains) return null
            MessageLink(start, end, value, kind, "https://$value")
        }
    }
}

private val lineBreaks = setOf("\n", "\r", "\r\n", "\u000B", "\u000C", "\u0085", "\u2028", "\u2029")
private val grapheme = java.util.regex.Pattern.compile("\\X")
internal const val FoldMaxLines = 20
internal const val FoldMaxCharacters = 1000
internal const val FoldShownRows = 12
internal const val FoldRowWidth = 36

internal fun messageFold(text: String): String? {
    var lines = 1
    var characters = 0
    var row = 1
    var column = 0
    var cut = -1
    val matcher = grapheme.matcher(text)
    while (matcher.find()) {
        val character = matcher.group()
        characters++
        if (character in lineBreaks) {
            lines++
            row++
            column = 0
        } else {
            val width = if (character.codePointAt(0) >= 0x1100) 2 else 1
            if (column + width > FoldRowWidth) { row++; column = 0 }
            column += width
        }
        if (cut < 0 && row > FoldShownRows) cut = matcher.start()
        if (lines > FoldMaxLines || characters > FoldMaxCharacters) return if (cut < 0) null else text.substring(0, cut).trimEnd() + "…"
    }
    return null
}

internal fun messageQuote(text: String): Pair<String?, String> {
    val split = QuotedDraft(text)
    return if (split.quote != null && split.body.isNotBlank()) split.quote to split.body else null to text
}
