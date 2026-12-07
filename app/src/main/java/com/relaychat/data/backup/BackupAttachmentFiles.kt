package com.relaychat.data.backup

import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Moves staged attachment bytes into the app-private attachment store without ever overwriting
 * existing data.
 *
 * A file with the same ID and identical bytes is reused. A file with the same ID but different
 * bytes is a conflict, so the restore stops and reports that nothing was changed. Files created by
 * a failed import are removed before the exception leaves this object.
 */
internal object BackupAttachmentFiles {
    fun import(
        attachments: List<BackupAttachment>,
        staged: Map<String, File>,
        destinationFor: (String) -> File
    ): List<File> {
        val created = ArrayList<File>()
        try {
            attachments.forEach { attachment ->
                val source = staged[attachment.id] ?: throw damaged()
                if (!source.isFile || source.length() != attachment.size) throw damaged()
                val destination = try {
                    destinationFor(attachment.id)
                } catch (_: IllegalArgumentException) {
                    throw damaged()
                }
                if (destination.exists()) {
                    if (!destination.isFile || !sameContent(source, destination)) throw conflict()
                    return@forEach
                }
                val parent = destination.parentFile ?: throw BackupException(
                    "ChatDeck couldn’t prepare storage for this restore."
                )
                if (!parent.isDirectory && !parent.mkdirs()) {
                    throw BackupException("ChatDeck couldn’t prepare storage for this restore.")
                }
                val temporary = File(parent, ".${destination.name}.${UUID.randomUUID()}.tmp")
                try {
                    source.inputStream().use { input ->
                        temporary.outputStream().use { output ->
                            copyExpected(input, output, attachment.size)
                        }
                    }
                    if (!temporary.renameTo(destination)) {
                        // Another writer may have won the race with identical bytes.
                        if (destination.isFile && sameContent(source, destination)) {
                            temporary.delete()
                            return@forEach
                        }
                        throw conflict()
                    }
                    created += destination
                } finally {
                    temporary.delete()
                }
            }
            return created
        } catch (failure: Throwable) {
            created.forEach { it.delete() }
            throw failure
        }
    }

    private fun sameContent(first: File, second: File): Boolean {
        if (first.length() != second.length()) return false
        try {
            first.inputStream().use { left ->
                second.inputStream().use { right ->
                    val leftBuffer = ByteArray(32 * 1024)
                    val rightBuffer = ByteArray(32 * 1024)
                    while (true) {
                        val leftRead = left.read(leftBuffer)
                        val rightRead = right.read(rightBuffer)
                        if (leftRead != rightRead) return false
                        if (leftRead < 0) return true
                        for (index in 0 until leftRead) {
                            if (leftBuffer[index] != rightBuffer[index]) return false
                        }
                    }
                }
            }
        } catch (_: IOException) {
            return false
        }
    }

    private fun copyExpected(input: java.io.InputStream, output: java.io.OutputStream, expected: Long) {
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > expected) throw damaged()
            output.write(buffer, 0, read)
        }
        if (total != expected) throw damaged()
    }

    private fun damaged() =
        BackupException("This file isn’t a valid ChatDeck backup. Choose a backup created by ChatDeck.")

    private fun conflict() = BackupException(
        "This backup has an attachment that conflicts with one already on this device. Nothing was changed."
    )
}
