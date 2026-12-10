package com.relaychat.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/** The caller supplies the live request state and cancellation action. */
@Composable
fun ActiveTasksPanel(
    isActive: Boolean,
    canStop: Boolean,
    generatingTitle: Boolean,
    onStop: () -> Unit,
    onBack: () -> Unit,
    replyChatTitle: String? = null,
    replyModelLabel: String? = null,
    titleChatTitle: String? = null,
    titleModelLabel: String? = null,
    onOpenReply: (() -> Unit)? = null,
    onOpenTitle: (() -> Unit)? = null,
    compacting: Boolean = false
) {
    val context = LocalContext.current
    var notificationsAllowed by remember(context) {
        mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled())
    }
    var notificationPermissionRequested by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notificationsAllowed = NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsAllowed = NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Active chat tasks", onBack)
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (isActive) {
                TaskCard(if (compacting) "Compacting chat" else "Generating reply", replyChatTitle, replyModelLabel, onOpenReply) {
                    Button(onClick = onStop, enabled = canStop) { Text(if (compacting) "Stop compaction" else "Stop reply") }
                }
            }
            if (generatingTitle) TaskCard("Generating a chat title", titleChatTitle, titleModelLabel, onOpenTitle)
            if (!isActive && !generatingTitle) {
                Text("No active chat tasks", style = MaterialTheme.typography.titleMedium)
                Text("Replies, title updates, and chat compaction appear here while they’re running.", style = MaterialTheme.typography.bodySmall)
            }
            if (!notificationsAllowed) {
                val canRequestPermission = Build.VERSION.SDK_INT >= 33 && !notificationPermissionRequested
                TextButton(onClick = {
                    if (canRequestPermission) {
                        notificationPermissionRequested = true
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                }) { Text(if (canRequestPermission) "Enable reply notifications" else "Notification settings") }
            }
        }
    }
}

@Composable
private fun TaskCard(
    heading: String,
    chat: String?,
    model: String?,
    onOpen: (() -> Unit)?,
    primaryAction: @Composable () -> Unit = {}
) {
    UsagePanel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(heading, style = MaterialTheme.typography.titleMedium)
        }
        chat?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        model?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (onOpen != null) TextButton(onClick = onOpen) { Text("Open chat") }
        primaryAction()
    }
}
