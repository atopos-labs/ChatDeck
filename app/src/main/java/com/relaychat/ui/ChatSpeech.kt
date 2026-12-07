package com.relaychat.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.Locale
import java.util.UUID

/** Own once at the app level so playback and preferences survive screen navigation. */
class ChatSpeechController(private val context: Context) {
    private val preferences = context.getSharedPreferences("speech", Context.MODE_PRIVATE)
    var autoRead by mutableStateOf(preferences.getBoolean("auto_read", false)); private set
    var rate by mutableFloatStateOf(preferences.getFloat("rate", 1f).coerceIn(0.5f, 2f)); private set
    var voiceName by mutableStateOf(preferences.getString("voice", "") ?: ""); private set
    var voices by mutableStateOf<List<Pair<String, String>>>(emptyList()); private set
    var error by mutableStateOf<String?>(null); private set
    var speakingMessageId by mutableStateOf<String?>(null); private set
    private var engine: TextToSpeech? = null
    private var ready = false
    private var utteranceId: String? = null
    private var disposed = false

    init {
        engine = TextToSpeech(context.applicationContext) { status ->
            // The Android callback is asynchronous; defer until the constructor has assigned engine.
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (!disposed) initialize(status)
            }
        }
    }

    private fun initialize(status: Int) {
        val tts = engine ?: return
        if (status != TextToSpeech.SUCCESS) return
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
            }
        }
    }

    fun changeAutoRead(value: Boolean) { autoRead = value; preferences.edit().putBoolean("auto_read", value).apply() }
    fun changeRate(value: Float) { rate = value.coerceIn(0.5f, 2f); preferences.edit().putFloat("rate", rate).apply() }
    fun changeVoice(value: String) { voiceName = value; preferences.edit().putString("voice", value).apply() }
    fun clearError() { error = null }
    fun stop() { utteranceId = null; speakingMessageId = null; engine?.stop() }
    fun dispose() { disposed = true; stop(); engine?.shutdown(); engine = null }

    fun speak(messageId: String, text: String) {
        if (!ready) { error = "Text-to-speech is not available yet. Check your device's speech settings."; return }
        val tts = engine ?: return
        if (text.isBlank()) return
        stop()
        error = null
        // A removed voice falls back to the engine default rather than silently failing.
        if (voiceName.isNotEmpty()) {
            val voice = tts.voices?.firstOrNull { it.name == voiceName && !it.isNetworkConnectionRequired }
            if (voice != null) tts.voice = voice else { error = "Selected voice is unavailable; using the default voice."; tts.language = Locale.getDefault() }
        } else tts.language = Locale.getDefault()
        tts.setSpeechRate(rate)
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

@Composable
fun SpeechSettings(controller: ChatSpeechController) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .toggleable(controller.autoRead, role = Role.Checkbox, onValueChange = controller::changeAutoRead),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(checked = controller.autoRead, onCheckedChange = null)
            Text("Automatically read new replies")
        }
        Text("Speech rate: ${String.format(Locale.ROOT, "%.1f", controller.rate)}x")
        Slider(value = controller.rate, onValueChange = controller::changeRate, valueRange = 0.5f..2f)
        Box {
            TextButton(onClick = { expanded = true }) { Text(controller.voices.firstOrNull { it.first == controller.voiceName }?.second ?: "Default voice") }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(text = { Text("Default voice") }, onClick = { controller.changeVoice(""); expanded = false })
                controller.voices.forEach { (name, label) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { controller.changeVoice(name); expanded = false })
                }
            }
        }
        controller.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
