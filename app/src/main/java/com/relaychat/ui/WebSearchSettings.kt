package com.relaychat.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.relaychat.ChatViewModel

@Composable
internal fun WebSearchSettings(viewModel: ChatViewModel, onBack: () -> Unit) {
    var key by remember { mutableStateOf("") }
    var remove by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    SettingsForm("Web search", onBack, changed = remove || key.isNotBlank(), saving = saving, onSave = {
        saving = true
        error = null
        viewModel.saveTavilyKey(if (remove) null else key, onBack) { saving = false; error = it }
    }) {
        Text("Tavily", style = MaterialTheme.typography.titleMedium)
        Text(
            "Tavily adds web sources for models such as AnonRouter. When Tavily search is on, it receives up to the first 400 characters of your current prompt.",
            style = MaterialTheme.typography.bodyMedium
        )
        Text("Private chats use model-native search where available.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = key,
            onValueChange = { key = it.take(512); remove = false },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(if (viewModel.tavilyConfigured) "Replace Tavily key" else "Tavily API key") },
            visualTransformation = PasswordVisualTransformation(),
            enabled = !saving,
            singleLine = true
        )
        if (viewModel.tavilyConfigured) {
            TextButton(onClick = { remove = !remove; if (remove) key = "" }, enabled = !saving) {
                Text(if (remove) "Keep saved key" else "Remove saved key")
            }
            if (remove) Text("Tap Save to remove the key.")
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
