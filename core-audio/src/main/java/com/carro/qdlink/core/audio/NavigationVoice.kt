package com.carro.qdlink.core.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID

/**
 * Indicaciones de navegación por voz que ATENÚAN (ducking) la música en lugar de cortarla.
 *
 * Inicializa [TextToSpeech] de forma diferida (lazy) sólo al primer [speak], evitando cargar
 * el motor de síntesis en RAM cuando no se usan indicaciones habladas.
 */
class NavigationVoice(
    private val context: Context,
    private val locale: Locale = Locale("es"),
) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attrs)
        .setWillPauseWhenDucked(false)
        .setOnAudioFocusChangeListener { }
        .build()

    @Volatile private var ready = false
    private var pending = 0
    private var queuedText: String? = null
    private var tts: TextToSpeech? = null

    private fun ensureTts() {
        if (tts != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            val engine = tts ?: return@TextToSpeech
            if (ready) {
                engine.language = locale
                engine.setAudioAttributes(attrs)
                val next = synchronized(this) { queuedText.also { queuedText = null } }
                if (next != null) enqueueSpeech(engine, next)
            }
        }.apply {
            setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit
                override fun onDone(id: String?) = finished()
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) = finished()
            })
        }
    }

    fun speak(text: String): Boolean {
        ensureTts()
        val engine = tts ?: return false
        if (!ready) {
            synchronized(this) { queuedText = text }
            return true
        }
        return enqueueSpeech(engine, text)
    }

    private fun enqueueSpeech(engine: TextToSpeech, text: String): Boolean {
        val granted = audioManager.requestAudioFocus(focusRequest)
        if (granted == AudioManager.AUDIOFOCUS_REQUEST_FAILED) return false
        synchronized(this) { pending++ }
        engine.speak(text, TextToSpeech.QUEUE_ADD, Bundle(), UUID.randomUUID().toString())
        return true
    }

    private fun finished() {
        val release = synchronized(this) { pending = (pending - 1).coerceAtLeast(0); pending == 0 }
        if (release) audioManager.abandonAudioFocusRequest(focusRequest)
    }

    fun shutdown() {
        runCatching { tts?.stop(); tts?.shutdown() }
        tts = null
        ready = false
        audioManager.abandonAudioFocusRequest(focusRequest)
    }
}
