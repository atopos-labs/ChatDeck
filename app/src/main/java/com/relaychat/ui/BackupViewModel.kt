package com.relaychat.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.relaychat.BackupFrequency
import com.relaychat.BackupReminders
import com.relaychat.data.backup.BackupException
import com.relaychat.data.backup.BackupExport
import com.relaychat.data.backup.ChatBackupService
import com.relaychat.data.backup.RestoreResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

enum class BackupOperation { EXPORT, RESTORE }

class BackupViewModel(application: Application) : AndroidViewModel(application) {
    private val service = ChatBackupService(application)
    private val reminders = BackupReminders(application)

    internal var reminderFrequency by mutableStateOf(reminders.frequency)
        private set
    internal var lastBackupAt by mutableStateOf(reminders.lastBackupAt)
        private set

    internal fun saveReminder(frequency: BackupFrequency): Boolean =
        try {
            reminders.save(frequency)
            reminderFrequency = reminders.frequency
            true
        } catch (_: Exception) {
            error = "Could not schedule backup reminders."
            false
        }

    var working by mutableStateOf(false)
        private set
    var operation by mutableStateOf<BackupOperation?>(null)
        private set
    var exportResult by mutableStateOf<BackupExport?>(null)
        private set
    var restoreResult by mutableStateOf<RestoreResult?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun export(uri: Uri) {
        if (working) return
        clearFeedback()
        working = true
        operation = BackupOperation.EXPORT
        viewModelScope.launch {
            try {
                exportResult = service.export(uri)
                runCatching { reminders.backupCompleted() }
                lastBackupAt = reminders.lastBackupAt
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: BackupException) {
                error = failure.message ?: "ChatDeck couldn’t create this backup."
            } catch (_: Exception) {
                error = "ChatDeck couldn’t create this backup."
            } finally {
                operation = null
                working = false
            }
        }
    }

    fun restore(uri: Uri) {
        if (working) return
        clearFeedback()
        working = true
        operation = BackupOperation.RESTORE
        viewModelScope.launch {
            try {
                restoreResult = service.restore(uri)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: BackupException) {
                error = failure.message ?: "ChatDeck couldn’t restore this backup."
            } catch (_: Exception) {
                error = "ChatDeck couldn’t restore this backup."
            } finally {
                operation = null
                working = false
            }
        }
    }

    fun clearFeedback() {
        exportResult = null
        restoreResult = null
        error = null
    }
}
