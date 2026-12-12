package com.relaychat.data

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfImportTest {
    @Test fun blankPageCanFallBackToOcr() = withPdf { file ->
        assertEquals("Scanned text", DocumentText.extract(file, null, scanPdf = { "Scanned text" }))
    }

    @Test fun certificateEncryptionIsRejectedBeforeOcr() = withPdf(encrypted = true) { file ->
        assertThrows(DocumentTextException::class.java) {
            DocumentText.extract(file, null, scanPdf = { error("Encrypted page reached OCR") })
        }
        Unit
    }

    private fun withPdf(encrypted: Boolean = false, check: (File) -> Unit) {
        PDFBoxResourceLoader.init(RuntimeEnvironment.getApplication())
        val objects = mutableListOf(
            "/Type /Catalog /Pages 2 0 R",
            "/Type /Pages /Count 1 /Kids [3 0 R]",
            "/Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources <<>>"
        )
        if (encrypted) objects += "/Filter /Adobe.PubSec /SubFilter /adbe.pkcs7.s4 /V 2 /Length 128 /Recipients []"
        val pdf = buildString {
            append("%PDF-1.5\n")
            val offsets = objects.mapIndexed { index, body ->
                val offset = length
                append("${index + 1} 0 obj\n<< $body >>\nendobj\n")
                offset
            }
            val xref = length
            append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
            for (offset in offsets) append("${offset.toString().padStart(10, '0')} 00000 n \n")
            append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R")
            if (encrypted) append(" /Encrypt 4 0 R")
            append(" >>\nstartxref\n$xref\n%%EOF\n")
        }
        val file = File.createTempFile("import", ".pdf")
        try {
            file.writeText(pdf)
            check(file)
        } finally {
            file.delete()
        }
    }
}
