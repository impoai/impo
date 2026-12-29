package ai.impo.data

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory

internal enum class PageAlign { Start, Center, End }
internal class PageRun(val text: String, val size: Float, val bold: Boolean = false, val color: Int? = null)
internal sealed interface PageBlock
internal class PageParagraph(val runs: List<PageRun>, val align: PageAlign = PageAlign.Start) : PageBlock {
    val text: String get() = runs.joinToString("") { it.text }
}
internal class PageTable(val rows: List<List<String>>) : PageBlock
internal class PageCell(val text: String, val number: Boolean = false)
internal class PageSheet(val rows: List<List<PageCell?>>, val widths: List<Float>) : PageBlock
internal class PagePicture(val bytes: ByteArray, val width: Float, val height: Float) : PageBlock

internal class PageBox(val x: Float, val y: Float, val width: Float, val height: Float, val blocks: List<PageBlock>,
    val anchor: PageAlign = PageAlign.Start, val fill: Int? = null)

internal class DocumentPage(val width: Float, val height: Float, val boxes: List<PageBox>, val background: Int = -1) {
    val blocks: List<PageBlock> get() = boxes.flatMap { it.blocks }
}

internal enum class DocumentPageKind { Text, Table, Word, Sheet, Slide }

internal object DocumentPages {
    private const val PAGE_WIDTH = 595f
    private const val PAGE_HEIGHT = 842f
    private const val MARGIN = 56f
    private const val TEXT_BYTES = 64 * 1024
    private const val PART_BYTES = 16L * 1024 * 1024
    private const val ROWS = 60
    private const val COLUMNS = 26
    private const val EMU = 12_700f

    fun kind(type: String, name: String, mediaType: String): DocumentPageKind? {
        val extension = name.substringAfterLast('/').let { if (it.lastIndexOf('.') > 0) it.substringAfterLast('.') else "" }.lowercase(Locale.ROOT)
        val media = mediaType.substringBefore(';').trim().lowercase(Locale.ROOT)
        fun open(vararg names: String, part: String) = extension in names || extension.isEmpty() && media.startsWith("application/vnd.openxmlformats-officedocument.$part.")
        return when (type) {
            "text" -> DocumentPageKind.Text
            "spreadsheet" -> when {
                extension == "csv" || extension == "tsv" || extension.isEmpty() && media in setOf("text/csv", "text/tab-separated-values") -> DocumentPageKind.Table
                open("xlsx", "xlsm", part = "spreadsheetml") -> DocumentPageKind.Sheet
                else -> null
            }
            "document" -> DocumentPageKind.Word.takeIf { open("docx", "docm", "dotx", part = "wordprocessingml") }
            "presentation" -> DocumentPageKind.Slide.takeIf { open("pptx", "pptm", "ppsx", part = "presentationml") }
            else -> null
        }
    }

    fun read(kind: DocumentPageKind, file: File, name: String = ""): DocumentPage? = when (kind) {
        DocumentPageKind.Text -> text(start(file))
        DocumentPageKind.Table -> table(start(file), name)
        DocumentPageKind.Word -> ZipFile(file).use { WordPage(OfficeParts(it)).read() }
        DocumentPageKind.Sheet -> ZipFile(file).use { SheetPage(OfficeParts(it)).read() }
        DocumentPageKind.Slide -> ZipFile(file).use { SlidePage(OfficeParts(it)).read() }
    }

    private fun start(file: File): String? = plainText(file.inputStream().use { stream ->
        val bytes = ByteArray(TEXT_BYTES)
        var size = 0
        while (size < bytes.size) { val count = stream.read(bytes, size, bytes.size - size); if (count < 0) break; size += count }
        bytes.copyOf(size)
    }, cut = file.length() > TEXT_BYTES)

    fun plainText(bytes: ByteArray, cut: Boolean = false): String? {
        fun starts(vararg mark: Int) = bytes.size >= mark.size && mark.indices.all { bytes[it].toInt() and 0xFF == mark[it] }
        fun decode(charset: Charset, from: Int, drop: Int = 0): String? = runCatching {
            charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, from, bytes.size - from - drop)).toString()
        }.getOrNull()
        fun whole(charset: Charset, from: Int) = (0..if (cut) minOf(3, bytes.size - from) else 0).firstNotNullOfOrNull { decode(charset, from, it) }
        val text = when {
            starts(0xFF, 0xFE) -> whole(Charsets.UTF_16LE, 2)
            starts(0xFE, 0xFF) -> whole(Charsets.UTF_16BE, 2)
            starts(0xEF, 0xBB, 0xBF) -> whole(Charsets.UTF_8, 3)
            bytes.any { it.toInt() == 0 } -> null
            else -> whole(Charsets.UTF_8, 0) ?: runCatching { Charset.forName("GB18030") }.getOrNull()?.let { whole(it, 0) } ?: String(bytes, Charsets.ISO_8859_1)
        }
        return text?.replace("\r\n", "\n")?.replace('\r', '\n')?.filter { it == '\n' || it == '\t' || !it.isISOControl() }?.takeIf(String::isNotBlank)
    }

    private fun page(blocks: List<PageBlock>, margin: Float = MARGIN): DocumentPage? = if (blocks.isEmpty()) null
        else DocumentPage(PAGE_WIDTH, PAGE_HEIGHT, listOf(PageBox(margin, margin, PAGE_WIDTH - 2 * margin, PAGE_HEIGHT - 2 * margin, blocks)))

    private fun text(text: String?): DocumentPage? =
        text?.let { page(it.trimStart('\n').lineSequence().take(90).map { line -> PageParagraph(listOf(PageRun(line.take(2_000), 10f))) }.toList()) }

    private fun table(text: String?, name: String): DocumentPage? {
        val rows = delimited(text ?: return null, if (name.endsWith(".tsv", ignoreCase = true) || '\t' in text.lineSequence().first()) '\t' else null)
        val columns = rows.maxOfOrNull { it.size } ?: return null
        val widths = List(minOf(columns, COLUMNS)) { column -> (rows.maxOf { it.getOrNull(column)?.length ?: 0 }.coerceIn(6, 28) * 5.4f) + 8f }
        return page(listOf(PageSheet(rows.map { row -> row.take(COLUMNS).map { cell -> PageCell(cell, cell.toBigDecimalOrNull() != null) } }, widths)), margin = 24f)
    }

    fun delimited(text: String, separator: Char?): List<List<String>> {
        val first = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
        val mark = separator ?: listOf(',', ';', '\t').maxBy { candidate -> first.count { it == candidate } }
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var index = 0
        fun endCell() { row.add(cell.toString().replace('\n', ' ').trim()); cell.clear() }
        while (index < text.length && rows.size < ROWS) {
            val character = text[index]
            when {
                quoted && character == '"' && text.getOrNull(index + 1) == '"' -> { cell.append('"'); index++ }
                character == '"' && (quoted || cell.isBlank()) -> quoted = !quoted
                quoted -> cell.append(character)
                character == mark -> endCell()
                character == '\n' -> { endCell(); if (row.any(String::isNotEmpty)) rows.add(row); row = mutableListOf() }
                else -> cell.append(character)
            }
            index++
        }
        if (rows.size < ROWS) { endCell(); if (row.any(String::isNotEmpty)) rows.add(row) }
        return rows
    }

    private class XmlNode(val name: String, val attributes: Map<String, String>) {
        val children = ArrayList<XmlNode>()
        val text = StringBuilder()
        operator fun get(attribute: String): String? = attributes[attribute]
        fun child(name: String): XmlNode? = children.firstOrNull { it.name == name }
        fun path(vararg names: String): XmlNode? = names.fold(this as XmlNode?) { node, name -> node?.child(name) }
        fun all(name: String): List<XmlNode> = children.filter { it.name == name }
        fun find(name: String): XmlNode? { for (child in children) { if (child.name == name) return child; child.find(name)?.let { return it } }; return null }
        fun on(name: String): Boolean = child(name)?.let { it["val"] !in setOf("0", "false", "none") } ?: false
    }

    private object Enough : SAXException() { private fun readResolve(): Any = Enough }

    private class OfficeParts(private val zip: ZipFile) {
        fun bytes(path: String): ByteArray? {
            val entry = zip.getEntry(path) ?: return null
            if (entry.size > PART_BYTES) return null
            return zip.getInputStream(entry).use { stream ->
                val output = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(16 * 1024)
                while (true) {
                    val count = stream.read(chunk)
                    if (count < 0) break
                    output.write(chunk, 0, count)
                    if (output.size() > PART_BYTES) return null
                }
                output.toByteArray()
            }
        }

        fun tree(path: String, limit: Int = 120_000, stop: (XmlNode) -> Boolean = { false }): XmlNode? {
            val entry = zip.getEntry(path) ?: return null
            return BufferedInputStream(zip.getInputStream(entry)).use { parse(it, limit, stop) }
        }

        private fun parse(stream: InputStream, limit: Int, stop: (XmlNode) -> Boolean): XmlNode? {
            val root = XmlNode("", emptyMap())
            val open = ArrayDeque(listOf(root))
            var nodes = 0
            var characters = 0
            val handler = object : DefaultHandler2() {
                override fun startDTD(name: String?, publicId: String?, systemId: String?) = throw SAXException("A document part has a DTD")
                override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes) {
                    if (++nodes > limit) throw Enough
                    if (open.size > 120) throw SAXException("A document part is nested too deeply")
                    val values = if (attributes.length == 0) emptyMap() else HashMap<String, String>(attributes.length).also { values ->
                        for (index in 0 until attributes.length) values[attributes.getQName(index).let { if (it.startsWith("r:")) it else it.substringAfter(':') }] = attributes.getValue(index)
                    }
                    val node = XmlNode(qName.substringAfter(':'), values)
                    open.last().children.add(node)
                    open.addLast(node)
                }
                override fun characters(text: CharArray, start: Int, length: Int) {
                    characters += length
                    if (characters > PART_BYTES) throw Enough
                    open.last().text.append(text, start, length)
                }
                override fun endElement(uri: String?, localName: String?, qName: String) { if (stop(open.removeLast())) throw Enough }
            }
            val reader = SAXParserFactory.newInstance().newSAXParser().xmlReader
            reader.contentHandler = handler
            reader.errorHandler = handler
            reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler)
            try { reader.parse(InputSource(stream)) } catch (_: Enough) { }
            return root.children.firstOrNull()
        }

        fun links(path: String): Map<String, Pair<String, String>> {
            val folder = path.substringBeforeLast('/', "")
            return tree("$folder/_rels/${path.substringAfterLast('/')}.rels")?.all("Relationship").orEmpty()
                .filter { it["TargetMode"] != "External" }.mapNotNull { link ->
                    val target = link["Target"] ?: return@mapNotNull null
                    (link["Id"] ?: return@mapNotNull null) to (link["Type"].orEmpty().substringAfterLast('/') to resolved(folder, target))
                }.toMap()
        }

        private fun resolved(folder: String, target: String): String {
            if (target.startsWith("/")) return target.drop(1)
            val parts = folder.split('/').filter(String::isNotEmpty).toMutableList()
            for (part in target.split('/')) when (part) { "", "." -> Unit; ".." -> parts.removeLastOrNull(); else -> parts.add(part) }
            return parts.joinToString("/")
        }
    }

    private fun align(value: String?) = when (value) { "center", "ctr" -> PageAlign.Center; "right", "end", "r" -> PageAlign.End; else -> PageAlign.Start }

    private class WordPage(private val parts: OfficeParts) {
        private class Style(val parent: String?, val size: Float?, val bold: Boolean?, val align: String?)

        private var length = 0
        private var finished = false
        private val blocks = mutableListOf<PageBlock>()
        private val sheet = parts.tree("word/styles.xml")
        private val styles = sheet?.all("style").orEmpty().filter { it["type"] == "paragraph" }.associate { node ->
            node["styleId"].orEmpty() to Style(node.child("basedOn")?.get("val"), node.child("rPr")?.let(::size),
                node.child("rPr")?.takeIf { it.child("b") != null }?.on("b"), node.path("pPr", "jc")?.get("val"))
        }
        private val normal = sheet?.path("docDefaults", "rPrDefault", "rPr")?.let(::size) ?: 11f
        private val links = parts.links("word/document.xml")

        private fun size(properties: XmlNode): Float? = properties.child("sz")?.get("val")?.toFloatOrNull()?.div(2)?.takeIf { it in 1f..200f }
        private fun <T> style(id: String?, value: (Style) -> T?): T? {
            var current = id
            repeat(12) {
                val style = styles[current ?: return null] ?: return null
                value(style)?.let { return it }
                current = style.parent
            }
            return null
        }

        fun read(): DocumentPage? {
            var characters = 0
            val body = parts.tree("word/document.xml") { node -> if (node.name == "t") characters += node.text.length; characters > 12_000 }?.child("body") ?: return null
            blocks(body)
            return page(blocks)
        }

        private fun blocks(node: XmlNode) {
            for (child in node.children) {
                if (finished || blocks.size > 120 || length > 6_000) return
                when (child.name) {
                    "p" -> paragraph(child)
                    "tbl" -> table(child)
                    "sdt", "sdtContent", "customXml", "smartTag" -> blocks(child)
                }
            }
        }

        private fun table(node: XmlNode) {
            val rows = node.all("tr").take(40).map { row -> row.all("tc").take(12).map { cell -> words(cell).trim() } }.filter { it.isNotEmpty() }
            if (rows.any { row -> row.any(String::isNotEmpty) }) { blocks.add(PageTable(rows)); length += rows.sumOf { row -> row.sumOf(String::length) } }
        }

        private fun words(node: XmlNode): String = node.children.joinToString("") { child ->
            when (child.name) {
                "t" -> child.text
                "p" -> words(child) + "\n"
                "tab" -> "\t"
                "Fallback", "del", "moveFrom", "pPr" -> ""
                "r" -> if (child.child("rPr")?.on("vanish") == true) "" else words(child)
                else -> words(child)
            }
        }

        private fun paragraph(node: XmlNode) {
            val properties = node.child("pPr")
            if (properties?.on("pageBreakBefore") == true && blocks.isNotEmpty()) { finished = true; return }
            val style = properties?.child("pStyle")?.get("val") ?: "Normal"
            val size = style(style, Style::size) ?: normal
            val bold = style(style, Style::bold) ?: false
            val runs = mutableListOf<PageRun>()
            val pictures = mutableListOf<PagePicture>()
            val alignment = align(properties?.child("jc")?.get("val") ?: style(style, Style::align))
            fun run(run: XmlNode) {
                val look = run.child("rPr")
                if (look?.on("vanish") == true) return
                val text = StringBuilder()
                for (part in run.children) when (part.name) {
                    "t" -> text.append(part.text)
                    "tab" -> text.append("    ")
                    "cr" -> text.append('\n')
                    "br" -> if (part["type"] == "page") { if (blocks.isNotEmpty() || runs.isNotEmpty() || text.isNotEmpty()) { finished = true; break } } else text.append('\n')
                    "lastRenderedPageBreak" -> if (blocks.isNotEmpty() || runs.isNotEmpty() || text.isNotEmpty()) { finished = true; break }
                    "drawing", "AlternateContent" -> picture(part)?.let(pictures::add)
                }
                if (text.isNotEmpty()) runs.add(PageRun(text.toString(), look?.let(::size) ?: size, if (look?.child("b") != null) look.on("b") else bold))
            }
            fun inline(parent: XmlNode) {
                for (child in parent.children) {
                    if (finished) return
                    when (child.name) { "r" -> run(child); "hyperlink", "ins", "moveTo", "smartTag", "sdt", "sdtContent", "fldSimple" -> inline(child) }
                }
            }
            inline(node)
            if (runs.isNotEmpty() && (properties?.child("numPr")?.child("numId")?.get("val") ?: "0") != "0") runs.add(0, PageRun("•  ", size))
            blocks.addAll(pictures)
            if (runs.isNotEmpty() || pictures.isEmpty() && !finished) blocks.add(PageParagraph(runs.ifEmpty { listOf(PageRun("", size)) }, alignment))
            length += runs.sumOf { it.text.length }
            if (properties?.child("sectPr")?.let { it.child("type")?.get("val") != "continuous" } == true) finished = true
        }

        private fun picture(node: XmlNode): PagePicture? {
            val link = links[node.find("blip")?.get("r:embed") ?: return null]?.takeIf { it.first == "image" } ?: return null
            val extent = node.find("extent") ?: return null
            val width = (extent["cx"]?.toFloatOrNull() ?: return null) / EMU
            val height = (extent["cy"]?.toFloatOrNull() ?: return null) / EMU
            return if (width > 0 && height > 0) parts.bytes(link.second)?.let { PagePicture(it, width, height) } else null
        }
    }

    private class SheetPage(private val parts: OfficeParts) {
        private class Format(val date: Boolean, val time: Boolean, val percent: Boolean, val grouped: Boolean, val decimals: Int?)

        fun read(): DocumentPage? {
            val book = parts.tree("xl/workbook.xml") ?: return null
            val shown = book.child("sheets")?.all("sheet")?.firstOrNull { (it["state"] ?: "visible") == "visible" } ?: return null
            val sheet = parts.links("xl/workbook.xml")[shown["r:id"]]?.takeIf { it.first == "worksheet" }?.second ?: return null
            var read = 0
            val tree = parts.tree(sheet) { node -> node.name == "row" && ++read >= ROWS + 40 } ?: return null
            val columns = tree.child("cols")?.all("col").orEmpty()
            fun column(index: Int) = columns.firstOrNull { index + 1 in (it["min"]?.toIntOrNull() ?: 0)..(it["max"]?.toIntOrNull() ?: 0) }
            val visible = (0 until 200).filter { column(it)?.on1("hidden") != true }.take(COLUMNS)
            val rows = tree.child("sheetData")?.all("row").orEmpty().filter { it.on1("hidden") != true }
            val first = rows.firstOrNull()?.get("r")?.toIntOrNull() ?: 1
            val last = first + ROWS
            val cells = rows.mapIndexed { index, row -> (row["r"]?.toIntOrNull() ?: (first + index)) to row.all("c") }.filter { it.first < last }
            val needed = cells.flatMap { it.second }.filter { it["t"] == "s" }.mapNotNull { it.child("v")?.text?.toString()?.trim()?.toIntOrNull() }
            val strings = strings(needed.toSet())
            val formats = formats()
            val epoch = if (book.child("workbookPr")?.on1("date1904") == true) LocalDate.of(1904, 1, 1) else LocalDate.of(1899, 12, 30)
            val grid = sortedMapOf<Int, List<PageCell?>>()
            for ((number, values) in cells) {
                val byColumn = HashMap<Int, PageCell>()
                values.forEachIndexed { index, cell ->
                    val value = value(cell, strings, formats, epoch) ?: return@forEachIndexed
                    byColumn[cell["r"]?.let(::columnIndex) ?: index] = value
                }
                if (byColumn.isNotEmpty()) grid[number] = visible.map(byColumn::get)
            }
            if (grid.values.all { row -> row.all { it == null } }) return null
            val used = grid.values.maxOf { row -> row.indexOfLast { it != null } } + 1
            val table = (grid.firstKey()..grid.lastKey()).map { grid[it]?.take(used) ?: List(used) { null } }
            val widths = visible.take(used).map { ((column(it)?.get("width")?.toFloatOrNull() ?: 9.1f) * 5.25f + 4f).coerceIn(12f, 300f) }
            return page(listOf(PageSheet(table, widths)), margin = 24f)
        }

        private fun XmlNode.on1(attribute: String): Boolean = this[attribute] == "1" || this[attribute] == "true"

        private fun strings(needed: Set<Int>): Map<Int, String> {
            val last = needed.maxOrNull() ?: return emptyMap()
            val values = HashMap<Int, String>()
            var read = 0
            parts.tree("xl/sharedStrings.xml", limit = 2_000_000) { node ->
                if (node.name == "si") { if (read in needed) values[read] = rich(node); node.children.clear(); read++ }
                read > last
            }
            return values
        }

        private fun rich(node: XmlNode): String = node.children.joinToString("") { child ->
            when (child.name) { "t" -> child.text; "r" -> child.child("t")?.text ?: ""; else -> "" }
        }

        private fun formats(): List<Format> {
            val styles = parts.tree("xl/styles.xml") ?: return emptyList()
            val codes = styles.child("numFmts")?.all("numFmt").orEmpty().associate { it["numFmtId"] to it["formatCode"].orEmpty() }
            return styles.child("cellXfs")?.all("xf").orEmpty().map { style ->
                val id = style["numFmtId"]?.toIntOrNull() ?: 0
                val code = codes[id.toString()] ?: when (id) {
                    1 -> "0"; 2 -> "0.00"; 3, 37, 38 -> "#,##0"; 4, 39, 40, 44 -> "#,##0.00"; 9 -> "0%"; 10 -> "0.00%"
                    in 14..17, in 27..31, 36, in 50..54, 57, 58 -> "yyyy-mm-dd"; 22 -> "yyyy-mm-dd hh:mm"
                    in 18..21, in 32..35, in 45..47, 55, 56 -> "hh:mm"; else -> ""
                }
                val plain = code.substringBefore(';').replace(Regex("\"[^\"]*\"|\\[[^\\]]*]|\\\\.|_."), "").lowercase(Locale.ROOT)
                val general = plain.isBlank() || "general" in plain || '@' in plain
                Format(date = !general && ('y' in plain || 'd' in plain), time = !general && ('h' in plain || 's' in plain), percent = '%' in plain,
                    grouped = ",#" in plain || "#,0" in plain, decimals = if (general) null else plain.substringAfter('.', "").takeWhile { it == '0' || it == '#' }.length)
            }
        }

        private fun value(cell: XmlNode, strings: Map<Int, String>, formats: List<Format>, epoch: LocalDate): PageCell? {
            val raw = cell.child("v")?.text?.toString()
            return when (cell["t"]) {
                "s" -> raw?.trim()?.toIntOrNull()?.let(strings::get)?.let { PageCell(it) }
                "inlineStr" -> cell.child("is")?.let { PageCell(rich(it)) }
                "b" -> raw?.let { PageCell(if (it.trim() == "1") "TRUE" else "FALSE") }
                "str", "e", "d" -> raw?.let { PageCell(it) }
                else -> raw?.trim()?.toBigDecimalOrNull()?.let { PageCell(number(it, cell["s"]?.toIntOrNull()?.let(formats::getOrNull), epoch), number = true) }
            }?.takeIf { it.text.isNotBlank() }
        }

        private fun number(value: BigDecimal, format: Format?, epoch: LocalDate): String {
            if (value.precision() > 400 || value.scale() !in -40..400) return value.toEngineeringString().take(16)
            if (format != null && (format.date || format.time) && value.signum() >= 0 && value < BigDecimal(2_958_466)) {
                val days = value.toLong()
                val seconds = (value - BigDecimal(days)).multiply(BigDecimal(86_400)).setScale(0, RoundingMode.HALF_UP).toLong()
                val moment: LocalDateTime = epoch.plusDays(days).atStartOfDay().plusSeconds(seconds)
                return moment.format(DateTimeFormatter.ofPattern(if (!format.date) "HH:mm" else if (format.time) "yyyy-MM-dd HH:mm" else "yyyy-MM-dd", Locale.ROOT))
            }
            val shown = if (format?.percent == true) value.movePointRight(2) else value
            val decimals = format?.decimals
            val rounded = if (decimals != null) shown.setScale(decimals, RoundingMode.HALF_UP)
                else shown.setScale(minOf(maxOf(shown.scale(), 0), 8), RoundingMode.HALF_UP).stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }
            val text = if (format?.grouped == true) String.format(Locale.ROOT, "%,.${rounded.scale()}f", rounded) else rounded.toPlainString()
            return if (format?.percent == true) "$text%" else text
        }

        private fun columnIndex(reference: String): Int? = reference.takeWhile(Char::isLetter).uppercase(Locale.ROOT).takeIf { it.length in 1..3 }
            ?.fold(0) { sum, letter -> sum * 26 + (letter - 'A' + 1) }?.minus(1)
    }

    private class SlidePage(private val parts: OfficeParts) {
        private class Layer(val shapes: List<XmlNode>, val links: Map<String, Pair<String, String>>, val root: XmlNode)

        private var colors: Map<String, String> = emptyMap()

        private fun layer(path: String): Layer? = parts.tree(path)?.let { root -> Layer(shapes(root.path("cSld", "spTree")), parts.links(path), root) }
        private fun shapes(tree: XmlNode?): List<XmlNode> = tree?.children.orEmpty().flatMap { if (it.name == "grpSp") shapes(it) else if (it.name == "sp" || it.name == "pic") listOf(it) else emptyList() }
        private fun Layer.linked(type: String): String? = links.values.firstOrNull { it.first == type }?.second

        fun read(): DocumentPage? {
            val deck = parts.tree("ppt/presentation.xml") ?: return null
            val width = (deck.child("sldSz")?.get("cx")?.toFloatOrNull() ?: return null) / EMU
            val height = (deck.child("sldSz")?.get("cy")?.toFloatOrNull() ?: return null) / EMU
            if (width !in 10f..10_000f || height !in 10f..10_000f) return null
            val path = parts.links("ppt/presentation.xml")[deck.child("sldIdLst")?.child("sldId")?.get("r:id")]?.second ?: return null
            val slide = layer(path) ?: return null
            val layout = slide.linked("slideLayout")?.let(::layer)
            val master = layout?.linked("slideMaster")?.let(::layer)
            colors = master?.linked("theme")?.let { parts.tree(it) }?.path("themeElements", "clrScheme")?.children.orEmpty()
                .mapNotNull { node -> (node.child("srgbClr")?.get("val") ?: node.child("sysClr")?.get("lastClr"))?.let { node.name to it } }.toMap()
            val background = listOfNotNull(slide, layout, master).firstNotNullOfOrNull { it.root.path("cSld", "bg") }?.let { it.path("bgPr", "solidFill") ?: it.child("bgRef") }?.let(::color) ?: -1
            val boxes = slide.shapes.mapNotNull { shape(it, slide, listOfNotNull(layout, master), master) }
            return if (boxes.all { it.blocks.isEmpty() }) null else DocumentPage(width, height, boxes, background)
        }

        private fun color(fill: XmlNode): Int? {
            val name = fill.child("schemeClr")?.get("val")
            val value = fill.child("srgbClr")?.get("val") ?: name?.let { colors[when (it) { "bg1" -> "lt1"; "tx1" -> "dk1"; "bg2" -> "lt2"; "tx2" -> "dk2"; else -> it }] }
            return value?.takeIf { it.length == 6 }?.toIntOrNull(16)?.or(0xFF shl 24)
        }

        private fun placeholder(shape: XmlNode): XmlNode? = shape.children.firstOrNull { it.name.startsWith("nv") }?.path("nvPr", "ph")

        private fun shape(shape: XmlNode, slide: Layer, below: List<Layer>, master: Layer?): PageBox? {
            val mark = placeholder(shape)
            val type = mark?.get("type") ?: "body"
            val title = type == "title" || type == "ctrTitle"
            fun matches(other: XmlNode): Boolean {
                val ph = placeholder(other) ?: return false
                val otherType = ph["type"] ?: "body"
                return if (mark?.get("idx") != null && ph["idx"] == mark["idx"]) true
                    else if (title) otherType == "title" || otherType == "ctrTitle" else mark?.get("type") != null && otherType == type
            }
            val parents = if (mark == null) emptyList() else below.mapNotNull { layer -> layer.shapes.firstOrNull(::matches) }
            val lineage = listOf(shape) + parents
            if (shape.children.firstOrNull { it.name.startsWith("nv") }?.child("cNvPr")?.get("hidden") == "1" || type in setOf("dt", "ftr", "sldNum")) return null
            val frame = lineage.firstNotNullOfOrNull { it.path("spPr", "xfrm")?.takeIf { place -> place.child("off") != null && place.child("ext") != null } } ?: return null
            fun measure(node: String, attribute: String) = (frame.child(node)?.get(attribute)?.toFloatOrNull() ?: 0f) / EMU
            val fill = shape.path("spPr", "solidFill")?.let(::color)
            val blocks: List<PageBlock> = if (shape.name == "pic") {
                val link = slide.links[shape.find("blip")?.get("r:embed")]?.takeIf { it.first == "image" }
                listOfNotNull(link?.let { parts.bytes(it.second) }?.let { PagePicture(it, measure("ext", "cx"), measure("ext", "cy")) })
            } else {
                val scale = (shape.path("txBody", "bodyPr", "normAutofit")?.get("fontScale")?.toFloatOrNull() ?: 100_000f) / 100_000f
                fun defaults(level: String) = parents.firstNotNullOfOrNull { it.path("txBody", "lstStyle", level) }
                    ?: master?.root?.path("txStyles", if (title) "titleStyle" else if (mark != null) "bodyStyle" else "otherStyle", level)
                shape.child("txBody")?.all("p").orEmpty().take(60).map { paragraph ->
                    val level = "lvl${(paragraph.child("pPr")?.get("lvl")?.toIntOrNull() ?: 0) + 1}pPr"
                    val base = defaults(level)
                    val size = base?.child("defRPr")?.get("sz")?.toFloatOrNull()?.div(100) ?: if (title) 44f else if (mark != null) 28f else 18f
                    val runs = paragraph.children.mapNotNull { run ->
                        when (run.name) {
                            "br" -> PageRun("\n", size * scale)
                            "r", "fld" -> PageRun(run.child("t")?.text?.toString()?.take(4_000) ?: return@mapNotNull null,
                                (run.child("rPr")?.get("sz")?.toFloatOrNull()?.div(100) ?: size) * scale, (run.child("rPr")?.get("b") ?: base?.child("defRPr")?.get("b")) == "1",
                                (run.path("rPr", "solidFill") ?: base?.path("defRPr", "solidFill"))?.let(::color))
                            else -> null
                        }
                    }
                    val bullet = mark != null && !title && type == "body" && runs.isNotEmpty() && paragraph.path("pPr", "buNone") == null && base?.child("buChar") != null
                    PageParagraph(if (bullet) listOf(PageRun("•  ", size * scale, color = runs.first().color)) + runs else runs.ifEmpty { listOf(PageRun("", size * scale)) },
                        align(paragraph.child("pPr")?.get("algn") ?: base?.get("algn")))
                }.takeIf { paragraphs -> paragraphs.any { it.text.isNotBlank() } }.orEmpty()
            }
            if (blocks.isEmpty() && fill == null) return null
            val anchor = when (lineage.firstNotNullOfOrNull { it.path("txBody", "bodyPr")?.get("anchor") }) { "ctr" -> PageAlign.Center; "b" -> PageAlign.End; else -> PageAlign.Start }
            return PageBox(measure("off", "x"), measure("off", "y"), measure("ext", "cx"), measure("ext", "cy"), blocks, anchor, fill)
        }
    }
}
