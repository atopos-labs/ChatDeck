package com.relaychat.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.text.input.KeyboardType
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
        SettingsSectionTitle("Tavily")
        SettingsStatus(if (viewModel.tavilyConfigured) "API key saved" else "No API key saved")
        Text(
            "Tavily adds web sources for models such as AnonRouter. When Tavily search is on, it receives up to the first 400 characters of your current prompt.",
            style = MaterialTheme.typography.bodyMedium
        )
        HorizontalDivider()
        if (remove) {
            SettingsStatus("Save changes to remove the stored API key.")
        } else OutlinedTextField(
            value = key,
            onValueChange = { key = it.take(512); error = null },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(if (viewModel.tavilyConfigured) "Replace Tavily key" else "Tavily API key") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            isError = error != null,
            enabled = !saving,
            singleLine = true
        )
        if (viewModel.tavilyConfigured) {
            TextButton(onClick = {
                remove = !remove
                if (remove) key = ""
                error = null
            }, enabled = !saving) {
                Text(if (remove) "Keep saved key" else "Remove saved key")
            }
        }
        error?.let { SettingsStatus(it, isError = true) }
        SettingsStatus("Private chats use model-native search where available.")
    }
}
