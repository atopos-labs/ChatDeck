package com.relaychat.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID

internal const val JPEG_MIME_TYPE = "image/jpeg"
private const val JPEG_QUALITY = 95
private const val MAX_COMPRESSION_PIXELS = 24_000_000L

/** Keep the source whenever encoding would discard image features or increase its size. */
internal fun compressAttachmentImage(source: File, bounds: BitmapFactory.Options): String {
    val originalType = requireNotNull(bounds.outMimeType)
    // Leave room for the source bitmap, an orientation-corrected copy, and the rest of the app.
    val pixelBudget = minOf(MAX_COMPRESSION_PIXELS, Runtime.getRuntime().maxMemory() / 16)
    if (originalType == "image/gif" || bounds.outWidth.toLong() * bounds.outHeight > pixelBudget) return originalType
    if (source.hasAnimatedFrames(originalType)) return originalType

    val bitmap = BitmapFactory.decodeFile(source.path) ?: return originalType
    try {
        if (bitmap.containsTransparency() || (Build.VERSION.SDK_INT >= 34 && bitmap.hasGainmap())) return originalType
        val oriented = bitmap.orientFromExif(source)
        try {
            if (replaceWithSmallerJpeg(source, oriented)) return JPEG_MIME_TYPE
        } finally {
            if (oriented !== bitmap) oriented.recycle()
        }
    } finally {
        bitmap.recycle()
    }
    return originalType
}

private fun replaceWithSmallerJpeg(source: File, bitmap: Bitmap): Boolean {
    // Give staging files the same name format as attachments so startup cleanup can remove them.
    val candidate = File(source.parentFile, UUID.randomUUID().toString())
    return try {
        val encoded = candidate.outputStream().buffered().use {
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)
        }
        encoded && candidate.length() in 1 until source.length() && candidate.renameTo(source)
    } catch (_: IOException) {
        false
    } finally {
        candidate.delete()
    }
}

private fun Bitmap.containsTransparency(): Boolean {
    if (!hasAlpha()) return false
    val row = IntArray(width)
    for (y in 0 until height) {
        getPixels(row, 0, width, 0, y, width, 1)
        if (row.any { (it ushr 24) != 255 }) return true
    }
    return false
}

private fun File.hasAnimatedFrames(mimeType: String): Boolean = when (mimeType) {
    "image/webp" -> RandomAccessFile(this, "r").use { webp ->
        // Animated WebP sets the animation flag in the extended header.
        if (webp.length() < 21) return@use false
        webp.seek(12)
        if (webp.readInt() != 0x56503858) return@use false // VP8X
        webp.seek(20)
        (webp.readUnsignedByte() and 0x02) != 0
    }
    "image/png" -> RandomAccessFile(this, "r").use { png ->
        // APNG's animation control chunk precedes the first image-data chunk.
        png.seek(8)
        while (png.length() - png.filePointer >= 12) {
            val size = png.readInt()
            when (png.readInt()) {
                0x6163544C -> return@use true // acTL
                0x49444154 -> return@use false // IDAT
            }
            if (size < 0 || size.toLong() + 4 > png.length() - png.filePointer) return@use false
            png.seek(png.filePointer + size + 4)
        }
        false
    }
    else -> false
}
