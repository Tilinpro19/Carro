package com.carro.qdlink.core.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer

/**
 * Callback opcional zero-copy: recibe el [ByteBuffer] directo de [MediaCodec] antes de liberarlo.
 * Si devuelve `true`, el frame ya fue enviado (p. ej. vía Rust `writev`) y se evita copiarlo a un [ByteArray].
 */
typealias DirectFrameConsumer = (
    buffer: ByteBuffer,
    offset: Int,
    length: Int,
    csdPrefix: ByteArray?,
    ptsUs: Long,
    keyFrame: Boolean,
) -> Boolean

/**
 * Encoder H.264 por hardware alimentado por Surface (zero-copy desde el VirtualDisplay).
 *
 * - Modo asíncrono: los callbacks llegan en [handler] (hilo dedicado del pipeline).
 * - Cachea SPS/PPS (BUFFER_FLAG_CODEC_CONFIG) y los antepone a cada IDR, de modo que la radio
 *   pueda empezar a decodificar desde cualquier keyframe.
 */
class H264SurfaceEncoder(
    initialConfig: VideoConfig,
    private val handler: Handler,
    private val onFrame: (EncodedFrame) -> Unit,
    private val onError: (Throwable) -> Unit,
    private val onDirectFrame: DirectFrameConsumer? = null,
) {
    private val codec: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)

    /** Config vigente (el bitrate puede cambiar en caliente con [setBitrate]). */
    var config: VideoConfig = initialConfig
        private set
    lateinit var inputSurface: Surface
        private set

    @Volatile private var codecConfig: ByteArray? = null
    @Volatile private var running = false

    /** Configura y arranca. Prueba primero el perfil estricto y, si el encoder lo rechaza, uno relajado. */
    fun start() {
        codec.setCallback(callback, handler)
        val strict = buildFormat(strict = true)
        try {
            codec.configure(strict, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            Log.w(TAG, "strict format rejected (${e.message}); retrying relaxed")
            codec.reset()
            codec.setCallback(callback, handler)
            codec.configure(buildFormat(strict = false), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        inputSurface = codec.createInputSurface()
        codec.start()
        running = true
    }

    /** Cambia el bitrate en caliente (sin reiniciar). */
    fun setBitrate(bps: Int) {
        if (!running) return
        codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bps) })
        config = config.copy(bitrateBps = bps)
    }

    /** Fuerza un IDR lo antes posible. */
    fun requestKeyFrame() {
        if (!running) return
        runCatching {
            codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        }
    }

    fun release() {
        running = false
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { inputSurface.release() }
    }

    private fun buildFormat(strict: Boolean): MediaFormat {
        val c = config
        return MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, c.width, c.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, c.bitrateBps)
            setInteger(MediaFormat.KEY_FRAME_RATE, c.fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, c.iFrameIntervalSec)
            // Imprescindible: un VirtualDisplay sólo produce frames cuando algo cambia.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, c.repeatFrameAfterUs)
            setInteger(MediaFormat.KEY_PRIORITY, 0) // tiempo real
            if (strict) {
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                setInteger(MediaFormat.KEY_LEVEL, levelFor(c))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    // Latencia en frames: 1 = sin cola de reordenado (no hay B-frames en Baseline).
                    setInteger(MediaFormat.KEY_LATENCY, 1)
                }
            }
        }
    }

    private fun levelFor(c: VideoConfig): Int {
        val mbps = (c.width / 16) * (c.height / 16) * c.fps
        return when {
            mbps <= 108_000 -> MediaCodecInfo.CodecProfileLevel.AVCLevel31
            mbps <= 245_760 -> MediaCodecInfo.CodecProfileLevel.AVCLevel4
            else -> MediaCodecInfo.CodecProfileLevel.AVCLevel42
        }
    }

    private val callback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit // entrada por Surface

        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            if (!running) return
            try {
                val buf = codec.getOutputBuffer(index)
                if (buf != null && info.size > 0) {
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    val isKey = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                    val direct = onDirectFrame
                    if (isConfig) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val bytes = ByteArray(info.size).also { buf.get(it) }
                        codecConfig = bytes // SPS + PPS
                        // Emitir también SPS+PPS por separado como frame clave inicial.
                        val handled = direct != null && buf.isDirect &&
                            direct(buf, info.offset, info.size, null, info.presentationTimeUs, true)
                        if (!handled) {
                            onFrame(EncodedFrame(bytes, info.presentationTimeUs, keyFrame = true))
                        }
                    } else if (direct != null && buf.isDirect) {
                        val csd = if (isKey && codecConfig != null &&
                            !NalUnits.containsType(buf, info.offset, info.size, NalUnits.TYPE_SPS)
                        ) codecConfig else null
                        val handled = direct(buf, info.offset, info.size, csd, info.presentationTimeUs, isKey)
                        if (!handled) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            val bytes = ByteArray(info.size).also { buf.get(it) }
                            val data = if (isKey && csd != null && !NalUnits.containsType(bytes, NalUnits.TYPE_SPS)) {
                                csd + bytes
                            } else bytes
                            onFrame(EncodedFrame(data, info.presentationTimeUs, isKey))
                        }
                    } else {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val bytes = ByteArray(info.size).also { buf.get(it) }
                        val csd = codecConfig
                        val data = if (isKey && csd != null && !NalUnits.containsType(bytes, NalUnits.TYPE_SPS)) {
                            csd + bytes
                        } else bytes
                        onFrame(EncodedFrame(data, info.presentationTimeUs, isKey))
                    }
                }
                codec.releaseOutputBuffer(index, false)
            } catch (e: IllegalStateException) {
                // El codec se liberó mientras llegaba el callback: ignorar.
                if (running) onError(e)
            }
        }

        override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
            Log.e(TAG, "codec error", e)
            if (running) onError(e)
        }

        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
            Log.i(TAG, "output format: $format")
        }
    }

    private companion object { const val TAG = "H264Encoder" }
}
