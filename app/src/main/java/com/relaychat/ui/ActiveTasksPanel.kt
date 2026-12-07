package com.relaychat.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** The caller supplies the live request state and cancellation action. */
@Composable
fun ActiveTasksPanel(isActive: Boolean, canStop: Boolean, generatingTitle: Boolean, onStop: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    var notificationsAllowed by remember(context) {
        mutableStateOf(Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notificationsAllowed = it }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Active tasks", onBack)
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (isActive) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator()
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Generating reply", style = MaterialTheme.typography.titleMedium)
                        Text("Reply in progress.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Button(onClick = onStop, enabled = canStop) { Text("Stop reply") }
            }
            if (generatingTitle) Text("Generating a chat title", style = MaterialTheme.typography.titleMedium)
            if (!isActive && !generatingTitle) {
                Text("No active tasks.")
            }
            if (!notificationsAllowed && Build.VERSION.SDK_INT >= 33) {
                TextButton(onClick = { permission.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Enable reply notifications") }
            }
        }
    }
}
