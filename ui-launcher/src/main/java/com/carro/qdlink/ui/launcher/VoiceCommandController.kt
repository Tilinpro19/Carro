package com.carro.qdlink.ui.launcher

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

sealed interface VoiceAction {
    data class NavigateTo(val destination: String) : VoiceAction
    data class Call(val query: String) : VoiceAction
    data object MediaNext : VoiceAction
    data object MediaPrevious : VoiceAction
    data object MediaPlayPause : VoiceAction
    data class Unknown(val transcript: String) : VoiceAction
}

data class VoiceState(
    val listening: Boolean = false,
    val lastTranscript: String? = null,
    val statusText: String = "Pulsa el micrófono para hablar",
)

/**
 * Controlador de reconocimiento de voz nativo ([SpeechRecognizer]).
 * Todas las llamadas al reconocedor se ejecutan en el hilo principal como exige Android.
 */
class VoiceCommandController(
    private val context: Context,
    private val onAction: (VoiceAction) -> Unit,
    private val locale: Locale = Locale("es", "ES"),
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null

    private val _state = MutableStateFlow(VoiceState())
    val state: StateFlow<VoiceState> = _state.asStateFlow()

    fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun startListening() {
        mainHandler.post {
            if (!hasAudioPermission()) {
                _state.value = VoiceState(statusText = "Falta permiso de micrófono")
                return@post
            }
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                _state.value = VoiceState(statusText = "Reconocimiento de voz no disponible")
                return@post
            }
            val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context.applicationContext).also {
                it.setRecognitionListener(listener)
                recognizer = it
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            _state.value = VoiceState(listening = true, statusText = "Escuchando…")
            r.startListening(intent)
        }
    }

    fun stopListening() {
        mainHandler.post {
            recognizer?.stopListening()
            _state.value = _state.value.copy(listening = false)
        }
    }

    fun destroy() {
        mainHandler.post {
            runCatching { recognizer?.destroy() }
            recognizer = null
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            _state.value = _state.value.copy(listening = true, statusText = "Habla ahora…")
        }
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() {
            _state.value = _state.value.copy(listening = false, statusText = "Procesando…")
        }
        override fun onError(error: Int) {
            _state.value = VoiceState(listening = false, statusText = "Sin comando (código $error)")
        }
        override fun onResults(results: Bundle?) {
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (text.isNullOrBlank()) {
                _state.value = VoiceState(listening = false, statusText = "No se entendió")
                return
            }
            _state.value = VoiceState(listening = false, lastTranscript = text, statusText = "“$text”")
            onAction(parseCommand(text))
        }
        override fun onPartialResults(partial: Bundle?) {
            val text = partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!text.isNullOrBlank()) {
                _state.value = _state.value.copy(statusText = "“$text”")
            }
        }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    companion object {
        /** Parser simple de comandos en español / inglés (testeable en JVM). */
        fun parseCommand(raw: String): VoiceAction {
            val t = raw.trim().lowercase(Locale.ROOT)
            val navPrefixes = listOf("ir a ", "llévame a ", "llevame a ", "navegar a ", "navigate to ", "go to ")
            navPrefixes.firstOrNull { t.startsWith(it) }?.let { p ->
                val dest = raw.trim().substring(p.length).trim()
                if (dest.isNotEmpty()) return VoiceAction.NavigateTo(dest)
            }
            val callPrefixes = listOf("llamar a ", "llama a ", "call ")
            callPrefixes.firstOrNull { t.startsWith(it) }?.let { p ->
                val target = raw.trim().substring(p.length).trim()
                if (target.isNotEmpty()) return VoiceAction.Call(target)
            }
            return when {
                t.contains("siguiente") || t.contains("next") -> VoiceAction.MediaNext
                t.contains("anterior") || t.contains("previous") -> VoiceAction.MediaPrevious
                t.contains("pausa") || t.contains("reproducir") || t.contains("play") || t.contains("pause") ->
                    VoiceAction.MediaPlayPause
                else -> VoiceAction.Unknown(raw.trim())
            }
        }
    }
}
