package com.relaychat.data.backup

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** One attachment file to place in a backup. [size] is the descriptor size from the backup. */
internal class BackupArchiveFile(val id: String, val file: File, val size: Long)

/** The JSON document plus attachment bytes staged in app-private storage. */
internal data class BackupArchiveContents(val json: String, val attachments: Map<String, File>)

/**
 * ZIP container for a logical backup.
 *
 * Version 1 contains exactly one `backup.json` entry. Version 2 may also contain one
 * `attachments/<uuid>` entry per attachment descriptor. Readers reject unknown entry names,
 * directory entries, duplicate names, unsafe paths, and entry counts or uncompressed sizes beyond
 * the documented bounds. A reader that only understands version 1 can still use [read] with no
 * staging directory, which rejects attachment entries.
 */
internal object BackupArchive {
    fun write(
        destination: OutputStream,
        json: String,
        attachmentFiles: List<BackupArchiveFile> = emptyList()
    ) {
        if (json.toByteArray(Charsets.UTF_8).size > MAX_BACKUP_JSON_BYTES) {
            throw BackupException("Your chat history is too large for one backup file.")
        }
        if (attachmentFiles.size > MAX_ATTACHMENTS) {
            throw BackupException("Your chat history is too large for one backup file.")
        }
        val attachmentIds = HashSet<String>(attachmentFiles.size)
        attachmentFiles.forEach { attachment ->
            if (!isAttachmentId(attachment.id) || !attachmentIds.add(attachment.id)) {
                throw BackupException("Some local attachments can’t be backed up because they are outside ChatDeck’s limits.")
            }
            if (!attachment.file.isFile || attachment.size !in 1..MAX_ATTACHMENT_BYTES ||
                attachment.file.length() != attachment.size
            ) {
                throw BackupException("An attachment in your chat history is missing or unreadable. Reattach it and try again.")
            }
        }

        val limited = LimitedOutputStream(destination, MAX_BACKUP_BYTES)
        var uncompressed = json.toByteArray(Charsets.UTF_8).size.toLong()
        checkUncompressed(uncompressed)
        try {
            ZipOutputStream(BufferedOutputStream(limited)).use { zip ->
                zip.putNextEntry(ZipEntry(BACKUP_JSON_ENTRY))
                zip.write(json.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                attachmentFiles.sortedBy { it.id }.forEach { attachment ->
                    if (uncompressed + attachment.size > MAX_BACKUP_UNCOMPRESSED_BYTES) {
                        throw BackupException("Your chat history is too large for one backup file.")
                    }
                    zip.putNextEntry(ZipEntry(attachmentEntryName(attachment.id)))
                    attachment.file.inputStream().use { input ->
                        val copied = copyBounded(input, zip, attachment.size)
                        if (copied != attachment.size) {
                            throw BackupException("An attachment in your chat history changed while ChatDeck was backing it up.")
                        }
                    }
                    zip.closeEntry()
                    uncompressed += attachment.size
                    checkUncompressed(uncompressed)
                }
                zip.finish()
            }
        } catch (failure: BackupException) {
            throw failure
        } catch (_: ZipException) {
            throw BackupException("ChatDeck couldn’t create this backup. Nothing was changed on this device.")
        } catch (_: IOException) {
            throw BackupException("ChatDeck couldn’t create this backup. Nothing was changed on this device.")
        }
    }

    /** Reads a version 1 backup and rejects any entry other than `backup.json`. */
    fun read(source: InputStream, maxJsonBytes: Long = MAX_BACKUP_JSON_BYTES): String =
        readInternal(source, stagingDirectory = null, maxJsonBytes = maxJsonBytes, allowAttachments = false).json

    /**
     * Reads a version 2 backup. Attachment entries are streamed into [stagingDirectory], which must
     * be an app-private directory owned by the caller and deleted when the restore finishes.
     */
    fun read(
        source: InputStream,
        stagingDirectory: File,
        maxJsonBytes: Long = MAX_BACKUP_JSON_BYTES
    ): BackupArchiveContents =
        readInternal(source, stagingDirectory, maxJsonBytes, allowAttachments = true)

    private fun readInternal(
        source: InputStream,
        stagingDirectory: File?,
        maxJsonBytes: Long,
        allowAttachments: Boolean
    ): BackupArchiveContents {
        val limited = LimitedInputStream(source, MAX_BACKUP_BYTES)
        try {
            BufferedInputStream(limited).use { buffered ->
                ZipInputStream(buffered).use { zip ->
                    var entries = 0
                    var total = 0L
                    var json: String? = null
                    val attachments = LinkedHashMap<String, File>()
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        if (++entries > MAX_BACKUP_ENTRIES) throw tooManyEntries()
                        if (entry.isDirectory) throw unsupported()
                        when {
                            entry.name == BACKUP_JSON_ENTRY -> {
                                if (json != null) throw unsupported()
                                val limit = minOf(maxJsonBytes, MAX_BACKUP_UNCOMPRESSED_BYTES - total)
                                if (limit <= 0) throw BackupException("This backup is too large to open.")
                                val bytes = readBounded(zip, limit)
                                total += bytes.size
                                json = bytes.decodeToString()
                            }

                            entry.name.startsWith(BACKUP_ATTACHMENT_ENTRY_PREFIX) -> {
                                if (!allowAttachments) throw unsupported()
                                val id = attachmentId(entry.name) ?: throw unsupported()
                                if (attachments.containsKey(id)) throw damaged()
                                val directory = stagingDirectory ?: throw unsupported()
                                if (!directory.isDirectory && !directory.mkdirs()) {
                                    throw BackupException("ChatDeck couldn’t prepare storage for this restore.")
                                }
                                val limit = minOf(MAX_ATTACHMENT_BYTES, MAX_BACKUP_UNCOMPRESSED_BYTES - total)
                                if (limit <= 0) throw BackupException("This backup is too large to open.")
                                val file = File(directory, id)
                                val size = readToFileBounded(zip, file, limit)
                                total += size
                                attachments[id] = file
                            }

                            else -> throw unsupported()
                        }
                    }
                    val document = json ?: throw damaged()
                    if (allowAttachments && stagingDirectory == null) throw unsupported()
                    return BackupArchiveContents(document, attachments)
                }
            }
        } catch (failure: BackupException) {
            throw failure
        } catch (_: ZipException) {
            throw damaged()
        } catch (_: IOException) {
            throw BackupException("ChatDeck couldn’t read this backup file.")
        }
    }

    private fun attachmentId(name: String): String? {
        if (!name.startsWith(BACKUP_ATTACHMENT_ENTRY_PREFIX)) return null
        val id = name.removePrefix(BACKUP_ATTACHMENT_ENTRY_PREFIX)
        return id.takeIf(::isAttachmentId)
    }

    private fun checkUncompressed(bytes: Long) {
        if (bytes > MAX_BACKUP_UNCOMPRESSED_BYTES) {
            throw BackupException("This backup is too large to open.")
        }
    }

    private fun readBounded(input: InputStream, limit: Long): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) throw BackupException("This backup is too large to open.")
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun readToFileBounded(input: InputStream, destination: File, limit: Long): Long {
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        try {
            destination.outputStream().use { output ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > limit) throw BackupException("This backup is too large to open.")
                    output.write(buffer, 0, read)
                }
            }
            if (total == 0L) throw damaged()
            return total
        } catch (failure: Throwable) {
            destination.delete()
            throw failure
        }
    }

    private fun copyBounded(input: InputStream, output: OutputStream, limit: Long): Long {
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) throw BackupException("An attachment in your chat history changed while ChatDeck was backing it up.")
            output.write(buffer, 0, read)
        }
        return total
    }

    private fun damaged() =
        BackupException("This file isn’t a valid ChatDeck backup. Choose a backup created by ChatDeck.")

    private fun unsupported() =
        BackupException("This backup contains files that this version of ChatDeck doesn’t recognize. Update the app and try again.")

    private fun tooManyEntries() =
        BackupException("This backup has more files than ChatDeck can restore.")

    private class LimitedInputStream(
        private val source: InputStream,
        private val limit: Long
    ) : InputStream() {
        private var read = 0L

        override fun read(): Int {
            val value = source.read()
            if (value >= 0) count(1)
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val value = source.read(buffer, offset, length)
            if (value > 0) count(value.toLong())
            return value
        }

        override fun close() = source.close()

        private fun count(bytes: Long) {
            read += bytes
            if (read > limit) throw BackupException("This backup is too large to open.")
        }
    }

    private class LimitedOutputStream(
        output: OutputStream,
        private val limit: Long
    ) : FilterOutputStream(output) {
        private var written = 0L

        override fun write(value: Int) {
            count(1)
            out.write(value)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            count(length.toLong())
            out.write(buffer, offset, length)
        }

        private fun count(bytes: Long) {
            written += bytes
            if (written > limit) throw BackupException("Your chat history is too large for one backup file.")
        }
    }
}
