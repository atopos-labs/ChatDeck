package com.relaychat.data

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

internal object ScannedPdfText {
    private const val MAX_SCAN_PAGES = 12
    private const val MAX_RENDER_SIDE = 1_800

    fun extract(file: File): String {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try {
            PdfRenderer(descriptor)
        } catch (failure: Exception) {
            descriptor.close()
            throw failure
        }
        return renderer.use { pdf ->
            if (pdf.pageCount > MAX_SCAN_PAGES) {
                throw DocumentTextException("Scanned PDFs are limited to $MAX_SCAN_PAGES pages. Split the scan and try again.")
            }
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            try {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
                buildString {
                    for (index in 0 until pdf.pageCount) {
                        val text = pdf.openPage(index).use { page ->
                            val scale = MAX_RENDER_SIDE.toFloat() / maxOf(page.width, page.height)
                            val bitmap = createBitmap(
                                (page.width * scale).roundToInt().coerceAtLeast(1),
                                (page.height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888
                            )
                            bitmap.eraseColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val result = recognizer.process(InputImage.fromBitmap(bitmap, 0))
                            // Keep the bitmap alive until ML Kit is finished, even when the import times out.
                            result.addOnCompleteListener { bitmap.recycle() }
                            val remaining = deadline - System.nanoTime()
                            if (remaining <= 0) throw DocumentTextException("Reading this scan took too long.")
                            Tasks.await(result, remaining, TimeUnit.NANOSECONDS).text.trim()
                        }
                        if (text.isNotBlank()) {
                            if (isNotEmpty()) append("\n\n")
                            append(text)
                            if (length > DocumentText.MAX_TEXT_CHARS) {
                                throw DocumentTextException("This scan contains too much text. Split it into smaller files.")
                            }
                        }
                    }
                }
            } catch (failure: java.util.concurrent.TimeoutException) {
                throw DocumentTextException("Reading this scan took too long.", failure)
            } finally {
                recognizer.close()
            }
        }
    }
}
