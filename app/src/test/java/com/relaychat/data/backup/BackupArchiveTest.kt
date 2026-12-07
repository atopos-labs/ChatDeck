package com.relaychat.data.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BackupArchiveTest {
    private val json = """{"format":"chatdeck.backup","formatVersion":1}"""

    @Test
    fun writeAndReadRoundTripsOneJsonEntry() {
        val archive = ByteArrayOutputStream().also { output ->
            BackupArchive.write(output, json)
        }.toByteArray()
        assertEquals(json, BackupArchive.read(ByteArrayInputStream(archive)))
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
            "attachments/photo.png" to byteArrayOf(1, 2, 3)
        )
        assertThrows(BackupException::class.java) {
            BackupArchive.read(ByteArrayInputStream(archive))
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
