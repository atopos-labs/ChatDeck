package com.relaychat.data.backup

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupAttachmentFilesTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val firstId = "11111111-1111-4111-8111-111111111111"
    private val secondId = "22222222-2222-4222-8222-222222222222"

    @Test
    fun importWritesNewAttachmentFiles() {
        val staging = temporary.newFolder("staging")
        val destination = temporary.newFolder("attachments")
        val first = staged(staging, firstId, byteArrayOf(1, 2, 3))
        val second = staged(staging, secondId, byteArrayOf(4, 5))

        val created = BackupAttachmentFiles.import(
            listOf(attachment(firstId, 3), attachment(secondId, 2)),
            mapOf(firstId to first, secondId to second)
        ) { File(destination, it) }

        assertEquals(setOf(File(destination, firstId), File(destination, secondId)), created.toSet())
        assertArrayEquals(byteArrayOf(1, 2, 3), File(destination, firstId).readBytes())
        assertArrayEquals(byteArrayOf(4, 5), File(destination, secondId).readBytes())
    }

    @Test
    fun importReusesAnExistingFileWithIdenticalBytes() {
        val staging = temporary.newFolder("staging")
        val destination = temporary.newFolder("attachments")
        val first = staged(staging, firstId, byteArrayOf(1, 2, 3))
        File(destination, firstId).writeBytes(byteArrayOf(1, 2, 3))

        val created = BackupAttachmentFiles.import(
            listOf(attachment(firstId, 3)),
            mapOf(firstId to first)
        ) { File(destination, it) }

        assertTrue(created.isEmpty())
        assertArrayEquals(byteArrayOf(1, 2, 3), File(destination, firstId).readBytes())
    }

    @Test
    fun importRejectsConflictingBytesAndLeavesExistingFileUntouched() {
        val staging = temporary.newFolder("staging")
        val destination = temporary.newFolder("attachments")
        val first = staged(staging, firstId, byteArrayOf(1, 2, 3))
        val existing = File(destination, firstId).apply { writeBytes(byteArrayOf(9, 9, 9)) }

        assertThrows(BackupException::class.java) {
            BackupAttachmentFiles.import(
                listOf(attachment(firstId, 3)),
                mapOf(firstId to first)
            ) { File(destination, it) }
        }

        assertArrayEquals(byteArrayOf(9, 9, 9), existing.readBytes())
    }

    @Test
    fun importRollsBackFilesCreatedBeforeALaterConflict() {
        val staging = temporary.newFolder("staging")
        val destination = temporary.newFolder("attachments")
        val first = staged(staging, firstId, byteArrayOf(1, 2, 3))
        val second = staged(staging, secondId, byteArrayOf(4, 5))
        File(destination, secondId).writeBytes(byteArrayOf(8, 8))

        assertThrows(BackupException::class.java) {
            BackupAttachmentFiles.import(
                listOf(attachment(firstId, 3), attachment(secondId, 2)),
                mapOf(firstId to first, secondId to second)
            ) { File(destination, it) }
        }

        assertFalse(File(destination, firstId).exists())
        assertArrayEquals(byteArrayOf(8, 8), File(destination, secondId).readBytes())
    }

    @Test
    fun importRejectsMissingOrMismatchedStagedBytes() {
        val staging = temporary.newFolder("staging")
        val destination = temporary.newFolder("attachments")
        val first = staged(staging, firstId, byteArrayOf(1, 2, 3))

        assertThrows(BackupException::class.java) {
            BackupAttachmentFiles.import(
                listOf(attachment(firstId, 4)),
                mapOf(firstId to first)
            ) { File(destination, it) }
        }
        assertThrows(BackupException::class.java) {
            BackupAttachmentFiles.import(
                listOf(attachment(secondId, 2)),
                mapOf(firstId to first)
            ) { File(destination, it) }
        }
    }

    private fun staged(directory: File, id: String, bytes: ByteArray): File =
        File(directory, id).apply { writeBytes(bytes) }

    private fun attachment(id: String, size: Long) = BackupAttachment(
        id = id,
        messageId = "message-1",
        conversationId = "chat-1",
        name = "attachment",
        mediaType = "application/octet-stream",
        size = size
    )
}
