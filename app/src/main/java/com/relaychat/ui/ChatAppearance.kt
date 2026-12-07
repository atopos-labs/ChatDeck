package com.relaychat.ui

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val MAX_FONT_BYTES = 20L * 1024 * 1024
private const val FONT_FILE_PREFIX = "chat_font_"

data class ChatAppearance(
    val textScale: Float = 1f,
    val font: ChatFont = ChatFont.SYSTEM,
    val fontPath: String = "",
    val keepPromptVisible: Boolean = false
)

enum class ChatFont { SYSTEM, SERIF, MONOSPACE, IMPORTED }

class ChatAppearanceState internal constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("chat_appearance", Context.MODE_PRIVATE)
    var value by mutableStateOf(
        ChatAppearance(
            textScale = prefs.getFloat("textScale", 1f).coerceIn(0.8f, 1.5f),
            font = ChatFont.entries.firstOrNull { it.name == prefs.getString("font", null) } ?: ChatFont.SYSTEM,
            fontPath = prefs.getString("fontPath", "").orEmpty(),
            keepPromptVisible = prefs.getBoolean("keepPromptVisible", false)
        )
    )
        private set

    fun update(transform: (ChatAppearance) -> ChatAppearance) {
        value = transform(value)
        prefs.edit()
            .putFloat("textScale", value.textScale)
            .putString("font", value.font.name)
            .putString("fontPath", value.fontPath)
            .putBoolean("keepPromptVisible", value.keepPromptVisible)
            .apply()
    }

    suspend fun importFont(uri: Uri) {
        val target = withContext(Dispatchers.IO) {
            val font = File.createTempFile(FONT_FILE_PREFIX, ".ttf", context.filesDir)
            var keep = false
            try {
                requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                    font.outputStream().use { output ->
                        val buffer = ByteArray(8 * 1024)
                        var total = 0L
                        while (true) {
                            val amount = input.read(buffer)
                            if (amount < 0) break
                            total += amount
                            require(total <= MAX_FONT_BYTES)
                            output.write(buffer, 0, amount)
                        }
                    }
                }
                Typeface.createFromFile(font)
                keep = true
                font
            } finally {
                if (!keep) font.delete()
            }
        }
        val previous = File(value.fontPath)
        update { it.copy(font = ChatFont.IMPORTED, fontPath = target.path) }
        if (previous.parentFile == context.filesDir && previous.name.startsWith(FONT_FILE_PREFIX)) {
            withContext(Dispatchers.IO) { previous.delete() }
        }
    }
}

@Composable
fun rememberChatAppearance(): ChatAppearanceState {
    val context = LocalContext.current.applicationContext
    return remember(context) { ChatAppearanceState(context) }
}

internal fun ChatAppearance.fontFamily(): FontFamily = when (font) {
    ChatFont.SYSTEM -> FontFamily.Default
    ChatFont.SERIF -> FontFamily.Serif
    ChatFont.MONOSPACE -> FontFamily.Monospace
    ChatFont.IMPORTED -> runCatching { FontFamily(Font(File(fontPath))) }.getOrDefault(FontFamily.Default)
}

@Composable
fun ChatAppearanceSettings(state: ChatAppearanceState, theme: @Composable () -> Unit) {
    val appearance = state.value
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || importing) return@rememberLauncherForActivityResult
        importing = true
        error = null
        scope.launch {
            try {
                state.importFont(uri)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Could not import this font. Choose a valid font file under 20 MB."
            } finally {
                importing = false
            }
        }
    }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        theme()
        Text("Chat text size (${(appearance.textScale * 100).toInt()}%)", style = MaterialTheme.typography.titleMedium)
        Slider(value = appearance.textScale, onValueChange = { scale -> state.update { it.copy(textScale = scale) } }, valueRange = 0.8f..1.5f)
        Text("Chat font", style = MaterialTheme.typography.titleMedium)
        Column(Modifier.selectableGroup()) {
            for (font in ChatFont.entries) {
                if (font == ChatFont.IMPORTED && appearance.fontPath.isEmpty()) continue
                Row(
                    Modifier.fillMaxWidth().selectable(appearance.font == font, role = Role.RadioButton) {
                        state.update { it.copy(font = font) }
                    }.padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = appearance.font == font, onClick = null)
                    Text(font.name.lowercase().replaceFirstChar { it.uppercase() })
                }
            }
        }
        TextButton(enabled = !importing, onClick = { picker.launch(arrayOf("font/*", "application/octet-stream")) }) { Text("Import font") }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Keep the prompt at the top after sending", Modifier.weight(1f))
            Switch(appearance.keepPromptVisible, onCheckedChange = { enabled -> state.update { it.copy(keepPromptVisible = enabled) } })
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
