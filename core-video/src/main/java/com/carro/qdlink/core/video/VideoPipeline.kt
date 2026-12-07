package com.carro.qdlink.core.video

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Display
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import java.util.concurrent.atomic.AtomicLong

/**
 * VirtualDisplay + encoder H.264 + cola de salida con control de congestión.
 *
 * Si el consumidor (USB) no da abasto, se descartan frames y se espera al siguiente IDR
 * (pidiéndolo explícitamente) para que la radio nunca reciba P-frames huérfanos.
 */
class VideoPipeline(
    private val context: Context,
    private val onError: (Throwable) -> Unit = {},
    queueCapacity: Int = 6,
) {
    private val thread = HandlerThread("qdlink-encoder").apply { start() }
    private val handler = Handler(thread.looper)

    private val _frames = Channel<EncodedFrame>(queueCapacity)
    /** Frames listos para enviar. Consumir desde una sola coroutine. */
    val frames: ReceiveChannel<EncodedFrame> get() = _frames

    private var encoder: H264SurfaceEncoder? = null
    private var projection: ProjectionDisplay? = null
    @Volatile private var waitingForKey = true
    @Volatile private var paused = false

    val dropped = AtomicLong()
    val produced = AtomicLong()

    val config: VideoConfig? get() = encoder?.config
    val display: Display? get() = projection?.display

    @Synchronized
    fun start(config: VideoConfig): Display {
        check(encoder == null) { "pipeline already started" }
        val enc = newEncoder(config)
        projection = ProjectionDisplay(context, config.width, config.height, config.densityDpi, enc.inputSurface)
        encoder = enc
        Log.i(TAG, "started $config on display ${projection!!.displayId}")
        return projection!!.display
    }

    /**
     * Aplica una configuración nueva. Si sólo cambia el bitrate se hace en caliente; si cambian
     * resolución o FPS se crea un encoder nuevo y se le reasigna la Surface al display (sin
     * destruir la Presentation).
     */
    @Synchronized
    fun reconfigure(newConfig: VideoConfig) {
        val old = encoder ?: return
        val p = projection ?: return
        if (old.config == newConfig) return
        if (old.config.copy(bitrateBps = newConfig.bitrateBps) == newConfig) {
            old.setBitrate(newConfig.bitrateBps)
            Log.i(TAG, "bitrate → ${newConfig.bitrateBps}")
            return
        }
        val enc = newEncoder(newConfig)
        if (old.config.width != newConfig.width || old.config.height != newConfig.height ||
            old.config.densityDpi != newConfig.densityDpi
        ) {
            p.resize(newConfig.width, newConfig.height, newConfig.densityDpi)
        }
        if (!paused) p.setSurface(enc.inputSurface)
        encoder = enc
        old.release()
        waitingForKey = true
        Log.i(TAG, "reconfigured → $newConfig")
    }

    /** Detiene el render (la radio muestra otra cosa, p. ej. cámara de retroceso). */
    @Synchronized
    fun pause() {
        paused = true
        projection?.setSurface(null)
    }

    @Synchronized
    fun resume() {
        paused = false
        val enc = encoder ?: return
        projection?.setSurface(enc.inputSurface)
        waitingForKey = true
        enc.requestKeyFrame()
    }

    fun requestKeyFrame() {
        waitingForKey = true
        encoder?.requestKeyFrame()
    }

    @Synchronized
    fun stop() {
        // Orden: desconectar display → liberar encoder → liberar display → hilo.
        projection?.setSurface(null)
        encoder?.release()
        encoder = null
        projection?.release()
        projection = null
        _frames.close()
        thread.quitSafely()
        Log.i(TAG, "stopped (produced=${produced.get()} dropped=${dropped.get()})")
    }

    private fun newEncoder(config: VideoConfig): H264SurfaceEncoder =
        H264SurfaceEncoder(config, handler, ::onEncoded, onError).also { it.start() }

    private fun onEncoded(f: EncodedFrame) {
        produced.incrementAndGet()
        if (waitingForKey) {
            if (!f.keyFrame) { dropped.incrementAndGet(); return }
            waitingForKey = false
        }
        if (_frames.trySend(f).isFailure) {
            dropped.incrementAndGet()
            waitingForKey = true
            encoder?.requestKeyFrame()
        }
    }

    private companion object { const val TAG = "VideoPipeline" }
}
