package com.relaychat.data

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocumentTextTest {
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
