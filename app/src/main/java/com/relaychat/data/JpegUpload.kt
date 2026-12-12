package com.relaychat.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.os.Build
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.math.max

// 3 MiB becomes 4 MiB of base64, below AnonRouter's 7,000,000-character data URL limit.
// The smaller budget is used only after the serving gateway rejects the first request with HTTP 413.
internal const val ANONROUTER_JPEG_BYTES = 3 * 1024 * 1024
internal const val SMALL_JPEG_BYTES = 512 * 1024
private const val MAX_UPLOAD_SIDE = 2560
private const val MIN_UPLOAD_SIDE = 384

internal class PromptUpload(
    private val provider: ProviderProfile,
    original: List<ChatTurn>,
    private val smallerPhotos: suspend () -> List<ChatTurn>
) {
    var turns = original
        private set
    private var reduced = false

    suspend fun reduceRejectedPhotos(): Boolean {
        if (reduced || provider != Provider.ANONROUTER || !turns.canReduceJpegUpload()) return false
        turns = smallerPhotos()
        reduced = true
        return true
    }
}

private fun List<ChatTurn>.canReduceJpegUpload(): Boolean {
    val photos = flatMap { it.attachments }.filter { it.mediaType == JPEG_MIME_TYPE }
    if (photos.isEmpty()) return false
    val limit = SMALL_JPEG_BYTES / photos.size
    return photos.any {
        val padding = if (it.base64.endsWith("==")) 2 else if (it.base64.endsWith("=")) 1 else 0
        it.base64.length / 4 * 3 - padding > limit
    }
}

internal class ImageUploadLimit : IOException("These photos are too large to send together. Remove a photo or start a new chat.")

internal fun File.jpegForUpload(maxBytes: Int): ByteArray {
    if (length() in 1..maxBytes.toLong()) return readBytes()
    if (maxBytes <= 0) throw ImageUploadLimit()
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) throw IOException("Unreadable photo")
    val longSide = max(options.outWidth, options.outHeight)
    var sample = 1
    while (longSide / sample >= 2 * MAX_UPLOAD_SIDE ||
        (options.outWidth.toLong() / sample) * (options.outHeight / sample) > 6_600_000) sample *= 2
    val decoded = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
    }) ?: throw IOException("Unreadable photo")
    var bitmap = decoded
    try {
        // Send the SDR rendition of Ultra HDR. The HDR gain map is unnecessary for model input.
        if (Build.VERSION.SDK_INT >= 34 && bitmap.hasGainmap()) bitmap.setGainmap(null)
        bitmap = decoded.orientFromExif(this)
        if (bitmap !== decoded) decoded.recycle()
        var target = minOf(MAX_UPLOAD_SIDE, max(bitmap.width, bitmap.height))
        while (true) {
            val side = max(bitmap.width, bitmap.height)
            if (side > target) {
                val scaled = bitmap.scale((bitmap.width * target / side).coerceAtLeast(1),
                    (bitmap.height * target / side).coerceAtLeast(1), true)
                if (bitmap !== scaled) bitmap.recycle()
                bitmap = scaled
            }
            for (quality in listOf(92, 84)) {
                val output = ByteArrayOutputStream()
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) throw IOException("Could not encode photo")
                if (output.size() in 1..maxBytes) return output.toByteArray()
            }
            if (target <= MIN_UPLOAD_SIDE) throw ImageUploadLimit()
            target = max(MIN_UPLOAD_SIDE, target * 3 / 4)
        }
    } finally {
        bitmap.recycle()
    }
}
