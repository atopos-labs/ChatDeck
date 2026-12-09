package com.relaychat.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BackupExportStagingTest {
    @get:Rule val cache = TemporaryFolder()

    @Test
    fun clearsArchivesFromThePreviousProcessAndKeepsThisProcessArchives() {
        val directory = cache.newFolder("backup-export")
        val stale = File(directory, "pending-backup-stale.zip").apply { writeText("old archive") }
        val unrelated = cache.newFile("unrelated.zip")
        val staging = BackupExportStaging()

        val first = staging.create(cache.root).apply { writeText("active archive") }
        assertFalse(stale.exists())
        assertTrue(unrelated.exists())

        val second = staging.create(cache.root)
        assertEquals("active archive", first.readText())
        assertEquals(setOf(first, second), directory.listFiles()?.toSet())
    }
}
