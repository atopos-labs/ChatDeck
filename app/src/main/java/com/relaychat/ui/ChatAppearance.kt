package com.relaychat.ui

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.Build
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.rememberSliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.relaychat.AppearanceMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

private const val MAX_FONT_BYTES = 20L * 1024 * 1024
private const val FONT_FILE_PREFIX = "chat_font_"
private const val MIN_CHAT_TEXT_SIZE_SP = 14
private const val MAX_CHAT_TEXT_SIZE_SP = 26
private const val CHAT_TEXT_SIZE_PREFERENCE = "chatTextSizeSp"

internal fun legacyChatTextSize(scale: Float): Int = if (scale.isFinite()) {
    // Preserve the old reply size when consolidating the separate text scales.
    (17f * scale).coerceIn(MIN_CHAT_TEXT_SIZE_SP.toFloat(), MAX_CHAT_TEXT_SIZE_SP.toFloat()).roundToInt()
} else DEFAULT_CHAT_TEXT_SIZE_SP

private fun SharedPreferences.readChatTextSize(): Int {
    if (contains(CHAT_TEXT_SIZE_PREFERENCE)) {
        return getInt(CHAT_TEXT_SIZE_PREFERENCE, DEFAULT_CHAT_TEXT_SIZE_SP)
            .coerceIn(MIN_CHAT_TEXT_SIZE_SP, MAX_CHAT_TEXT_SIZE_SP)
    }
    val legacy = if (contains("chatTextScale")) getFloat("chatTextScale", 0.6f)
    else getFloat("textScale", 1f).takeUnless { it == 1f }
    return legacy?.let(::legacyChatTextSize) ?: DEFAULT_CHAT_TEXT_SIZE_SP
}

data class ChatAppearance(
    val textSizeSp: Int = DEFAULT_CHAT_TEXT_SIZE_SP,
    val font: ChatFont = ChatFont.SYSTEM,
    val fontPath: String = "",
    val keepPromptVisible: Boolean = false,
    val theme: AppearanceMode? = null,
    val wallpaperColors: Boolean = false,
    val trueBlack: Boolean = false
)

enum class ChatFont { SYSTEM, SERIF, MONOSPACE, IMPORTED }

class ChatAppearanceState internal constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("chat_appearance", Context.MODE_PRIVATE)
    var value by mutableStateOf(
        ChatAppearance(
            textSizeSp = prefs.readChatTextSize(),
            font = ChatFont.entries.firstOrNull { it.name == prefs.getString("font", null) } ?: ChatFont.SYSTEM,
            fontPath = prefs.getString("fontPath", "").orEmpty(),
            keepPromptVisible = prefs.getBoolean("keepPromptVisible", false),
            wallpaperColors = prefs.getBoolean("wallpaperColors", false),
            trueBlack = prefs.getBoolean("trueBlack", false),
            theme = AppearanceMode.entries.firstOrNull { it.name == prefs.getString("theme", null) }
        )
    )
        private set

    suspend fun save(appearance: ChatAppearance, importUri: Uri?) = withContext(NonCancellable) {
        val previous = value
        val saved = withContext(Dispatchers.IO) {
            val imported = importUri?.let(::copyFont)
            val next = if (imported == null) appearance else appearance.copy(fontPath = imported.path)
            try {
                val editor = prefs.edit()
                editor.putInt(CHAT_TEXT_SIZE_PREFERENCE, next.textSizeSp)
                    .putString("font", next.font.name)
                    .putString("fontPath", next.fontPath)
                    .putBoolean("keepPromptVisible", next.keepPromptVisible)
                    .putString("theme", next.theme?.name)
                    .putBoolean("wallpaperColors", next.wallpaperColors)
                    .putBoolean("trueBlack", next.trueBlack)
                if (!editor.commit()) throw IOException("Could not save appearance settings.")
            } catch (failure: Exception) {
                imported?.delete()
                throw failure
            }
            if (imported != null) {
                val oldFont = File(previous.fontPath)
                if (oldFont.parentFile == context.filesDir && oldFont.name.startsWith(FONT_FILE_PREFIX)) oldFont.delete()
            }
            next
        }
        value = saved
    }

    internal suspend fun previewFont(uri: Uri): FontFamily = withContext(Dispatchers.IO) {
        val font = copyFont(uri, context.cacheDir)
        try {
            FontFamily(Typeface.createFromFile(font))
        } finally {
            font.delete()
        }
    }

    private fun copyFont(uri: Uri, directory: File = context.filesDir): File {
        val font = File.createTempFile(FONT_FILE_PREFIX, ".ttf", directory)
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
            requireNotNull(Typeface.Builder(font).build()) { "The selected file is not a readable font." }
            keep = true
            return font
        } finally {
            if (!keep) font.delete()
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
internal fun ChatAppearanceSettings(state: ChatAppearanceState, theme: AppearanceMode, onBack: () -> Unit) {
    val saved = state.value.copy(theme = theme)
    val scope = rememberCoroutineScope()
    var selectedTheme by rememberSaveable(theme) { mutableStateOf(theme) }
    var wallpaperColors by rememberSaveable { mutableStateOf(saved.wallpaperColors) }
    var trueBlack by rememberSaveable { mutableStateOf(saved.trueBlack) }
    val sizeSlider = rememberSliderState(
        value = saved.textSizeSp.toFloat(),
        trackRange = MIN_CHAT_TEXT_SIZE_SP.toFloat()..MAX_CHAT_TEXT_SIZE_SP.toFloat(),
        steps = MAX_CHAT_TEXT_SIZE_SP - MIN_CHAT_TEXT_SIZE_SP - 1
    )
    val textSizeSp = sizeSlider.value.roundToInt()
    var fontChoice by rememberSaveable { mutableStateOf(saved.font) }
    var keepPrompt by rememberSaveable { mutableStateOf(saved.keepPromptVisible) }
    var pendingFont by rememberSaveable { mutableStateOf<Uri?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !saving) {
            pendingFont = uri
            fontChoice = ChatFont.IMPORTED
            error = null
        }
    }
    val draft = saved.copy(
        textSizeSp = textSizeSp, font = fontChoice, keepPromptVisible = keepPrompt, theme = selectedTheme,
        wallpaperColors = wallpaperColors, trueBlack = trueBlack
    )
    val importUri = pendingFont.takeIf { fontChoice == ChatFont.IMPORTED }
    SettingsForm("Appearance", onBack, changed = draft != saved || importUri != null, saving = saving, onSave = {
        saving = true
        error = null
        scope.launch {
            try {
                state.save(draft, importUri)
                ensureActive()
                onBack()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = if (importUri == null) "Could not save appearance settings."
                else "Could not apply the font. Select a valid font file under 20 MB and try again."
            } finally {
                saving = false
            }
        }
    }) {
        ThemeChoices(selectedTheme, enabled = !saving) { selectedTheme = it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ToggleSetting("Use system wallpaper colors", wallpaperColors, enabled = !saving) { wallpaperColors = it }
        }
        ToggleSetting("True black background in dark mode", trueBlack, enabled = !saving && selectedTheme != AppearanceMode.LIGHT) {
            trueBlack = it
        }
        SettingsSectionTitle("Chat text size")
        Slider(
            state = sizeSlider, onValueChange = { sizeSlider.value = it },
            modifier = Modifier.semantics {
                contentDescription = "Chat text size"
                stateDescription = "$textSizeSp sp"
            },
            enabled = !saving
        )
        val savedPreviewFont = remember(draft.font, draft.fontPath) { draft.fontFamily() }
        val importedPreview by produceState<Result<FontFamily>?>(null, importUri) {
            value = null
            if (importUri != null) {
                value = try {
                    Result.success(state.previewFont(importUri))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Result.failure(failure)
                }
            }
        }
        val previewDark = when (selectedTheme) {
            AppearanceMode.LIGHT -> false
            AppearanceMode.DARK -> true
            AppearanceMode.SYSTEM -> isSystemInDarkTheme()
        }
        SettingsSectionTitle("Preview · $textSizeSp sp")
        RelayTheme(previewDark, wallpaperColors = wallpaperColors, trueBlack = trueBlack) {
            val colors = MaterialTheme.colorScheme
            val sampleStyle = chatContentStyle(textSizeSp, importedPreview?.getOrNull() ?: savedPreviewFont)
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = colors.background,
                border = BorderStroke(1.dp, colors.outlineVariant)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(Modifier.align(Alignment.End), shape = RoundedCornerShape(10.dp), color = colors.primaryContainer) {
                        Text("Should I pack a rain jacket?", Modifier.padding(8.dp), style = sampleStyle)
                    }
                    Text("Yes. The forecast calls for afternoon showers.", style = sampleStyle)
                }
            }
        }
        if (importUri != null && importedPreview?.isFailure == true) {
            SettingsStatus("This font couldn’t be previewed. Choose a valid font file under 20 MB.", isError = true)
        }
        SettingsSectionTitle("Chat font")
        Column(Modifier.selectableGroup()) {
            for (font in ChatFont.entries) {
                if (font == ChatFont.IMPORTED && saved.fontPath.isEmpty() && pendingFont == null) continue
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(fontChoice == font, enabled = !saving, role = Role.RadioButton) {
                        fontChoice = font
                    }.padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = fontChoice == font, onClick = null, enabled = !saving)
                    Text(when (font) {
                        ChatFont.SYSTEM -> "System default"
                        ChatFont.SERIF -> "Serif"
                        ChatFont.MONOSPACE -> "Monospace"
                        ChatFont.IMPORTED -> "Imported font"
                    })
                }
            }
        }
        TextButton(enabled = !saving, onClick = { picker.launch(arrayOf("font/*", "application/octet-stream")) }) { Text("Import font") }
        HorizontalDivider()
        ToggleSetting("Keep the prompt at the top after sending", keepPrompt, enabled = !saving) { keepPrompt = it }
        error?.let { SettingsStatus(it, isError = true) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThemeChoices(selected: AppearanceMode, enabled: Boolean, onSelect: (AppearanceMode) -> Unit) {
    SettingsSectionTitle("Theme")
    FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        for (option in AppearanceMode.entries) {
            val label = option.name.lowercase().replaceFirstChar { it.uppercase() }
            Row(
                Modifier.heightIn(min = 48.dp).selectable(option == selected, enabled = enabled, role = Role.RadioButton) { onSelect(option) }
                    .padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = option == selected, onClick = null, enabled = enabled)
                Text(label)
            }
        }
    }
}
