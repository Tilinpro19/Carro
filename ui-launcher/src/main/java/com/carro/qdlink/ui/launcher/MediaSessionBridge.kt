package com.carro.qdlink.ui.launcher

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import android.service.notification.NotificationListenerService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Servicio requerido por Android para que [MediaSessionManager.getActiveSessions]
 * pueda leer carátula, título y controles de Spotify, YouTube Music, etc.
 */
class MediaNotificationListenerService : NotificationListenerService()

data class NowPlayingState(
    val permissionGranted: Boolean = false,
    val appPackage: String? = null,
    val title: String = "Sin reproducción",
    val artist: String = "Abre Spotify o YouTube Music",
    val albumArt: Bitmap? = null,
    val isPlaying: Boolean = false,
)

/**
 * Observa las sesiones multimedia activas del teléfono y expone controles de transporte.
 */
class ActiveMediaController(private val context: Context) {

    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val listenerComponent = ComponentName(context, MediaNotificationListenerService::class.java)

    private val _nowPlaying = MutableStateFlow(NowPlayingState())
    val nowPlaying: StateFlow<NowPlayingState> = _nowPlaying.asStateFlow()

    private var activeController: MediaController? = null
    private var started = false

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = updateFrom(activeController)
        override fun onPlaybackStateChanged(state: PlaybackState?) = updateFrom(activeController)
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        bindController(list?.firstOrNull { it.packageName != context.packageName })
    }

    fun hasNotificationAccess(): Boolean {
        val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            ?: return false
        return enabled.contains(listenerComponent.flattenToString()) ||
            enabled.contains(listenerComponent.flattenToShortString())
    }

    fun start() {
        if (started) return
        if (!hasNotificationAccess()) {
            _nowPlaying.value = NowPlayingState(permissionGranted = false)
            return
        }
        started = true
        runCatching {
            manager.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent)
            val list = manager.getActiveSessions(listenerComponent)
            bindController(list.firstOrNull { it.packageName != context.packageName })
        }.onFailure {
            started = false
            _nowPlaying.value = NowPlayingState(permissionGranted = false)
        }
    }

    fun stop() {
        if (started) {
            runCatching { manager.removeOnActiveSessionsChangedListener(sessionsListener) }
            started = false
        }
        activeController?.unregisterCallback(controllerCallback)
        activeController = null
    }

    fun playPause() {
        val c = activeController ?: return
        val playing = c.playbackState?.state == PlaybackState.STATE_PLAYING
        if (playing) c.transportControls.pause() else c.transportControls.play()
    }

    fun next() { activeController?.transportControls?.skipToNext() }

    fun previous() { activeController?.transportControls?.skipToPrevious() }

    private fun bindController(controller: MediaController?) {
        activeController?.unregisterCallback(controllerCallback)
        activeController = controller
        controller?.registerCallback(controllerCallback)
        updateFrom(controller)
    }

    private fun updateFrom(c: MediaController?) {
        if (c == null) {
            _nowPlaying.value = NowPlayingState(permissionGranted = true)
            return
        }
        val meta = c.metadata
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: "Reproduciendo"
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: c.packageName
        val art = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val playing = c.playbackState?.state == PlaybackState.STATE_PLAYING
        _nowPlaying.value = NowPlayingState(
            permissionGranted = true,
            appPackage = c.packageName,
            title = title,
            artist = artist,
            albumArt = art,
            isPlaying = playing,
        )
    }
}
