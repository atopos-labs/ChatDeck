package com.relaychat.data.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupArchiveTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val json = """{"format":"chatdeck.backup","formatVersion":1}"""
    private val attachmentId = "11111111-1111-4111-8111-111111111111"
    private val secondAttachmentId = "22222222-2222-4222-8222-222222222222"

    @Test
    fun writeAndReadRoundTripsOneJsonEntry() {
        val archive = ByteArrayOutputStream().also { output ->
            BackupArchive.write(output, json)
        }.toByteArray()
        assertEquals(json, BackupArchive.read(ByteArrayInputStream(archive)))
    }

    @Test
    fun writeAndReadRoundTripsAttachmentBytes() {
        val firstBytes = byteArrayOf(1, 2, 3, 4)
        val secondBytes = "hello".toByteArray()
        val first = temporary.newFile("first").apply { writeBytes(firstBytes) }
        val second = temporary.newFile("second").apply { writeBytes(secondBytes) }
        val archive = ByteArrayOutputStream().also { output ->
            BackupArchive.write(
                output,
                json,
                listOf(
                    BackupArchiveFile(attachmentId, first, firstBytes.size.toLong()),
                    BackupArchiveFile(secondAttachmentId, second, secondBytes.size.toLong())
                )
            )
        }.toByteArray()
        val staging = temporary.newFolder("staging")

        val contents = BackupArchive.read(ByteArrayInputStream(archive), staging)

        assertEquals(json, contents.json)
        assertEquals(setOf(attachmentId, secondAttachmentId), contents.attachments.keys)
        assertArrayEquals(firstBytes, contents.attachments.getValue(attachmentId).readBytes())
        assertArrayEquals(secondBytes, contents.attachments.getValue(secondAttachmentId).readBytes())
    }

    @Test
    fun writeRejectsAnAttachmentWhoseSizeDoesNotMatchItsDescriptor() {
        val file = temporary.newFile("attachment").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertThrows(BackupException::class.java) {
            BackupArchive.write(
                ByteArrayOutputStream(),
                json,
                listOf(BackupArchiveFile(attachmentId, file, 4))
            )
        }
    }

    @Test
    fun readRejectsGarbage() {
        assertThrows(BackupException::class.java) {
            BackupArchive.read(ByteArrayInputStream("not a zip file".toByteArray()))
        }
    }

    @Test
    fun readRejectsMissingBackupEntry() {
        val archive = zip("notes.txt" to "hello".toByteArray())
        assertThrows(BackupException::class.java) {
            BackupArchive.read(ByteArrayInputStream(archive))
        }
    }

    @Test
    fun readRejectsExtraEntriesThatAnOlderReaderCannotUnderstand() {
        val archive = zip(
            BACKUP_JSON_ENTRY to json.toByteArray(),
            "attachments/$attachmentId" to byteArrayOf(1, 2, 3)
        )
        assertThrows(BackupException::class.java) {
            BackupArchive.read(ByteArrayInputStream(archive))
        }
    }

    @Test
    fun readRejectsUnsafeAttachmentEntryNames() {
        val unsafeNames = listOf(
            "attachments/../evil",
            "attachments/$attachmentId/extra",
            "attachments/",
            "attachments/not-a-uuid",
            "attachments/${"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa".uppercase()}",
            "/attachments/$attachmentId",
            "attachments\\$attachmentId"
        )
        val staging = temporary.newFolder("staging")
        unsafeNames.forEach { name ->
            val archive = zip(
                BACKUP_JSON_ENTRY to json.toByteArray(),
                name to byteArrayOf(1, 2, 3)
            )
            assertThrows(name, BackupException::class.java) {
                BackupArchive.read(ByteArrayInputStream(archive), staging)
            }
        }
        assertFalse(java.io.File(temporary.root, "evil").exists())
    }

    @Test
    fun readRejectsZeroLengthAttachmentEntries() {
        val archive = zip(
            BACKUP_JSON_ENTRY to json.toByteArray(),
            "attachments/$attachmentId" to byteArrayOf()
        )
        assertThrows(BackupException::class.java) {
            BackupArchive.read(ByteArrayInputStream(archive), temporary.newFolder("staging"))
        }
    }

    @Test
    fun readRejectsOversizedJsonWithoutBufferingItAll() {
        val archive = zip(BACKUP_JSON_ENTRY to "0123456789".toByteArray())
        assertThrows(BackupException::class.java) {
            BackupArchive.read(ByteArrayInputStream(archive), maxJsonBytes = 9)
        }
    }

    @Test
    fun writeProducesAZipNamedBackupJson() {
        val archive = ByteArrayOutputStream().also { output ->
            BackupArchive.write(output, json)
        }.toByteArray()
        val read = BackupArchive.read(ByteArrayInputStream(archive))
        assertArrayEquals(json.toByteArray(), read.toByteArray())
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }
}
