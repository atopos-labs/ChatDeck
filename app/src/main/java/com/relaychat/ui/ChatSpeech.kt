package com.relaychat.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale
import java.util.UUID

internal data class SpeechPreferences(val autoRead: Boolean, val rate: Float, val voice: String)

/** Own once at the app level so playback and preferences survive screen navigation. */
class ChatSpeechController(private val context: Context) {
    private val preferences = context.getSharedPreferences("speech", Context.MODE_PRIVATE)
    internal var settings by mutableStateOf(
        SpeechPreferences(
            preferences.getBoolean("auto_read", false),
            preferences.getFloat("rate", 1f).coerceIn(0.5f, 2f),
            preferences.getString("voice", "").orEmpty()
        )
    )
        private set
    val autoRead: Boolean get() = settings.autoRead
    internal val previewing: Boolean get() = speakingMessageId == PREVIEW_ID
    var voices by mutableStateOf<List<Pair<String, String>>>(emptyList()); private set
    var error by mutableStateOf<String?>(null); private set
    var speakingMessageId by mutableStateOf<String?>(null); private set
    private var engine: TextToSpeech? = null
    private var onPlaybackFinished: ((Boolean) -> Unit)? = null
    internal var ready by mutableStateOf(false); private set
    internal var initializationError by mutableStateOf<String?>(null); private set
    private var initializationAttempt = 0
    private var utteranceId: String? = null
    private var disposed = false

    init { retryInitialization() }

    internal fun retryInitialization() {
        if (disposed) return
        val attempt = ++initializationAttempt
        stop()
        engine?.shutdown()
        engine = null
        ready = false
        voices = emptyList()
        error = null
        initializationError = null
        try {
            engine = TextToSpeech(context.applicationContext) { status ->
                // Defer until the constructor has assigned the engine.
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (!disposed && attempt == initializationAttempt) initialize(status)
                }
            }
        } catch (_: RuntimeException) {
            initializationError = SPEECH_UNAVAILABLE
        }
    }

    private fun initialize(status: Int) {
        val tts = engine ?: return
        if (status != TextToSpeech.SUCCESS) {
            initializationError = SPEECH_UNAVAILABLE
            return
        }
        ready = true
        voices = tts.voices.orEmpty().filter { !it.isNetworkConnectionRequired }
            .sortedBy { it.name }.map { it.name to "${it.locale.displayName} (${it.name})" }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) { finish(id, false) }
            @Deprecated("Deprecated in Android") override fun onError(id: String?) { finish(id, true) }
            override fun onError(id: String?, errorCode: Int) { finish(id, true) }
        })
    }

    private fun finish(id: String?, failed: Boolean) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (!disposed && utteranceId != null && (id == utteranceId || (failed && id?.startsWith(utteranceId + ":") == true))) {
                speakingMessageId = null
                utteranceId = null
                if (failed) {
                    engine?.stop()
                    error = "Could not read this reply aloud."
                }
                finishPlayback(!failed)
            }
        }
    }

    internal suspend fun save(next: SpeechPreferences) = withContext(NonCancellable) {
        withContext(Dispatchers.IO) {
            val editor = preferences.edit()
            editor.putBoolean("auto_read", next.autoRead).putFloat("rate", next.rate)
                .putString("voice", next.voice)
            if (!editor.commit()) throw IOException("Could not save speech settings.")
        }
        settings = next
    }
    fun clearError() { error = null }
    private fun finishPlayback(completed: Boolean) {
        val callback = onPlaybackFinished
        onPlaybackFinished = null
        callback?.invoke(completed)
    }

    fun stop() {
        utteranceId = null
        speakingMessageId = null
        engine?.stop()
        finishPlayback(false)
    }
    fun dispose() { disposed = true; stop(); engine?.shutdown(); engine = null }

    fun speak(messageId: String, text: String) = play(messageId, text, settings)

    internal fun speakTurn(messageId: String, text: String, onFinished: (Boolean) -> Unit) =
        play(messageId, text, settings, onFinished)

    internal fun preview(draft: SpeechPreferences) =
        play(PREVIEW_ID, "This is a sample of your selected voice and reading speed.", draft)

    internal fun stopPreview() {
        if (previewing) stop()
    }

    private fun play(
        messageId: String, text: String, preferences: SpeechPreferences, onFinished: ((Boolean) -> Unit)? = null
    ) {
        if (!ready) {
            error = initializationError ?: "Text-to-speech is still starting. Try again in a moment."
            onFinished?.invoke(false)
            return
        }
        val tts = engine
        if (tts == null || text.isBlank()) {
            onFinished?.invoke(false)
            return
        }
        stop()
        onPlaybackFinished = onFinished
        error = null
        // A removed voice falls back to the engine default rather than silently failing.
        if (preferences.voice.isNotEmpty()) {
            val voice = tts.voices?.firstOrNull { it.name == preferences.voice && !it.isNetworkConnectionRequired }
            if (voice != null) tts.voice = voice else { error = "Selected voice is unavailable; using the default voice."; tts.language = Locale.getDefault() }
        } else tts.language = Locale.getDefault()
        tts.setSpeechRate(preferences.rate)
        val max = (TextToSpeech.getMaxSpeechInputLength() - 1).coerceAtLeast(1)
        val chunks = text.chunked(max)
        val lastId = UUID.randomUUID().toString()
        utteranceId = lastId
        speakingMessageId = messageId
        chunks.forEachIndexed { index, chunk ->
            val id = if (index == chunks.lastIndex) lastId else lastId + ":" + index
            if (tts.speak(chunk, if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id) == TextToSpeech.ERROR) {
                stop(); error = "Could not read this reply aloud."; return
            }
        }
    }

    private companion object {
        const val PREVIEW_ID = "speech-preview"
        const val SPEECH_UNAVAILABLE = "Could not start text-to-speech. Check your device’s speech engine and try again."
    }
}

@Composable
fun rememberChatSpeechController(): ChatSpeechController {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val controller = remember(context.applicationContext) { ChatSpeechController(context.applicationContext) }
    DisposableEffect(owner, controller) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) controller.stop() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); controller.dispose() }
    }
    return controller
}

/** System recognizer handles microphone permission. Results are inserted into the current draft. */
@Composable
fun DictationButton(draft: String, onDraft: (String) -> Unit, enabled: Boolean = true) {
    val context = LocalContext.current
    val currentDraft by rememberUpdatedState(draft)
    val currentOnDraft by rememberUpdatedState(onDraft)
    var error by remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val words = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty().trim()
            if (words.isNotEmpty()) currentOnDraft(currentDraft + (if (currentDraft.isNotEmpty() && !currentDraft.last().isWhitespace()) " " else "") + words)
        }
    }
    GlyphButton(
        GlyphShape.MICROPHONE, "Dictate", enabled = enabled,
        onClick = {
            try {
                launcher.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak your message")
                })
            } catch (_: ActivityNotFoundException) {
                error = "Speech recognition is unavailable on this device."
            } catch (_: SecurityException) {
                error = "Speech recognition could not be started."
            }
        }
    )
    if (error != null) AlertDialog(onDismissRequest = { error = null }, confirmButton = { TextButton(onClick = { error = null }) { Text("OK") } }, text = { Text(error.orEmpty()) })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpeechSettings(controller: ChatSpeechController, onBack: () -> Unit) {
    val context = LocalContext.current
    val saved = controller.settings
    val scope = rememberCoroutineScope()
    var autoRead by rememberSaveable { mutableStateOf(saved.autoRead) }
    val rateSlider = rememberSliderState(value = saved.rate, trackRange = 0.5f..2f)
    val rate = rateSlider.value
    var voice by rememberSaveable { mutableStateOf(saved.voice) }
    var expanded by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf(false) }
    var systemSettingsError by remember { mutableStateOf(false) }
    val draft = SpeechPreferences(autoRead, rate, voice)
    DisposableEffect(controller) { onDispose(controller::stopPreview) }
    SettingsForm("Speech", onBack, changed = draft != saved, saving = saving, onSave = {
        saving = true
        saveError = false
        scope.launch {
            try {
                controller.save(draft)
                ensureActive()
                onBack()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                saveError = true
            } finally {
                saving = false
            }
        }
    }) {
        if (!controller.ready && controller.initializationError == null) {
            SettingsStatus("Starting text-to-speech…")
        }
        controller.initializationError?.let { message ->
            SettingsStatus(message, isError = true)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { systemSettingsError = false; controller.retryInitialization() }) { Text("Retry speech") }
                TextButton(onClick = {
                    systemSettingsError = !runCatching {
                        context.startActivity(Intent("com.android.settings.TTS_SETTINGS"))
                    }.isSuccess
                    if (systemSettingsError) runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
                }) { Text("Android speech settings") }
            }
            if (systemSettingsError) SettingsStatus("Open Text-to-speech output in Android Settings.", isError = true)
        }
        SettingsSectionTitle("Playback")
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .toggleable(autoRead, enabled = !saving, role = Role.Checkbox, onValueChange = { autoRead = it }),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(checked = autoRead, onCheckedChange = null, enabled = !saving)
            Text("Automatically read new replies")
        }
        val rateLabel = String.format(LocalConfiguration.current.locales[0], "%.1f×", rate)
        Text("Playback speed · $rateLabel", style = MaterialTheme.typography.bodyMedium)
        Slider(
            state = rateSlider,
            onValueChange = { rateSlider.value = it },
            modifier = Modifier.semantics {
                contentDescription = "Playback speed"
                stateDescription = rateLabel
            },
            enabled = !saving
        )
        HorizontalDivider()
        SettingsSectionTitle("Voice")
        val voices = controller.voices
        val voiceLabel = voices.firstOrNull { it.first == voice }?.second
            ?: if (voice.isEmpty()) "Default voice" else "Saved voice unavailable"
        Box {
            OutlinedButton(onClick = { expanded = true }, enabled = !saving, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(voiceLabel, Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(8.dp))
                Glyph(GlyphShape.DOWN, LocalContentColor.current, 16.dp)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                (listOf("" to "Default voice") + voices).forEach { (name, label) ->
                    DropdownMenuItem(
                        text = { Text(label) },
                        trailingIcon = if (name == voice) {
                            { Glyph(GlyphShape.CHECK, MaterialTheme.colorScheme.primary, 16.dp, "Selected") }
                        } else null,
                        onClick = { voice = name; expanded = false }
                    )
                }
            }
        }
        TextButton(onClick = {
            if (controller.previewing) controller.stopPreview() else controller.preview(draft)
        }, enabled = !saving && controller.ready) {
            ActionLabel(if (controller.previewing) GlyphShape.STOP else GlyphShape.SPEECH,
                if (controller.previewing) "Stop preview" else "Preview voice")
        }
        if (saveError) SettingsStatus("Could not save speech settings.", isError = true)
        controller.error?.let { SettingsStatus(it, isError = true) }
    }
}
