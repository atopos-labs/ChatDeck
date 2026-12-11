package com.relaychat.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.relaychat.CompletedReply

internal enum class VoicePhase(val label: String) {
    OFF(""), LISTENING("Listening · Sends automatically"), WAITING("Waiting for reply"), SPEAKING("Reading reply")
}

/** Keeps the system recognizer open for one utterance at a time. Playback and recording never overlap. */
internal class HandsFreeVoice(
    private val context: Context,
    private val speech: ChatSpeechController,
    private val send: (String, String?) -> Boolean
) {
    var phase by mutableStateOf(VoicePhase.OFF)
        private set
    var chatId by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var recognizer: SpeechRecognizer? = null
    val active get() = phase != VoicePhase.OFF

    fun start(chatId: String?) {
        if (active) return
        error = null
        this.chatId = chatId
        speech.stop()
        listen()
    }

    fun followNewChat(id: String) {
        if (phase == VoicePhase.WAITING && chatId == null) chatId = id
    }

    fun read(reply: CompletedReply): Boolean {
        if (phase != VoicePhase.WAITING || (chatId != null && chatId != reply.chatId)) return false
        chatId = reply.chatId
        phase = VoicePhase.SPEAKING
        speech.speakTurn(reply.messageId, reply.text) { completed ->
            if (phase == VoicePhase.SPEAKING) {
                if (completed) listen() else fail("Voice chat stopped while reading the reply.")
            }
        }
        return true
    }

    fun stop() {
        val speaking = phase == VoicePhase.SPEAKING
        phase = VoicePhase.OFF
        chatId = null
        releaseRecognizer(cancel = true)
        if (speaking) speech.stop()
    }

    fun fail(message: String) {
        stop()
        error = message
    }

    fun clearError() { error = null }

    private fun listen() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            fail("Voice recognition is unavailable on this device.")
            return
        }
        try {
            val engine = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = engine
            phase = VoicePhase.LISTENING
            engine.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit

                override fun onResults(results: Bundle?) {
                    if (recognizer !== engine || phase != VoicePhase.LISTENING) return
                    releaseRecognizer(cancel = false)
                    val words = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                    if (words.isBlank()) {
                        fail("No speech heard. Start voice chat to try again.")
                        return
                    }
                    phase = VoicePhase.WAITING
                    if (!send(words, chatId)) fail("Couldn’t send that voice message. Check the chat and try again.")
                }

                override fun onError(error: Int) {
                    if (recognizer !== engine) return
                    val message = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                            "No speech heard. Start voice chat to try again."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Allow microphone access to start voice chat."
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                            "Your speech language is unavailable. Check your Android speech language settings."
                        else -> "The speech service stopped. Try starting voice chat again."
                    }
                    fail(message)
                }
            })
            engine.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            })
        } catch (_: RuntimeException) {
            fail("Couldn’t start voice recognition. Check your microphone permission and speech service.")
        }
    }

    private fun releaseRecognizer(cancel: Boolean) {
        val engine = recognizer ?: return
        recognizer = null
        if (cancel) engine.cancel()
        engine.destroy()
    }
}
