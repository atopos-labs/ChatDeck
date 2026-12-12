package com.relaychat.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import androidx.room.withTransaction
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction
import java.util.Base64
import java.util.UUID

data class ChatAttachment(val id: String, val name: String, val mediaType: String, val size: Long) {
    val isImage: Boolean get() = mediaType.startsWith("image/")
    val isText: Boolean get() = mediaType == "text/plain"
}

internal val ChatAttachment.inputModality: ModelModality?
    get() = when {
        isText -> null
        isImage -> ModelModality.IMAGE
        mediaType.startsWith("audio/") -> ModelModality.AUDIO
        else -> ModelModality.VIDEO
    }

internal fun ChatModel.supportsAttachmentInput(modality: ModelModality): Boolean =
    supportsInput(modality) && (modality == ModelModality.IMAGE || provider.protocol == ChatProtocol.GEMINI)

data class AttachmentInput(val mediaType: String, val base64: String)

private val mediaExtensions = mapOf(
    "wav" to "audio/wav", "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac",
    "flac" to "audio/flac", "ogg" to "audio/ogg", "oga" to "audio/ogg", "mp4" to "video/mp4",
    "mpg" to "video/mpeg", "mpeg" to "video/mpeg", "mov" to "video/quicktime", "webm" to "video/webm"
)

internal fun attachmentMimeType(declaredType: String?, name: String): String {
    val type = declaredType.orEmpty().substringBefore(';').trim().lowercase()
    return when (type) {
        "audio/x-wav", "audio/wave", "audio/vnd.wave" -> "audio/wav"
        "audio/x-m4a", "audio/m4a" -> "audio/mp4"
        "audio/x-flac" -> "audio/flac"
        "", "application/octet-stream" -> mediaExtensions[name.substringAfterLast('.', "").lowercase()] ?: type
        else -> type
    }
}

internal class AttachmentStore(
    private val context: Context,
    private val root: File = File(context.filesDir, "chat-attachments")
) {
    fun import(uri: Uri): ChatAttachment {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }?.filterNot(Char::isISOControl)?.trim()?.take(160)?.takeIf(String::isNotEmpty) ?: "Attachment"
        val declaredType = resolver.getType(uri)
        val attachmentType = attachmentMimeType(declaredType, name)
        if (!root.isDirectory && !root.mkdirs()) throw IOException("Could not open attachment storage.")
        val id = UUID.randomUUID().toString()
        val destination = file(id)
        var keep = false
        try {
            val media = attachmentType.startsWith("audio/") || attachmentType.startsWith("video/")
            val image = attachmentType.startsWith("image/") || name.substringAfterLast('.', "").lowercase() in imageExtensions
            val inputLimit = when {
                media -> MEDIA_LIMIT
                image -> IMAGE_SOURCE_LIMIT
                else -> FILE_LIMIT
            }
            val source = resolver.openInputStream(uri) ?: throw IOException("Could not open $name.")
            val bytes = source.use { input ->
                destination.outputStream().use { output ->
                    val buffer = ByteArray(32 * 1024)
                    var size = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        size += read
                        if (size > inputLimit) throw IOException("$name exceeds the ${inputLimit / MIB} MB attachment limit.")
                        output.write(buffer, 0, read)
                    }
                    size
                }
            }
            if (bytes == 0L) throw IOException("$name is empty.")
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(destination.path, bounds)
            val detectedType = bounds.outMimeType.orEmpty()
            val mediaType = when {
                detectedType in imageTypes -> {
                    if (bounds.outWidth > MAX_IMAGE_SIDE || bounds.outHeight > MAX_IMAGE_SIDE) {
                        throw IOException("$name exceeds the ${MAX_IMAGE_SIDE}px image dimension limit.")
                    }
                    val compressedType = compressAttachmentImage(destination, bounds)
                    if (destination.length() > FILE_LIMIT) {
                        throw IOException("$name could not be reduced to the ${FILE_LIMIT / MIB} MB image limit at high quality.")
                    }
                    compressedType
                }
                attachmentType in geminiMediaTypes -> attachmentType
                else -> {
                    if (bytes > FILE_LIMIT) throw IOException("$name exceeds the ${FILE_LIMIT / MIB} MB attachment limit.")
                    val text = extractText(destination, name, attachmentType)
                    destination.writeText(text)
                    "text/plain"
                }
            }
            val attachmentName = if (mediaType == JPEG_MIME_TYPE) {
                name.substringBeforeLast('.').ifBlank { "Image" }.take(156) + ".jpg"
            } else name
            keep = true
            return ChatAttachment(id, attachmentName, mediaType, destination.length())
        } finally {
            if (!keep) destination.delete()
        }
    }

    fun createDraftText(text: String): ChatAttachment {
        if (text.length > TEXT_LIMIT || text.isBlank() || '\u0000' in text) {
            throw IOException("The draft cannot be saved as a readable text file.")
        }
        // Report unpaired surrogates instead of silently replacing part of the draft.
        val bytes = try {
            text.encodeToByteArray(throwOnInvalidSequence = true)
        } catch (_: java.nio.charset.CharacterCodingException) {
            throw IOException("The draft contains invalid Unicode text.")
        }
        if (!root.isDirectory && !root.mkdirs() && !root.isDirectory) throw IOException("Could not open attachment storage.")
        val id = UUID.randomUUID().toString()
        val destination = file(id)
        val attachment = ChatAttachment(id, "Draft.txt", "text/plain", bytes.size.toLong())
        try {
            destination.writeBytes(bytes)
            return attachment
        } catch (failure: Exception) {
            destination.delete()
            throw failure
        }
    }

    fun remove(attachment: ChatAttachment) {
        file(attachment.id).delete()
    }

    suspend fun removeUnused(database: ChatDatabase, candidates: Set<String>, draftIds: Set<String>) {
        if (candidates.isEmpty()) return
        // Restore and branch operations also use Room transactions to publish attachment references.
        database.withTransaction {
            removeUnusedAttachmentFiles(root, candidates, draftIds, database.chatDao().storedAttachments())
        }
    }

    // Only the first view model sweeps old files, before any composer can begin an import.
    suspend fun cleanAtStartup(database: ChatDatabase, draftIds: Set<String>?) = startupLock.withLock {
        if (startupChecked) return@withLock
        startupChecked = true
        if (draftIds != null) removeUnused(database, root.list().orEmpty().toSet(), draftIds)
    }

    fun previewText(attachment: ChatAttachment, limit: Int): String =
        file(attachment.id).reader(Charsets.UTF_8).use { reader ->
            val buffer = CharArray(limit)
            var count = 0
            while (count < buffer.size) {
                val read = reader.read(buffer, count, buffer.size - count)
                if (read < 0) break
                count += read
            }
            String(buffer, 0, count)
        }

    fun previewImage(attachment: ChatAttachment, maxSide: Int = 720): Bitmap? {
        require(maxSide > 0)
        val source = file(attachment.id)
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, options)
        if (options.outWidth < 1 || options.outHeight < 1) return null
        var sample = 1
        val largestSide = maxOf(options.outWidth, options.outHeight)
        while (largestSide / sample > maxSide) sample *= 2
        return BitmapFactory.decodeFile(source.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?.orientFromExif(source)
    }

    fun input(attachment: ChatAttachment, jpegLimit: Int? = null): AttachmentInput {
        val source = file(attachment.id)
        val bytes = if (jpegLimit != null && attachment.mediaType == JPEG_MIME_TYPE) source.jpegForUpload(jpegLimit)
            else source.readBytes()
        return AttachmentInput(attachment.mediaType, Base64.getEncoder().encodeToString(bytes))
    }

    fun file(id: String): File {
        require(UUID.fromString(id).toString() == id) { "Invalid attachment ID" }
        return File(root, id)
    }

    private fun extractText(file: File, name: String, mime: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        if (extension in textExtensions || mime.startsWith("text/") || mime in setOf("application/json", "application/xml")) {
            val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            val text = try {
                InputStreamReader(file.inputStream(), decoder).use { reader ->
                    val buffer = CharArray(TEXT_LIMIT + 1)
                    var offset = 0
                    while (offset < buffer.size) {
                        val read = reader.read(buffer, offset, buffer.size - offset)
                        if (read < 0) break
                        offset += read
                    }
                    if (offset > TEXT_LIMIT) throw IOException("$name exceeds the $TEXT_LIMIT character limit.")
                    String(buffer, 0, offset).removePrefix("\uFEFF")
                }
            } catch (_: java.nio.charset.CharacterCodingException) {
                throw IOException("$name is not UTF-8 text.")
            }
            if (text.isBlank() || '\u0000' in text) throw IOException("$name does not contain readable text.")
            return text
        }
        if (mime == "application/pdf" || extension == "pdf") PDFBoxResourceLoader.init(context)
        return DocumentText.extract(file, mime, name, scanPdf = ScannedPdfText::extract)
    }

    companion object {
        private val startupLock = Mutex()
        private var startupChecked = false
        const val MAX_FILES = 4
        const val MIB = 1024L * 1024L
        const val MAX_INLINE_BYTES = 12 * MIB
        const val DRAFT_TEXT_OFFER_LENGTH = 2_000
        const val TEXT_LIMIT = 100_000
        private const val FILE_LIMIT = 8 * MIB
        private const val MEDIA_LIMIT = 12 * MIB
        private const val IMAGE_SOURCE_LIMIT = 32 * MIB
        private const val MAX_IMAGE_SIDE = 16_384
        private val imageTypes = setOf(JPEG_MIME_TYPE, "image/png", "image/webp", "image/gif")
        private val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "gif")
        private val geminiMediaTypes = setOf(
            "audio/mpeg", "audio/mp3", "audio/wav", "audio/aac", "audio/flac", "audio/ogg", "audio/mp4",
            "video/mp4", "video/mpeg", "video/mov", "video/quicktime", "video/webm"
        )
        private val textExtensions = setOf("txt", "md", "markdown", "csv", "tsv", "json", "xml", "log")
    }
}

internal fun Bitmap.orientFromExif(file: File): Bitmap {
    val orientation = runCatching {
        ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    return orientFromExif(orientation)
}

internal fun Bitmap.orientFromExif(orientation: Int): Bitmap {
    val matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
        }
    }
    return if (matrix.isIdentity) this else Bitmap.createBitmap(this, 0, 0, width, height, matrix, true)
}

internal fun Iterable<String>.attachmentIds(): Set<String> =
    flatMapTo(mutableSetOf()) { encoded -> decodeAttachments(encoded).map(ChatAttachment::id) }

internal fun removeUnusedAttachmentFiles(
    directory: File, candidates: Set<String>, draftIds: Set<String>, messageAttachments: List<String>
) {
    val unused = candidates - draftIds - messageAttachments.attachmentIds()
    for (id in unused) {
        if (runCatching { UUID.fromString(id).toString() }.getOrNull() != id) continue
        val file = File(directory, id)
        if (file.isFile && !file.delete() && file.exists()) throw IOException("Could not remove unused attachment.")
    }
}

internal fun encodeAttachments(attachments: List<ChatAttachment>): String = JSONArray().apply {
    for (attachment in attachments) put(JSONObject()
        .put("id", attachment.id).put("name", attachment.name)
        .put("mediaType", attachment.mediaType).put("size", attachment.size))
}.toString()

internal fun decodeAttachments(value: String): List<ChatAttachment> {
    val array = JSONArray(value)
    return List(array.length()) { index ->
        val entry = array.getJSONObject(index)
        ChatAttachment(entry.getString("id"), entry.getString("name"), entry.getString("mediaType"), entry.getLong("size"))
    }
}
