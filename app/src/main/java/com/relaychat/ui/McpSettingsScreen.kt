package com.relaychat.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.relaychat.ChatViewModel
import com.relaychat.data.MAX_MCP_SERVERS
import com.relaychat.data.McpServer
import com.relaychat.data.McpTransport
import com.relaychat.network.ChatFailure
import com.relaychat.network.McpApproval
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.UUID

@Composable
internal fun McpSettingsScreen(viewModel: ChatViewModel, onBack: () -> Unit) {
    val servers = viewModel.mcpServers
    val saving = viewModel.mcpSaving
    var editor by remember { mutableStateOf<McpServer?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val edited = editor
    if (edited != null) {
        McpServerEditor(viewModel, edited, existing = servers.orEmpty().any { it.id == edited.id }) { editor = null }
        return
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        PageHeader("MCP servers", onBack) {
            TextButton(onClick = {
                error = null
                editor = McpServer(UUID.randomUUID().toString(), "", "", McpTransport.HTTP, "", true)
            }, enabled = !saving && servers != null && servers.size < MAX_MCP_SERVERS) { Text("Add server") }
        }
        Column(
            Modifier.widthIn(max = 640.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Connect tools from another app or service. Choose Use MCP tools in the chat’s + menu for a message and approve each call.",
                style = MaterialTheme.typography.bodyMedium)
            Text("Requires a Chat Completions model with function calling. Server details and tokens stay encrypted on this device.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            when {
                servers == null -> SettingsStatus("Android couldn’t unlock your MCP settings.", isError = true)
                servers.isEmpty() -> SettingsStatus("No servers added")
                else -> for (server in servers) {
                    HorizontalDivider()
                    ListItem(
                        headlineContent = { Text(server.name) },
                        supportingContent = { Text("${server.url.toHttpUrl().host} · ${server.transport.label}") },
                        leadingContent = {
                            TextButton(onClick = { error = null; editor = server }, enabled = !saving) { Text("Edit") }
                        },
                        trailingContent = {
                            Switch(
                                checked = server.enabled,
                                onCheckedChange = { checked ->
                                    viewModel.saveMcpServer(server.id, server.withEnabled(checked)) { error = it }
                                },
                                enabled = !saving,
                                modifier = Modifier.semantics { contentDescription = "Enable ${server.name}" }
                            )
                        }
                    )
                }
            }
            error?.let { SettingsStatus(it, isError = true) }
        }
    }
}

@Composable
private fun McpServerEditor(viewModel: ChatViewModel, server: McpServer, existing: Boolean, close: () -> Unit) {
    var name by remember { mutableStateOf(server.name) }
    var url by remember { mutableStateOf(server.url) }
    var token by remember { mutableStateOf(server.token) }
    var transport by remember { mutableStateOf(server.transport) }
    var tested by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var testJob by remember { mutableStateOf<Job?>(null) }
    var removing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val saving = viewModel.mcpSaving
    val available = !testing && !saving
    val changed = !existing || name != server.name || url != server.url || token != server.token || transport != server.transport
    fun changedInput() {
        tested = null
        error = null
    }
    fun editedServer() = McpServer(server.id, name, url, transport, token, server.enabled)
    fun finish(message: String?) {
        error = message
        if (message == null) close()
    }
    SettingsForm(if (existing) "Edit MCP server" else "Add MCP server", close, changed, saving || testing, onSave = {
        viewModel.saveMcpServer(server.id, editedServer(), ::finish)
    }) {
        OutlinedTextField(name, { name = it.take(80); changedInput() }, Modifier.fillMaxWidth(),
            label = { Text("Name") }, singleLine = true, enabled = available)
        OutlinedTextField(url, { url = it.take(2_048); changedInput() }, Modifier.fillMaxWidth(),
            label = { Text("HTTPS endpoint") }, singleLine = true, enabled = available,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        OutlinedTextField(token, { token = it.take(8_192); changedInput() }, Modifier.fillMaxWidth(),
            label = { Text("Bearer token (optional)") }, singleLine = true, enabled = available,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = PasswordVisualTransformation())
        SettingsSectionTitle("Transport")
        Column(Modifier.selectableGroup()) {
            for (choice in McpTransport.entries) {
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).selectable(
                    selected = choice == transport, enabled = available, role = Role.RadioButton,
                    onClick = { transport = choice; changedInput() }
                ), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = choice == transport, onClick = null, enabled = available)
                    Text(choice.label, Modifier.padding(start = 12.dp))
                }
            }
        }
        Button(onClick = {
            changedInput()
            testing = true
            testJob = scope.launch {
                try {
                    tested = viewModel.testMcpServer(editedServer())
                } catch (failure: IllegalArgumentException) {
                    error = failure.message
                } catch (failure: ChatFailure) {
                    error = failure.message
                } finally {
                    testing = false
                }
            }
        }, enabled = available) { Text(if (testing) "Testing…" else "Test connection") }
        if (testing) TextButton(onClick = { testJob?.cancel() }) { Text("Cancel test") }
        tested?.let { count -> SettingsStatus(if (count == 1) "Connected · 1 tool found" else "Connected · $count tools found") }
        error?.let { SettingsStatus(it, isError = true) }
        if (existing) TextButton(onClick = { removing = true }, enabled = available) { Text("Remove server") }
    }
    if (removing) AlertDialog(
        onDismissRequest = { removing = false },
        title = { Text("Remove ${server.name}?") },
        text = { Text("This removes the saved endpoint and token from this device.") },
        confirmButton = {
            TextButton(onClick = {
                removing = false
                viewModel.saveMcpServer(server.id, null, ::finish)
            }) { Text("Remove") }
        },
        dismissButton = { TextButton(onClick = { removing = false }) { Text("Cancel") } }
    )
}

@Composable
internal fun McpApprovalDialog(request: McpApproval, answer: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { answer(false) },
        title = { Text("Run ${request.tool}?") },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${request.server}\n${request.destination}")
                Text("ChatDeck will send these arguments to the server and include the result in its next request to ${request.provider}.")
                Text(request.arguments, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { Button(onClick = { answer(true) }) { Text("Run once") } },
        dismissButton = { TextButton(onClick = { answer(false) }) { Text("Decline") } }
    )
}
