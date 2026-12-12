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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import com.relaychat.data.ChatFolderState
import com.relaychat.data.ProjectSummary
import com.relaychat.data.projectSummary
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.relaychat.BackupFrequency
import com.relaychat.data.backup.BackupExport
import com.relaychat.data.backup.RestorePreview
import com.relaychat.data.backup.RestoreResult
import java.time.LocalDate

private val backupMimeTypes = arrayOf(
    "application/zip",
    "application/x-zip-compressed",
    "application/octet-stream"
)

@Composable
fun BackupScreen(folders: ChatFolderState, onBack: () -> Unit, onOpenImages: () -> Unit, viewModel: BackupViewModel = viewModel()) {
    val projects = remember(folders.folders) { folders.projectSummary() }
    val colors = MaterialTheme.colorScheme
    val createBackup = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri -> viewModel.finishExport(uri) }
    LaunchedEffect(viewModel.chooseExportLocation) {
        if (viewModel.chooseExportLocation) {
            viewModel.consumeExportLocationRequest()
            runCatching { createBackup.launch(backupFileName()) }
                .onFailure { viewModel.exportLocationUnavailable() }
        }
    }
    val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::reviewRestore)
    }
    val working = viewModel.working
    val scroll = rememberScrollState()
    var coverageOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(working, viewModel.error, viewModel.exportResult, viewModel.restoreResult) {
        if (working || viewModel.error != null || viewModel.exportResult != null || viewModel.restoreResult != null) {
            scroll.animateScrollTo(0)
        }
    }

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        PageHeader("Back up & restore", onBack)
        Column(
            Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth()
                .verticalScroll(scroll).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SettingsSectionTitle("Chat backup")
            Text("Chats, attachments, bookmarks, folders, projects, assistants and saved prompts are included in the ZIP.",
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            if (projects.projects > 0) Text(projects.description(), style = MaterialTheme.typography.bodyMedium)
            Text("Schedules, generated images and API keys are excluded.",
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            TextButton(onClick = { coverageOpen = !coverageOpen }) {
                ActionLabel(if (coverageOpen) GlyphShape.UP else GlyphShape.DOWN,
                    if (coverageOpen) "Hide backup details" else "View backup details")
            }
            if (coverageOpen) {
                Text("Saved chats include transcripts, timestamps, model selections, pins, archive status, " +
                    "reply versions, reply details and active summaries. Empty folders and chat folder assignments are included.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Private chats, drafts, request and usage history, provider profiles, credentials and app preferences are also excluded.",
                    style = MaterialTheme.typography.bodySmall)
            }
            if (working) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    SettingsStatus(
                        when (viewModel.operation) {
                            BackupOperation.REVIEW -> "Reviewing backup…"
                            BackupOperation.RESTORE -> "Restoring backup…"
                            else -> "Creating backup…"
                        }
                    )
                }
            }
            viewModel.error?.let { message -> BackupErrorCard(message, viewModel::clearFeedback) }
            viewModel.exportResult?.let { result -> BackupExportCard(result, viewModel::clearFeedback) }
            viewModel.restoreResult?.let { result -> RestoreResultCard(result, viewModel::clearFeedback) }
            BackupActionCard(
                title = "Create a backup",
                body = "Saves chat history as an unencrypted ZIP. Choose a location you trust.",
                buttonLabel = "Choose save location",
                enabled = !working,
                filled = true,
                onClick = viewModel::prepareExport
            )
            BackupActionCard(
                title = "Restore a backup",
                body = "Review what the backup will add before restoring. Existing chats are kept.",
                buttonLabel = "Choose backup file",
                enabled = !working,
                filled = false,
                onClick = {
                    try { openBackup.launch(backupMimeTypes) }
                    catch (_: android.content.ActivityNotFoundException) { viewModel.restorePickerUnavailable() }
                }
            )
            TextButton(onClick = onOpenImages, enabled = !working) {
                ActionLabel(GlyphShape.IMAGE, "Export generated images")
            }
            BackupReminderSettings(viewModel.reminderFrequency, viewModel.lastBackupAt, !working, viewModel::saveReminder)
            Spacer(Modifier.height(2.dp))
            Text(
                "A restore adds only chats that aren’t on this device yet. If a chat ID already exists " +
                    "with different content, the copy on this device wins. Saved prompts follow the same rule.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
    }
    viewModel.restorePreview?.let { preview ->
        RestoreReviewDialog(preview, viewModel.reviewUpdated, viewModel::cancelReview, viewModel::restore)
    }
}

@Composable
private fun RestoreReviewDialog(preview: RestorePreview, updated: Boolean, onCancel: () -> Unit, onRestore: () -> Unit) {
    val newItems = listOfNotNull(
        preview.newChats.takeIf { it > 0 }?.let { count(it, "new chat", "new chats") },
        preview.newMessages.takeIf { it > 0 }?.let { count(it, "message", "messages") },
        preview.attachments.takeIf { it > 0 }?.let { count(it, "attachment", "attachments") }
    )
    val kept = listOfNotNull(
        preview.unchangedChats.takeIf { it > 0 }?.let { count(it, "matching chat", "matching chats") },
        preview.conflictingChats.takeIf { it > 0 }?.let { count(it, "conflicting chat", "conflicting chats") },
        preview.unchangedSavedPrompts.takeIf { it > 0 }?.let { count(it, "matching saved prompt", "matching saved prompts") },
        preview.conflictingSavedPrompts.takeIf { it > 0 }?.let { count(it, "conflicting saved prompt", "conflicting saved prompts") }
    )
    val ancillary = listOfNotNull(
        preview.newSavedPrompts.takeIf { it > 0 }?.let { count(it, "new saved prompt", "new saved prompts") },
        preview.newAssistants.takeIf { it > 0 }?.let { count(it, "assistant", "assistants") },
        preview.newFolders.takeIf { it > 0 }?.let { count(it, "folder", "folders") },
        preview.newFolderAssignments.takeIf { it > 0 }?.let { count(it, "folder assignment", "folder assignments") }
    )
    val hasChanges = preview.newChats > 0 || preview.attachments > 0 || ancillary.isNotEmpty()
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Review backup restore") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (updated) Text("Data on this device changed. Review the updated counts before restoring.")
                if (preview.projects.projects > 0) Text(preview.projects.description())
                if (preview.projectConflicts > 0) {
                    Text("Project conflicts (${preview.projectConflicts}). Both versions will be kept separately. Existing chat assignments stay unchanged.")
                }
                if (newItems.isNotEmpty()) Text(newItems.joinToString(" · "))
                if (ancillary.isNotEmpty()) Text(ancillary.joinToString(" · "))
                if (kept.isNotEmpty()) Text("Keep ${kept.joinToString(", ")} already on this device.")
                if (!hasChanges) Text("This backup has nothing new to add.")
            }
        },
        confirmButton = {
            TextButton(onClick = if (hasChanges) onRestore else onCancel) { Text(if (hasChanges) "Restore" else "Done") }
        },
        dismissButton = if (hasChanges) ({ TextButton(onClick = onCancel) { Text("Cancel") } }) else null
    )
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
            SettingsSectionTitle("Backup reminders")
            val lastBackup = if (lastBackupAt == 0L) "No backup created yet" else {
                "Last backup ${DateUtils.getRelativeTimeSpanString(lastBackupAt)}"
            }
            Text(lastBackup, style = MaterialTheme.typography.bodySmall)
            Column(Modifier.selectableGroup()) {
                BackupFrequency.entries.forEach { interval ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(draft == interval, enabled = enabled, role = Role.RadioButton) { draft = interval },
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = draft == interval, onClick = null, enabled = enabled)
                        Text(interval.label)
                    }
                }
            }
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
            SettingsSectionTitle(title)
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
        if (result.savedPrompts > 0) {
            Text("Saved ${count(result.savedPrompts, "prompt", "prompts")}.", style = MaterialTheme.typography.bodySmall)
        }
        if (result.projects.projects > 0) Text(result.projects.description(), style = MaterialTheme.typography.bodySmall)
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
        if (result.conversationsAdded > 0) {
            Text(
                "Added ${count(result.conversationsAdded, "chat", "chats")} and " +
                    "${count(result.messagesAdded, "message", "messages")}.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        if (result.savedPromptsAdded > 0) {
            Text("Added ${count(result.savedPromptsAdded, "saved prompt", "saved prompts")}.")
        }
        if (result.savedPromptsUnchanged > 0) {
            Text("${count(result.savedPromptsUnchanged, "saved prompt already matched", "saved prompts already matched")} the device copy.")
        }
        if (result.savedPromptsConflicted > 0) {
            Text("Kept the device copy of ${count(result.savedPromptsConflicted, "conflicting saved prompt", "conflicting saved prompts")}.")
        }
        if (result.conversationsAdded == 0 &&
            result.conversationsUnchanged == 0 &&
            result.conversationsConflicted == 0 && result.savedPromptsAdded == 0 &&
            result.savedPromptsUnchanged == 0 && result.savedPromptsConflicted == 0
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
        if (result.projectConflicts > 0) {
            Text("Kept both versions of conflicting projects (${result.projectConflicts}). Existing chat assignments were preserved.")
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
            Text(title, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium)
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
            SettingsSectionTitle("Couldn’t finish")
            Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Dismiss") }
        }
    }
}

private fun ProjectSummary.description(): String =
    "The ZIP includes ${count(projects, "project", "projects")} ($withInstructions with instructions), " +
        "project model settings and extracted text from ${count(documents, "shared document", "shared documents")}. " +
        "Instructions and document text total ${"%,d".format(textBytes)} bytes (UTF-8) before compression."

private fun count(value: Int, singular: String, plural: String): String =
    "${compactNumber(value)} ${if (value == 1) singular else plural}"

private fun backupFileName(): String = "chatdeck-backup-${LocalDate.now()}.zip"
