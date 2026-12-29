package ai.impo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocumentPagesTest {
    private fun office(vararg parts: Pair<String, String>): File = File.createTempFile("office", ".zip").also { file ->
        file.deleteOnExit()
        ZipOutputStream(file.outputStream()).use { zip -> for ((name, text) in parts) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() } }
    }
    private fun plain(text: ByteArray): File = File.createTempFile("plain", ".txt").also { it.deleteOnExit(); it.writeBytes(text) }
    private fun relations(vararg links: Triple<String, String, String>) = "<Relationships>" +
        links.joinToString("") { "<Relationship Id=\"${it.first}\" Type=\"http://x/${it.second}\" Target=\"${it.third}\"/>" } + "</Relationships>"

    @Test fun onlyFormatsThatCanBeReadHaveAKind() {
        assertEquals(DocumentPageKind.Text, DocumentPages.kind("text", "notes.md", "text/markdown"))
        assertEquals(DocumentPageKind.Table, DocumentPages.kind("spreadsheet", "a.CSV", "application/octet-stream"))
        assertEquals(DocumentPageKind.Word, DocumentPages.kind("document", "a.docx", ""))
        assertEquals(DocumentPageKind.Sheet, DocumentPages.kind("spreadsheet", "Budget", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
        assertEquals(DocumentPageKind.Slide, DocumentPages.kind("presentation", "a.pptx", ""))
        for ((type, name) in listOf("document" to "a.doc", "document" to "a.pages", "spreadsheet" to "a.xls", "spreadsheet" to "a.numbers", "presentation" to "a.key"))
            assertNull(name, DocumentPages.kind(type, name, "application/octet-stream"))
    }

    @Test fun textKeepsItsLinesAndABinaryFileHasNoPage() {
        val page = DocumentPages.read(DocumentPageKind.Text, plain("First\r\n\r\n第二行".toByteArray()))
        assertEquals(listOf("First", "", "第二行"), page?.blocks?.map { (it as PageParagraph).text })
        assertEquals("第二行", DocumentPages.plainText("第二行".toByteArray(charset("GB18030"))))
        assertEquals("ab", DocumentPages.plainText("ab第".toByteArray().copyOf(4), cut = true))
        assertNull(DocumentPages.read(DocumentPageKind.Text, plain(byteArrayOf(1, 0, 2))))
        assertNull(DocumentPages.read(DocumentPageKind.Text, plain(ByteArray(0))))
    }

    @Test fun quotedCellsKeepTheirSeparators() {
        assertEquals(listOf(listOf("Name", "Note"), listOf("Ann", "a, \"b\"")), DocumentPages.delimited("Name,Note\nAnn,\"a, \"\"b\"\"\"\n", null))
        assertEquals(listOf(listOf("a", "b,c")), DocumentPages.delimited("a;b,c", null))
    }

    @Test fun aWordPageUsesItsStylesAndStopsAtThePageBreakWithoutHiddenText() {
        val file = office(
            "word/styles.xml" to """<w:styles><w:docDefaults><w:rPrDefault><w:rPr><w:sz w:val="24"/></w:rPr></w:rPrDefault></w:docDefaults>
                <w:style w:type="paragraph" w:styleId="1"><w:rPr><w:b/><w:sz w:val="40"/></w:rPr></w:style></w:styles>""",
            "word/document.xml" to """<w:document><w:body>
                <w:p><w:pPr><w:pStyle w:val="1"/><w:jc w:val="center"/></w:pPr><w:r><w:t>Plan</w:t></w:r></w:p>
                <w:p><w:r><w:t xml:space="preserve">One </w:t></w:r><w:r><w:rPr><w:vanish/></w:rPr><w:t>secret</w:t></w:r><w:del><w:r><w:delText>old</w:delText></w:r></w:del><w:r><w:t>two</w:t></w:r></w:p>
                <w:tbl><w:tr><w:tc><w:p><w:r><w:t>A</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>B</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                <w:p><w:r><w:br w:type="page"/><w:t>Next page</w:t></w:r></w:p></w:body></w:document>""")
        val blocks = DocumentPages.read(DocumentPageKind.Word, file)!!.blocks
        val title = blocks[0] as PageParagraph
        assertEquals("Plan", title.text)
        assertEquals(20f, title.runs.single().size)
        assertTrue(title.runs.single().bold)
        assertEquals(PageAlign.Center, title.align)
        assertEquals("One two", (blocks[1] as PageParagraph).text)
        assertEquals(12f, (blocks[1] as PageParagraph).runs.first().size)
        assertEquals(listOf(listOf("A", "B")), (blocks[2] as PageTable).rows)
        assertEquals(3, blocks.size)
    }

    @Test fun aSheetShowsValuesAsTheirFormatsSayAndLeavesHiddenPartsOut() {
        val file = office(
            "xl/workbook.xml" to """<workbook><sheets><sheet name="Old" state="hidden" r:id="r1"/><sheet name="Now" r:id="r2"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to relations(Triple("r1", "worksheet", "worksheets/sheet1.xml"), Triple("r2", "worksheet", "/xl/worksheets/sheet2.xml")),
            "xl/sharedStrings.xml" to "<sst><si><t>Day</t></si><si><r><t>To</t></r><r><t>tal</t></r><rPh><t>x</t></rPh></si></sst>",
            "xl/styles.xml" to """<styleSheet><numFmts><numFmt numFmtId="170" formatCode="yyyy&quot;年&quot;m&quot;月&quot;"/></numFmts>
                <cellXfs><xf numFmtId="0"/><xf numFmtId="14"/><xf numFmtId="10"/><xf numFmtId="4"/><xf numFmtId="170"/></cellXfs></styleSheet>""",
            "xl/worksheets/sheet2.xml" to """<worksheet><cols><col min="2" max="2" width="20" hidden="1"/></cols><sheetData>
                <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1"><v>9</v></c><c r="C1" t="s"><v>1</v></c></row>
                <row r="2" hidden="1"><c r="A2"><v>7</v></c></row>
                <row r="3"><c r="A3" s="1"><v>45658</v></c><c r="C3" s="3"><v>1234.5</v></c><c r="D3" s="2"><v>0.125</v></c><c r="E3"><v>0.1</v></c><c r="F3" s="4"><v>45658</v></c></row>
                </sheetData></worksheet>""")
        val sheet = DocumentPages.read(DocumentPageKind.Sheet, file)!!.blocks.single() as PageSheet
        assertEquals(listOf("Day", "Total", null, null, null), sheet.rows[0].map { it?.text })
        assertTrue(sheet.rows[1].all { it == null })
        assertEquals(listOf("2025-01-01", "1,234.50", "12.50%", "0.1", "2025-01-01"), sheet.rows[2].map { it?.text })
        assertFalse(sheet.rows[0][0]!!.number)
    }

    @Test fun aSlideTakesPlacesAndSizesFromItsLayoutAndMaster() {
        val file = office(
            "ppt/presentation.xml" to """<p:presentation><p:sldIdLst><p:sldId id="256" r:id="r1"/></p:sldIdLst><p:sldSz cx="12192000" cy="6858000"/></p:presentation>""",
            "ppt/_rels/presentation.xml.rels" to relations(Triple("r1", "slide", "slides/slide1.xml")),
            "ppt/slides/_rels/slide1.xml.rels" to relations(Triple("r1", "slideLayout", "../slideLayouts/slideLayout1.xml")),
            "ppt/slides/slide1.xml" to """<p:sld><p:cSld><p:spTree><p:sp><p:nvSpPr><p:nvPr><p:ph type="ctrTitle"/></p:nvPr></p:nvSpPr><p:spPr/>
                <p:txBody><a:bodyPr/><a:p><a:r><a:t>Hello</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld></p:sld>""",
            "ppt/slideLayouts/_rels/slideLayout1.xml.rels" to relations(Triple("r1", "slideMaster", "../slideMasters/slideMaster1.xml")),
            "ppt/slideLayouts/slideLayout1.xml" to """<p:sldLayout><p:cSld><p:spTree><p:sp><p:nvSpPr><p:nvPr><p:ph type="ctrTitle"/></p:nvPr></p:nvSpPr>
                <p:spPr><a:xfrm><a:off x="1270000" y="2540000"/><a:ext cx="6350000" cy="1270000"/></a:xfrm></p:spPr><p:txBody><a:bodyPr anchor="b"/></p:txBody></p:sp></p:spTree></p:cSld></p:sldLayout>""",
            "ppt/slideMasters/_rels/slideMaster1.xml.rels" to relations(Triple("r1", "theme", "../theme/theme1.xml")),
            "ppt/slideMasters/slideMaster1.xml" to """<p:sldMaster><p:cSld><p:bg><p:bgPr><a:solidFill><a:schemeClr val="bg1"/></a:solidFill></p:bgPr></p:bg><p:spTree/></p:cSld>
                <p:txStyles><p:titleStyle><a:lvl1pPr algn="ctr"><a:defRPr sz="6000"/></a:lvl1pPr></p:titleStyle></p:txStyles></p:sldMaster>""",
            "ppt/theme/theme1.xml" to """<a:theme><a:themeElements><a:clrScheme><a:lt1><a:srgbClr val="102030"/></a:lt1></a:clrScheme></a:themeElements></a:theme>""")
        val page = DocumentPages.read(DocumentPageKind.Slide, file)!!
        assertEquals(960f, page.width)
        assertEquals(0xFF102030.toInt(), page.background)
        val box = page.boxes.single()
        assertEquals(listOf(100f, 200f, 500f, 100f), listOf(box.x, box.y, box.width, box.height))
        assertEquals(PageAlign.End, box.anchor)
        val title = box.blocks.single() as PageParagraph
        assertEquals("Hello", title.text)
        assertEquals(60f, title.runs.single().size)
        assertEquals(PageAlign.Center, title.align)
    }

    @Test fun aPartWithADocumentTypeIsRefused() {
        val file = office("word/document.xml" to "<!DOCTYPE x [<!ENTITY a \"b\">]><w:document><w:body><w:p><w:r><w:t>&a;</w:t></w:r></w:p></w:body></w:document>")
        assertTrue(runCatching { DocumentPages.read(DocumentPageKind.Word, file) }.isFailure)
    }
}
