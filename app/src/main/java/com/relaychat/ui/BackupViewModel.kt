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
import com.relaychat.data.backup.PreparedRestore
import com.relaychat.data.backup.RestorePreview
import com.relaychat.data.backup.RestorePreviewChanged
import com.relaychat.data.backup.RestoreResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class BackupOperation { EXPORT, REVIEW, RESTORE }

class BackupViewModel(application: Application) : AndroidViewModel(application) {
    private val service = ChatBackupService(application)
    private val reminders = BackupReminders(application)
    private var prepared: PreparedRestore? = null
    internal var restorePreview by mutableStateOf<RestorePreview?>(null)
        private set
    internal var reviewUpdated by mutableStateOf(false)
        private set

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

    internal fun reviewRestore(uri: Uri) {
        if (working || prepared != null) return
        clearFeedback()
        working = true
        operation = BackupOperation.REVIEW
        viewModelScope.launch {
            try {
                val backup = service.prepareRestore(uri)
                prepared = backup
                restorePreview = backup.preview
                reviewUpdated = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: BackupException) {
                error = failure.message ?: "ChatDeck couldn’t review this backup."
            } finally {
                operation = null
                working = false
            }
        }
    }

    internal fun cancelReview() {
        if (working) return
        val backup = prepared ?: return
        prepared = null
        restorePreview = null
        viewModelScope.launch { discard(backup) }
    }

    internal fun restore() {
        if (working) return
        val backup = prepared ?: return
        val approved = restorePreview ?: return
        prepared = null
        restorePreview = null
        reviewUpdated = false
        working = true
        operation = BackupOperation.RESTORE
        viewModelScope.launch {
            try {
                restoreResult = service.restore(backup, approved)
            } catch (changed: RestorePreviewChanged) {
                prepared = backup
                restorePreview = changed.preview
                reviewUpdated = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: BackupException) {
                error = failure.message ?: "ChatDeck couldn’t restore this backup."
            } catch (_: Exception) {
                error = "ChatDeck couldn’t restore this backup."
            } finally {
                if (prepared !== backup) discard(backup)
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

    private suspend fun discard(backup: PreparedRestore) =
        withContext(NonCancellable + Dispatchers.IO) { runCatching { backup.close() } }

    override fun onCleared() {
        prepared?.let { runCatching { it.close() } }
        super.onCleared()
    }
}
