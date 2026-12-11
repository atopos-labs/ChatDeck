package com.relaychat

import android.app.backup.BackupAgentHelper
import com.relaychat.data.ChatDatabase
import kotlinx.coroutines.runBlocking

class ChatDeckBackupAgent : BackupAgentHelper() {
    override fun onRestoreFinished() {
        super.onRestoreFinished()
        if (!getDatabasePath(ChatDatabase.FILE_NAME).isFile) return

        // A restored database can contain claims for jobs from the previous installation.
        runBlocking { ChatDatabase.get(this@ChatDeckBackupAgent).chatDao().pauseRestoredSchedules() }
    }
}
