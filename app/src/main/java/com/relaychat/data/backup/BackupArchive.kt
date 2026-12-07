package com.relaychat.data.backup

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * ZIP container for a logical backup. Version 1 contains exactly one `backup.json` entry.
 *
 * The same container can hold attachments later, but a reader must know about an entry before it
 * accepts it. Rejecting unknown entries and a newer `formatVersion` keeps an older ChatDeck from
 * silently dropping data that a newer version wrote.
 */
internal object BackupArchive {
    fun write(destination: OutputStream, json: String) {
        ZipOutputStream(destination).use { zip ->
            zip.putNextEntry(ZipEntry(BACKUP_JSON_ENTRY))
            zip.write(json.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.finish()
        }
    }

    fun read(source: InputStream, maxJsonBytes: Long = MAX_BACKUP_JSON_BYTES): String {
        val limited = LimitedInputStream(source, MAX_BACKUP_BYTES)
        try {
            ZipInputStream(limited).use { zip ->
                val entry = zip.nextEntry ?: throw damaged()
                if (entry.isDirectory || entry.name != BACKUP_JSON_ENTRY) throw unsupported()
                val json = readBounded(zip, maxJsonBytes).decodeToString()
                if (zip.nextEntry != null) throw unsupported()
                return json
            }
        } catch (failure: BackupException) {
            throw failure
        } catch (_: ZipException) {
            throw damaged()
        } catch (_: IOException) {
            throw BackupException("ChatDeck couldn’t read this backup file.")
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

    private fun damaged() =
        BackupException("This file isn’t a valid ChatDeck backup. Choose a backup created by ChatDeck.")

    private fun unsupported() =
        BackupException("This backup contains files that this version of ChatDeck doesn’t recognize. Update the app and try again.")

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
}
