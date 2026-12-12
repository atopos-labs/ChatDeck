package com.relaychat.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.inputText
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.flow.drop

// Callers keep secrets in memory only. Never use the saveable text-field state for a key.
@Composable
internal fun CredentialField(
    state: TextFieldState,
    label: String,
    enabled: Boolean,
    maxLength: Int,
    isError: Boolean = false,
    onEdited: (() -> Unit)? = null
) {
    if (onEdited != null) {
        val notify by rememberUpdatedState(onEdited)
        LaunchedEffect(state) {
            snapshotFlow { state.text }.drop(1).collect { notify() }
        }
    }
    OutlinedSecureTextField(
        state = state,
        modifier = Modifier.fillMaxWidth().semantics {
            // Visual obfuscation alone leaves the raw value in Android's accessibility tree.
            // Preserve the selection offsets and the field's built-in editing actions.
            val masked = AnnotatedString("•".repeat(state.text.length))
            editableText = masked
            inputText = masked
        },
        enabled = enabled,
        label = { Text(label) },
        isError = isError,
        inputTransformation = InputTransformation.maxLengthReject(maxLength),
        textObfuscationMode = TextObfuscationMode.Hidden
    )
}
