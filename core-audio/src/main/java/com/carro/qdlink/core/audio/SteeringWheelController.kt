package com.carro.qdlink.core.audio

import android.content.Context
import android.content.Intent
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.view.KeyEvent

/** Acciones que pueden disparar los mandos del volante. */
enum class WheelCommand { PLAY_PAUSE, NEXT, PREVIOUS, VOICE }

/**
 * Recibe los botones del volante que el auto envía por AVRCP (Bluetooth).
 *
 * Cómo enruta Android los botones multimedia: van a la MediaSession que reprodujo audio más
 * recientemente. Por eso, mientras Spotify/YouTube Music suenan, los botones les llegan
 * DIRECTAMENTE a ellos (no hace falta interceptar nada para cambiar de canción).
 * Esta sesión sirve para:
 *  - Recibirlos cuando ningún reproductor está activo, y reenviarlos al reproductor elegido.
 *  - Detectar pulsación larga de PLAY/PAUSE o la tecla de voz → asistente de voz del launcher.
 */
class SteeringWheelController(
    context: Context,
    private val onCommand: (WheelCommand) -> Unit,
    private val longPressMs: Long = 800,
) {
    private val session = MediaSession(context, "QDLinkWheel")
    private var playDownAt = 0L

    private val callback = object : MediaSession.Callback() {
        override fun onMediaButtonEvent(intent: Intent): Boolean {
            val ev: KeyEvent = (if (Build.VERSION.SDK_INT >= 33)
                intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT))
                ?: return super.onMediaButtonEvent(intent)
            return handleKey(ev)
        }

        override fun onPlay() = onCommand(WheelCommand.PLAY_PAUSE)
        override fun onPause() = onCommand(WheelCommand.PLAY_PAUSE)
        override fun onSkipToNext() = onCommand(WheelCommand.NEXT)
        override fun onSkipToPrevious() = onCommand(WheelCommand.PREVIOUS)
    }

    /** Lógica pura de teclas (expuesta para poder reutilizarla desde otras fuentes de KeyEvent). */
    fun handleKey(ev: KeyEvent): Boolean {
        val code = ev.keyCode
        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (ev.action == KeyEvent.ACTION_DOWN && ev.repeatCount == 0) playDownAt = ev.eventTime
                if (ev.action == KeyEvent.ACTION_UP) {
                    val held = ev.eventTime - playDownAt
                    onCommand(if (held >= longPressMs) WheelCommand.VOICE else WheelCommand.PLAY_PAUSE)
                }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_NEXT -> { if (ev.action == KeyEvent.ACTION_UP) onCommand(WheelCommand.NEXT); return true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { if (ev.action == KeyEvent.ACTION_UP) onCommand(WheelCommand.PREVIOUS); return true }
            KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_SEARCH -> {
                if (ev.action == KeyEvent.ACTION_UP) onCommand(WheelCommand.VOICE); return true
            }
        }
        return false
    }

    fun start() {
        session.setCallback(callback)
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
                )
                .setState(PlaybackState.STATE_PAUSED, 0, 1f)
                .build()
        )
        session.isActive = true
    }

    fun stop() {
        session.isActive = false
        session.release()
    }
}
