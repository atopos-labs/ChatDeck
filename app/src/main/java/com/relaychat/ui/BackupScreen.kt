package com.relaychat.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.relaychat.BackupFrequency
import com.relaychat.data.backup.BackupExport
import com.relaychat.data.backup.RestoreResult
import java.time.LocalDate

private val backupMimeTypes = arrayOf(
    "application/zip",
    "application/x-zip-compressed",
    "application/octet-stream"
)

@Composable
fun BackupScreen(onBack: () -> Unit, viewModel: BackupViewModel = viewModel()) {
    val colors = MaterialTheme.colorScheme
    val createBackup = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri -> uri?.let(viewModel::export) }
    val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::restore)
    }
    val working = viewModel.working

    Column(Modifier.fillMaxSize()) {
        PageHeader("Back up & restore", onBack)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                "Backups are ZIP files saved wherever you choose. They include chat titles, messages, " +
                    "reply versions, response details, assistants, saved attachments, folders, " +
                    "timestamps, model choices, pins, and message bookmarks. API keys and provider settings are never included.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant
            )
            BackupActionCard(
                title = "Create a backup",
                body = "Save a copy of every chat on this device to a file you can move or store safely.",
                buttonLabel = "Choose save location",
                enabled = !working,
                filled = true,
                onClick = { createBackup.launch(backupFileName()) }
            )
            BackupActionCard(
                title = "Restore a backup",
                body = "Choose a ChatDeck backup file. Chats already on this device are kept, never overwritten.",
                buttonLabel = "Choose backup file",
                enabled = !working,
                filled = false,
                onClick = { openBackup.launch(backupMimeTypes) }
            )
            if (working) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(
                        if (viewModel.operation == BackupOperation.RESTORE) "Restoring backup…"
                        else "Creating backup…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant
                    )
                }
            }
            viewModel.error?.let { message -> BackupErrorCard(message, viewModel::clearFeedback) }
            viewModel.exportResult?.let { result -> BackupExportCard(result, viewModel::clearFeedback) }
            viewModel.restoreResult?.let { result -> RestoreResultCard(result, viewModel::clearFeedback) }
            BackupReminderSettings(viewModel.reminderFrequency, viewModel.lastBackupAt, !working, viewModel::saveReminder)
            Spacer(Modifier.height(2.dp))
            Text(
                "A restore adds only chats that aren’t on this device yet. If a chat ID already exists " +
                    "with different content, the copy on this device wins. Existing attachments are " +
                    "never overwritten. Nothing is deleted. Backup files aren’t encrypted, so store " +
                    "them somewhere you trust.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun BackupReminderSettings(
    frequency: BackupFrequency,
    lastBackupAt: Long,
    enabled: Boolean,
    onSave: (BackupFrequency) -> Boolean
) {
    val context = LocalContext.current
    val notifications = remember(context) { NotificationManagerCompat.from(context) }
    var allowed by remember { mutableStateOf(notifications.areNotificationsEnabled()) }
    var draft by rememberSaveable(frequency) { mutableStateOf(frequency) }
    val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = notifications.areNotificationsEnabled()
    }
    val openSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        allowed = notifications.areNotificationsEnabled()
    }
    Surface(
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shape = RoundedCornerShape(13.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Backup reminders", style = MaterialTheme.typography.titleMedium)
            val lastBackup = if (lastBackupAt == 0L) "No backup created yet" else {
                "Last backup ${DateUtils.getRelativeTimeSpanString(lastBackupAt)}"
            }
            Text(lastBackup, style = MaterialTheme.typography.bodySmall)
            SettingChoice("Frequency", draft.label, BackupFrequency.entries.map { it.label to it }) { draft = it }
            OutlinedButton(
                onClick = {
                    if (onSave(draft) && draft != BackupFrequency.OFF && !allowed && Build.VERSION.SDK_INT >= 33) {
                        requestPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                },
                enabled = enabled && draft != frequency,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) { Text("Save reminders") }
            if (frequency != BackupFrequency.OFF && !allowed) {
                Text("Allow notifications to receive reminders.", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = {
                    openSettings.launch(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                }) { Text("Notification settings") }
            }
        }
    }
}

@Composable
private fun BackupActionCard(
    title: String,
    body: String,
    buttonLabel: String,
    enabled: Boolean,
    filled: Boolean,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outline),
        shape = RoundedCornerShape(13.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            if (filled) {
                Button(
                    onClick = onClick,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(11.dp)
                ) {
                    ActionLabel(GlyphShape.BACKUP, buttonLabel)
                }
            } else {
                OutlinedButton(
                    onClick = onClick,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(11.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = colors.surface,
                        contentColor = colors.onSurface
                    )
                ) {
                    ActionLabel(GlyphShape.RETRY, buttonLabel)
                }
            }
        }
    }
}

@Composable
private fun BackupExportCard(result: BackupExport, onDismiss: () -> Unit) {
    BackupResultCard("Backup created", onDismiss) {
        Text(
            "${count(result.conversations, "chat", "chats")}, " +
                "${count(result.messages, "message", "messages")}, and " +
                "${count(result.attachments, "attachment", "attachments")} were saved.",
            style = MaterialTheme.typography.bodyMedium
        )
        if (result.folders > 0) {
            Text(
                "${count(result.folders, "folder", "folders")} and their chat assignments were saved.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (result.assistants > 0 || result.replyAlternatives > 0) {
            Text(
                "${count(result.assistants, "assistant", "assistants")} and " +
                    "${count(result.replyAlternatives, "reply version", "reply versions")} were saved.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            "API keys, provider settings, and request headers stay on this device.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun RestoreResultCard(result: RestoreResult, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    BackupResultCard("Restore finished", onDismiss) {
        Text(
            "Added ${count(result.conversationsAdded, "chat", "chats")} and " +
                "${count(result.messagesAdded, "message", "messages")}.",
            style = MaterialTheme.typography.bodyMedium
        )
        if (result.conversationsAdded == 0 &&
            result.conversationsUnchanged == 0 &&
            result.conversationsConflicted == 0
        ) {
            Text(
                "This backup contained no chats.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
        if (result.conversationsUnchanged > 0) {
            Text(
                "${count(result.conversationsUnchanged, "chat was", "chats were")} already on this device " +
                    "with identical content.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
        if (result.conversationsConflicted > 0) {
            Text(
                "${count(result.conversationsConflicted, "chat had", "chats had")} the same ID but different " +
                    "content. The copy on this device was kept.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
        if (result.messagesSkippedInExistingChats > 0) {
            Text(
                "Skipped ${count(result.messagesSkippedInExistingChats, "message", "messages")} in chats that " +
                    "were already on this device.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
        if (result.messagesSkippedByIdConflict > 0) {
            Text(
                "Skipped ${count(result.messagesSkippedByIdConflict, "message", "messages")} whose ID was " +
                    "already used on this device.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
        if (result.attachmentsAdded > 0 || result.attachmentsReused > 0) {
            Text(
                "Restored ${count(result.attachmentsAdded, "attachment", "attachments")}" +
                    if (result.attachmentsReused > 0) {
                        " and reused ${count(result.attachmentsReused, "file", "files")} already on this device."
                    } else {
                        "."
                    },
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
        if (result.foldersAdded > 0 || result.folderAssignmentsAdded > 0) {
            Text(
                "Added ${count(result.foldersAdded, "folder", "folders")} and " +
                    "${count(result.folderAssignmentsAdded, "chat assignment", "chat assignments")}.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
        if (result.assistantsAdded > 0 || result.replyAlternativesAdded > 0) {
            Text(
                "Added ${count(result.assistantsAdded, "assistant", "assistants")} and " +
                    "${count(result.replyAlternativesAdded, "reply version", "reply versions")}.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
        if (result.assistantsSkipped > 0) {
            Text(
                "${count(result.assistantsSkipped, "assistant profile", "assistant profiles")} already " +
                    "existed on this device, so the local copy was kept.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
        if (result.replyAlternativesSkipped > 0) {
            Text(
                "Skipped ${count(result.replyAlternativesSkipped, "reply version", "reply versions")} that belonged to " +
                    "chats or messages already on this device.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun BackupResultCard(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.tertiaryContainer,
        contentColor = colors.onTertiaryContainer,
        shape = RoundedCornerShape(13.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Dismiss") }
        }
    }
}

@Composable
private fun BackupErrorCard(message: String, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.errorContainer,
        contentColor = colors.onErrorContainer,
        shape = RoundedCornerShape(13.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Couldn’t finish", style = MaterialTheme.typography.titleMedium)
            Text(message, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Dismiss") }
        }
    }
}

private fun count(value: Int, singular: String, plural: String): String =
    "$value ${if (value == 1) singular else plural}"

private fun backupFileName(): String = "chatdeck-backup-${LocalDate.now()}.zip"
