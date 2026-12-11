package com.relaychat.data

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocumentTextTest {
    @Test fun xlsxReadsSharedStringsAndPreservesSparseCellCoordinates() {
        archive("xlsx", mapOf(
            "xl/workbook.xml" to """<workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                <sheets><sheet name="Budget" r:id="one"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="one" Target="worksheets/sheet1.xml"/></Relationships>""",
            "xl/sharedStrings.xml" to """<sst><si><r><t>Net </t></r><r><t>income</t></r></si></sst>""",
            "xl/worksheets/sheet1.xml" to """<worksheet><sheetData><row>
                <c r="A1" t="s"><v>0</v></c><c r="C1"><f>60+63</f><v>123</v></c>
                <c r="D1" t="inlineStr"><is><t>USD</t></is></c></row></sheetData></worksheet>"""
        )) {
            assertEquals("Sheet: Budget\nA1: Net income\tC1: 123\tD1: USD", DocumentText.extract(it, null))
        }
    }

    private fun archive(extension: String, entries: Map<String, String>, block: (File) -> Unit) {
        val file = File.createTempFile("document-test", ".$extension")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                entries.forEach { (name, contents) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(contents.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
            }
            block(file)
        } finally { file.delete() }
    }

    private fun epub(chapter: String) = mapOf(
        "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="OEBPS/book.opf"/></rootfiles></container>""",
        "OEBPS/book.opf" to """<package><manifest><item id="a" href="a.xhtml"/><item id="b" href="b.xhtml"/></manifest><spine><itemref idref="b"/><itemref idref="a"/></spine></package>""",
        "OEBPS/a.xhtml" to chapter,
        "OEBPS/b.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>First</p></body></html>"""
    )

    @Test fun docxDoesNotSilentlyDiscardTextPastTheLimit() {
        val exact = "a".repeat(DocumentText.MAX_TEXT_CHARS)
        fun document(text: String) = mapOf(
            "word/document.xml" to """
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                    <w:body><w:p><w:r><w:t>$text</w:t></w:r></w:p></w:body>
                </w:document>
            """.trimIndent()
        )
        archive("docx", document(exact)) { assertEquals(exact, DocumentText.extract(it, null)) }
        archive("docx", document(exact + "b"), ::assertTextLimit)
    }

    @Test fun epubChecksTheTextLimitAcrossChapters() {
        val chapter = "<html><body><p>${"b".repeat(DocumentText.MAX_TEXT_CHARS)}</p></body></html>"
        archive("epub", epub(chapter), ::assertTextLimit)
    }

    @Test fun epubPreservesRowsAndColumnsOfMergedTableCells() {
        val chapter = """
            <html><body><p>Inventory</p><table><caption>Stock</caption>
                <thead><tr><th rowspan="2">Item</th><th colspan="2">Count</th></tr>
                    <tr><th>On hand</th><th>On order</th></tr></thead>
                <tbody><tr><td rowspan="0">Parts</td><td>12</td><td>7</td></tr>
                    <tr><td colspan="2">Awaiting <b>confirmation</b></td></tr></tbody>
                <tbody><tr><td>Tools</td><td>4</td><td>9</td></tr></tbody>
            </table><p>End</p></body></html>
        """.trimIndent()
        archive("epub", epub(chapter)) {
            assertTrue(DocumentText.extract(it, null).contains("""
                Stock
                | Item | Count | |
                | | On hand | On order |
                | Parts | 12 | 7 |
                | | Awaiting confirmation | |
                | Tools | 4 | 9 |
            """.trimIndent()))
        }
    }

    @Test fun pptxDoesNotSilentlyDiscardTextPastTheLimit() {
        val slideText = "a".repeat(DocumentText.MAX_TEXT_CHARS)
        val entries = mapOf(
            "ppt/presentation.xml" to """<p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><p:sldIdLst><p:sldId r:id="r1"/></p:sldIdLst></p:presentation>""",
            "ppt/_rels/presentation.xml.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="r1" Target="slides/slide1.xml"/></Relationships>""",
            "ppt/slides/slide1.xml" to """<a:t xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">$slideText</a:t>"""
        )
        archive("pptx", entries, ::assertTextLimit)
    }

    private fun assertTextLimit(file: File) {
        val error = assertThrows(DocumentTextException::class.java) { DocumentText.extract(file, null) }
        assertTrue(error.message.orEmpty().contains("${DocumentText.MAX_TEXT_CHARS}-character text limit"))
    }

    @Test fun docxPreservesTabsBreaksAndParagraphs() {
        val entries = mapOf("word/document.xml" to """
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body>
                    <w:p>
                        <w:pPr><w:tabs><w:tab w:val="left" w:pos="720"/></w:tabs></w:pPr>
                        <w:r><w:t>In</w:t></w:r>
                        <w:r><w:t>voice</w:t><w:tab/><w:t>123</w:t><w:br/><w:t>456</w:t></w:r>
                        <w:r><w:cr/><w:t>Total</w:t></w:r>
                    </w:p>
                    <w:p><w:r><w:t>Paid</w:t></w:r></w:p>
                </w:body>
            </w:document>
        """.trimIndent())
        archive("docx", entries) { file ->
            assertEquals("Invoice\t123\n456\nTotal\nPaid", DocumentText.extract(file, null))
        }
    }

    @Test fun strictDocxReadsWordParagraphsAndRuns() {
        val entries = mapOf(
            "[Content_Types].xml" to """
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                    <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                    <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                </Types>
            """.trimIndent(),
            "_rels/.rels" to """
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="http://purl.oclc.org/ooxml/officeDocument/relationships/officeDocument" Target="word/document.xml"/>
                </Relationships>
            """.trimIndent(),
            "word/document.xml" to """
                <w:document xmlns:w="http://purl.oclc.org/ooxml/wordprocessingml/main">
                    <w:body>
                        <w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="720"/></w:tabs></w:pPr>
                            <w:r><w:t>North</w:t></w:r><w:r><w:t>bound</w:t><w:tab/><w:t>9:15</w:t></w:r>
                        </w:p>
                        <w:p><w:r><w:t>Gate 4</w:t><w:br/><w:t>Track B</w:t></w:r></w:p>
                    </w:body>
                </w:document>
            """.trimIndent()
        )
        archive("docx", entries) { file ->
            assertEquals("Northbound\t9:15\nGate 4\nTrack B", DocumentText.extract(file, null))
        }
    }

    @Test fun powerpointPreservesFormattedRunsParagraphsAndLineBreaks() {
        assertPowerPointText(
            "http://schemas.openxmlformats.org/presentationml/2006/main",
            "http://schemas.openxmlformats.org/drawingml/2006/main",
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        )
    }

    @Test fun strictPowerpointReadsStrictPresentationRelationshipsAndDrawingText() {
        assertPowerPointText(
            "http://purl.oclc.org/ooxml/presentationml/main",
            "http://purl.oclc.org/ooxml/drawingml/main",
            "http://purl.oclc.org/ooxml/officeDocument/relationships"
        )
    }

    private fun assertPowerPointText(presentationNamespace: String, drawingNamespace: String, relationshipNamespace: String) {
        val entries = mapOf(
            "[Content_Types].xml" to """
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                    <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                    <Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>
                    <Override PartName="/ppt/slides/slide1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>
                </Types>
            """.trimIndent(),
            "_rels/.rels" to """
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="$relationshipNamespace/officeDocument" Target="ppt/presentation.xml"/>
                </Relationships>
            """.trimIndent(),
            "ppt/presentation.xml" to """
                <p:presentation xmlns:p="$presentationNamespace" xmlns:r="$relationshipNamespace">
                    <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
                    <p:sldSz cx="9144000" cy="6858000"/><p:notesSz cx="6858000" cy="9144000"/>
                </p:presentation>
            """.trimIndent(),
            "ppt/_rels/presentation.xml.rels" to """
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="$relationshipNamespace/slide" Target="slides/slide1.xml"/>
                </Relationships>
            """.trimIndent(),
            "ppt/slides/slide1.xml" to """
                <p:sld xmlns:p="$presentationNamespace" xmlns:a="$drawingNamespace">
                    <p:cSld><p:spTree>
                        <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
                        <p:grpSpPr/>
                        <p:sp>
                            <p:nvSpPr><p:cNvPr id="2" name="Text"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                            <p:spPr/>
                            <p:txBody>
                                <a:bodyPr/><a:lstStyle/>
                                <a:p>
                                    <a:r><a:t>Pipe</a:t></a:r><a:r><a:rPr b="1"/><a:t>line</a:t></a:r>
                                    <a:r><a:t xml:space="preserve"> review </a:t></a:r>
                                    <a:fld id="{A1B2C3D4-0000-4000-8000-000000000001}" type="slidenum"><a:t>1</a:t></a:fld>
                                    <a:br/><a:r><a:t>Today</a:t></a:r>
                                </a:p>
                                <a:p/>
                                <a:p><a:r><a:t>Next steps</a:t></a:r></a:p>
                            </p:txBody>
                        </p:sp>
                    </p:spTree></p:cSld>
                </p:sld>
            """.trimIndent()
        )
        archive("pptx", entries) { file ->
            assertEquals("Slide 1:\nPipeline review 1\nToday\n\nNext steps", DocumentText.extract(file, null))
        }
    }

    @Test fun epubRespectsSpineAndAllowsDoctype() {
        val chapter = """<!DOCTYPE html><html xmlns="http://www.w3.org/1999/xhtml"><body><p>Second &amp; last</p></body></html>"""
        archive("epub", epub(chapter)) { assertEquals("First\n\n\nSecond & last", DocumentText.extract(it, null)) }
    }

    @Test fun epubRejectsEntityDeclarations() {
        val chapter = """<!DOCTYPE html [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><html><body>&xxe;</body></html>"""
        archive("epub", epub(chapter)) { file ->
            try { DocumentText.extract(file, null); fail("expected rejection") }
            catch (_: DocumentTextException) { }
        }
    }

    @Test fun epubRejectsExcessiveNesting() {
        val chapter = "<html><body>" + "<div>".repeat(200) + "text" + "</div>".repeat(200) + "</body></html>"
        archive("epub", epub(chapter)) { file ->
            try { DocumentText.extract(file, null); fail("expected rejection") }
            catch (e: DocumentTextException) { assertTrue(e.message!!.contains("complex")) }
        }
    }

    @Test fun pptxUsesRelationshipOrder() {
        val entries = mapOf(
            "ppt/presentation.xml" to """<p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><p:sldIdLst><p:sldId r:id="r2"/><p:sldId r:id="r1"/></p:sldIdLst></p:presentation>""",
            "ppt/_rels/presentation.xml.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="r1" Target="slides/slide1.xml"/><Relationship Id="r2" Target="slides/slide2.xml"/></Relationships>""",
            "ppt/slides/slide1.xml" to """<a:t xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">Second</a:t>""",
            "ppt/slides/slide2.xml" to """<a:t xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">First</a:t>"""
        )
        archive("pptx", entries) { file ->
            val text = DocumentText.extract(file, null)
            assertTrue(text.indexOf("First") < text.indexOf("Second"))
        }
    }
}
