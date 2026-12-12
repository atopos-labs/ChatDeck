package com.relaychat.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.relaychat.ChatViewModel
import com.relaychat.network.CHATGPT_USAGE_URL

private fun Context.openChatGptPage(url: String) {
    startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@Composable
internal fun ChatGptUsageLink(label: String = "Manage usage") {
    val context = LocalContext.current
    TextButton(onClick = {
        try { context.openChatGptPage(CHATGPT_USAGE_URL) }
        catch (_: ActivityNotFoundException) { Toast.makeText(context, "Enable a browser to open ChatGPT settings.", Toast.LENGTH_LONG).show() }
    }) { Text(label) }
}

@Composable
internal fun ChatGptAccountDialog(viewModel: ChatViewModel, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    LaunchedEffect(viewModel) { viewModel.reloadChatGptAccounts() }
    val info = viewModel.chatGptAccounts
    val waiting = viewModel.chatGptConnecting
    val enabled = !waiting && !viewModel.busy
    val connect: (String?) -> Unit = { id -> viewModel.connectChatGpt(id, context::openChatGptPage) }
    if (info.firstUse && info.canChat) {
        AlertDialog(
            onDismissRequest = viewModel::acknowledgeChatGptPlan,
            title = { Text("You’re using your ChatGPT plan") },
            text = { Text("Eligible requests in ChatDeck use your ChatGPT plan or credits. You can review usage and adjust limits in ChatGPT settings.") },
            confirmButton = { Button(onClick = viewModel::acknowledgeChatGptPlan) { Text("Got it") } }
        )
        return
    }
    val close = { viewModel.cancelChatGptSignIn(); onClose() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("ChatGPT plan") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Messages and scheduled prompts using a ChatGPT plan model use the active account’s plan or credits.")
                info.accounts.forEach { account ->
                    val current = account.client == info.active
                    Text(account.label, style = MaterialTheme.typography.titleSmall)
                    Text(listOf(if (current && account.connected) "In use" else if (current) "Plan access needed" else "Saved account",
                        account.client.takeLast(8)).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { connect(account.client) }, enabled = enabled) {
                        Text(when {
                            current && account.connected -> "Reconnect"
                            current -> "Authorize plan usage"
                            else -> "Use this account"
                        })
                    }
                    if (account.signedIn) TextButton(onClick = { viewModel.signOutChatGpt(account.client) }, enabled = enabled) {
                        Text("Sign out")
                    }
                }
                if (waiting) Text(if (viewModel.chatGptSigningOut) "Signing out…" else "Waiting for ChatGPT…", style = MaterialTheme.typography.bodyMedium)
                viewModel.chatGptMessage?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                if (info.accounts.isNotEmpty()) ChatGptUsageLink()
                Button(onClick = { connect(null) }, enabled = enabled) { Text("Continue with ChatGPT") }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(if (waiting && !viewModel.chatGptSigningOut) "Cancel" else "Done") } }
    )
}
