package com.carro.qdlink.core.protocol

import android.os.ParcelFileDescriptor
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Sesión QDLink respaldada por el motor nativo en Rust (`libqdlink_core.so`).
 *
 * Toma posesión del [ParcelFileDescriptor] abierto por `UsbManager.openAccessory()`,
 * pasa su `fd` entero a Rust para lectura directa en 512B y envía frames H.264 vía
 * `writev` zero-copy desde el [ByteBuffer] directo de `MediaCodec`.
 */
class NativeQdLinkSession(
    private val pfd: ParcelFileDescriptor,
    private val deviceInfo: PhoneDeviceInfo,
    private val forcedVariant: DialectDetector.Variant? = null,
) {
    private val _state = MutableStateFlow<SessionState>(SessionState.Idle)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<SessionEvent>(extraBufferCapacity = 512)
    val events: SharedFlow<SessionEvent> = _events.asSharedFlow()

    private val _inbound = MutableSharedFlow<InboundMessage>(extraBufferCapacity = 512)
    val inbound: SharedFlow<InboundMessage> = _inbound.asSharedFlow()

    private val handle = AtomicLong(0L)
    private val closed = AtomicBoolean(false)
    private val videoFrames = AtomicLong(0L)
    private val videoBytes = AtomicLong(0L)

    fun videoStats(): Pair<Long, Long> = videoFrames.get() to videoBytes.get()

    private val callback = object : NativeQdLinkBridge.Callback {
        override fun onHandshaking(dialect: String) {
            _state.value = SessionState.Handshaking(dialect)
        }

        override fun onActive(dialect: String, width: Int, height: Int, fps: Int, carWidth: Int, carHeight: Int) {
            val caps = DisplayCapabilities(
                width = width,
                height = height,
                densityDpi = 160,
                fps = fps,
                landscape = true,
            )
            _state.value = SessionState.Active(
                dialect = "$dialect (Rust)",
                caps = caps,
                host = InboundMessage.CapabilityRequest(
                    hostWidth = carWidth,
                    hostHeight = carHeight,
                    touchMaxX = (carWidth - 1).coerceAtLeast(1),
                    touchMaxY = (carHeight - 1).coerceAtLeast(1),
                ),
            )
        }

        override fun onTouch(action: Int, pointerId: Int, x: Int, y: Int) {
            val act = when (action) {
                0 -> TouchAction.DOWN
                1 -> TouchAction.MOVE
                2 -> TouchAction.UP
                else -> TouchAction.CANCEL
            }
            _inbound.tryEmit(InboundMessage.Touch(act, pointerId, x, y))
        }

        override fun onKeyFrameRequest() {
            _inbound.tryEmit(InboundMessage.KeyFrameRequest)
        }

        override fun onVideoControl(enabled: Boolean) {
            _inbound.tryEmit(InboundMessage.VideoControl(enabled))
        }

        override fun onInfo(message: String) {
            _events.tryEmit(SessionEvent.Info(message))
        }

        override fun onClosed(reason: String) {
            if (_state.value !is SessionState.Closed) {
                _state.value = SessionState.Closed(reason)
                _events.tryEmit(SessionEvent.Info("sesión Rust cerrada: $reason"))
            }
        }
    }

    fun start() {
        check(NativeQdLinkBridge.isAvailable) { "libqdlink_core.so no disponible" }
        _state.value = SessionState.Detecting
        val forced = when (forcedVariant) {
            DialectDetector.Variant.BIN_512 -> 1
            DialectDetector.Variant.JSON_5A5A -> 2
            null -> 0
        }
        val h = NativeQdLinkBridge.nativeStart(
            fd = pfd.fd,
            sdkInt = deviceInfo.sdkInt,
            phoneLong = deviceInfo.phoneLong,
            phoneShort = deviceInfo.phoneShort,
            brand = deviceInfo.brand,
            model = deviceInfo.model,
            uuid = deviceInfo.uuid,
            forcedProto = forced,
            callback = callback,
        )
        if (h == 0L) {
            stop("no se pudo inicializar motor Rust")
            return
        }
        handle.set(h)
        _events.tryEmit(SessionEvent.Info("✔ motor nativo Rust activo (zero-copy writev sobre fd=${pfd.fd})"))
    }

    fun updateEncodedFrameSize(width: Int, height: Int) {
        val h = handle.get()
        if (h != 0L) NativeQdLinkBridge.nativeUpdateFrameSize(h, width, height)
    }

    fun sendProbe(): Boolean {
        val h = handle.get()
        return h != 0L && NativeQdLinkBridge.nativeSendProbe(h)
    }

    /** Envía un frame H.264 directo desde el [ByteBuffer] de MediaCodec vía `writev` sin copias. */
    fun sendVideoDirect(buffer: ByteBuffer, offset: Int, length: Int, csdPrefix: ByteArray?): Boolean {
        val h = handle.get()
        if (h == 0L || closed.get()) return false
        val sent = NativeQdLinkBridge.nativeSendVideoDirect(h, buffer, offset, length, csdPrefix)
        if (sent > 0) {
            videoFrames.incrementAndGet()
            videoBytes.addAndGet(sent.toLong())
            return true
        }
        return sent == 0
    }

    fun stop(reason: String = "stopped") {
        if (!closed.compareAndSet(false, true)) return
        val h = handle.getAndSet(0L)
        if (h != 0L) {
            NativeQdLinkBridge.nativeStop(h)
        }
        // Cerrar el ParcelFileDescriptor desbloquea inmediatamente read(fd) en el hilo Rust.
        runCatching { pfd.close() }
        if (_state.value !is SessionState.Closed) {
            _state.value = SessionState.Closed(reason)
        }
    }
}
