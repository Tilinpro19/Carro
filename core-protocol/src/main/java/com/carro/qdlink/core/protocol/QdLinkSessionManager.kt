package com.carro.qdlink.core.protocol

import com.carro.qdlink.core.transport.TransportChannel
import com.carro.qdlink.core.transport.TransportState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface SessionState {
    data object Idle : SessionState
    data object Connecting : SessionState
    /** Enlace abierto; esperando bytes de la radio para identificar la variante. */
    data object Detecting : SessionState
    data class Handshaking(val dialect: String) : SessionState
    data class Active(
        val dialect: String,
        val caps: DisplayCapabilities,
        val host: InboundMessage.CapabilityRequest? = null,
    ) : SessionState
    data class Closed(val reason: String?) : SessionState
}

sealed interface SessionEvent {
    data class Info(val message: String) : SessionEvent
    data class FrameIn(val frame: QdLinkFrame) : SessionEvent
    data class FrameOut(val frame: QdLinkFrame) : SessionEvent
    data class Error(val message: String, val cause: Throwable? = null) : SessionEvent
}

data class SessionConfig(
    val heartbeatIntervalMs: Long = 500,
    /** Aviso si la radio no envía nada en este tiempo estando activa. */
    val hostSilenceWarnMs: Long = 3_000,
    /** Aviso si no llega ningún byte tras conectar (quizá la radio espera que hablemos primero). */
    val detectTimeoutMs: Long = 5_000,
    /** Fuerza la variante (necesario si la radio espera un "hello" del teléfono). */
    val forcedVariant: DialectDetector.Variant? = null,
    /** Si la radio informa su resolución en la petición de capacidades, adoptarla. */
    val adoptHostResolution: Boolean = true,
    /** Bytes sin magic reconocible tras los cuales se avisa de variante desconocida. */
    val unknownDialectThreshold: Int = 256,
)

/**
 * Máquina de estados de la sesión QDLink:
 *
 * Idle → Connecting → Detecting → Handshaking → Active → Closed
 *
 * - Detecta la variante (`!BIN` / `5A5A`) por los primeros bytes, salvo que se fuerce.
 * - Responde a la petición de capacidades y arranca el heartbeat (~500 ms).
 * - Expone [inbound] para que video/táctil consuman los mensajes ya interpretados.
 */
class QdLinkSessionManager(
    private val transport: TransportChannel,
    initialCaps: DisplayCapabilities,
    private val scope: CoroutineScope,
    private val config: SessionConfig = SessionConfig(),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val dialectFactory: (DialectDetector.Variant) -> QdLinkDialect = ::defaultDialect,
) {
    private val _state = MutableStateFlow<SessionState>(SessionState.Idle)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<SessionEvent>(extraBufferCapacity = 512)
    val events: SharedFlow<SessionEvent> = _events.asSharedFlow()

    private val _inbound = MutableSharedFlow<InboundMessage>(extraBufferCapacity = 512)
    val inbound: SharedFlow<InboundMessage> = _inbound.asSharedFlow()

    private val lock = Mutex()
    private var caps = initialCaps
    private var dialect: QdLinkDialect? = null
    private val pending = ByteAccumulator(1024)
    private var unknownWarned = false
    private var silenceWarned = false
    @Volatile private var lastInboundAt = 0L

    private val jobs = mutableListOf<Job>()
    private var heartbeatJob: Job? = null

    fun start() {
        check(_state.value == SessionState.Idle) { "session already started" }
        _state.value = SessionState.Connecting
        // Suscribirse ANTES de abrir: el SharedFlow del transporte no reenvía bytes antiguos.
        jobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            transport.incoming.collect { onChunk(it) }
        }
        jobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            transport.state.collect { onTransportState(it) }
        }
        transport.open()
    }

    fun stop(reason: String = "stopped") {
        transport.close(reason)
        shutdown(reason)
    }

    /** Envía una trama de control con el dialecto activo. */
    suspend fun send(frame: QdLinkFrame) {
        val d = dialect ?: throw IllegalStateException("dialect not established")
        transport.send(d.codec.encode(frame))
        _events.tryEmit(SessionEvent.FrameOut(frame))
    }

    /**
     * Envía un paquete inicial de capacidades (útil si la radio espera que el teléfono hable primero).
     * Si aún no se detectó dialecto, usa [fallbackVariant] (por defecto `BIN_512`).
     */
    suspend fun sendCapabilityProbe(fallbackVariant: DialectDetector.Variant = DialectDetector.Variant.BIN_512): Boolean {
        val d = lock.withLock {
            dialect ?: dialectFactory(fallbackVariant).also { establish(it) }
        }
        val frame = d.hello(caps) ?: d.capabilityResponse(caps)
        info("enviando saludo/capacidades (${d.name})…")
        return sendSafely(frame)
    }

    private val videoFrames = java.util.concurrent.atomic.AtomicLong()
    private val videoBytes = java.util.concurrent.atomic.AtomicLong()

    /** (frames, bytes) de video enviados desde el inicio de la sesión. */
    fun videoStats(): Pair<Long, Long> = videoFrames.get() to videoBytes.get()

    /**
     * Ruta caliente de video: no emite eventos por trama. Devuelve false si la sesión no está
     * activa o la escritura falló (el llamador debe dejar de enviar).
     */
    suspend fun sendVideo(annexB: ByteArray, ptsUs: Long, keyFrame: Boolean): Boolean {
        if (_state.value !is SessionState.Active) return false
        val d = dialect ?: return false
        val wire = d.encodeVideo(annexB, ptsUs, keyFrame)
        return try {
            transport.send(wire)
            videoFrames.incrementAndGet()
            videoBytes.addAndGet(wire.size.toLong())
            true
        } catch (t: Throwable) {
            _events.tryEmit(SessionEvent.Error("video send failed: ${t.message}", t))
            false
        }
    }

    private suspend fun onTransportState(s: TransportState) {
        when (s) {
            is TransportState.Connected -> lock.withLock {
                info("transport connected: ${s.description}")
                lastInboundAt = clock()
                val forced = config.forcedVariant
                if (forced != null) {
                    establish(dialectFactory(forced))
                    dialect?.hello(caps)?.let { sendSafely(it) }
                } else {
                    _state.value = SessionState.Detecting
                    jobs += scope.launch {
                        delay(config.detectTimeoutMs)
                        lock.withLock {
                            if (_state.value == SessionState.Detecting && pending.size == 0) {
                                info("sin bytes de la radio tras ${config.detectTimeoutMs} ms; " +
                                    "puede esperar un 'hello' del teléfono (prueba forzar variante o activar Sniffer)")
                            }
                        }
                    }
                }
            }
            is TransportState.Closed -> shutdown(s.reason)
            else -> Unit
        }
    }

    private suspend fun onChunk(chunk: ByteArray) = lock.withLock {
        lastInboundAt = clock()
        silenceWarned = false
        val d = dialect
        val frames = if (d != null) {
            d.codec.decode(chunk)
        } else {
            pending.append(chunk)
            val all = pending.copy(0, pending.size)
            val found = DialectDetector.detectInBuffer(all)
            if (found == null) {
                if (!unknownWarned && pending.size >= config.unknownDialectThreshold) {
                    unknownWarned = true
                    info("framing no reconocido tras ${pending.size} bytes; revisa el log del sniffer")
                }
                // Conservar los últimos bytes por si un magic llega partido entre lecturas.
                if (pending.size > 64 * 1024) pending.consume(pending.size - 8)
                return@withLock
            }
            val (variant, offset) = found
            if (offset > 0) {
                info("magic $variant detectado tras omitir $offset bytes iniciales")
            }
            val nd = dialectFactory(variant)
            establish(nd)
            pending.clear()
            val aligned = if (offset > 0) all.copyOfRange(offset, all.size) else all
            nd.codec.decode(aligned)
        }
        frames.forEach { handleFrame(it) }
    }

    private fun establish(d: QdLinkDialect) {
        dialect = d
        _state.value = SessionState.Handshaking(d.name)
        info("dialect established: ${d.name}")
    }

    private suspend fun handleFrame(frame: QdLinkFrame) {
        val d = dialect ?: return
        val msg = d.interpret(frame)
        // Táctil y heartbeat son de alta frecuencia: no saturar el log de eventos.
        if (msg !is InboundMessage.Touch && msg !is InboundMessage.Heartbeat) {
            _events.tryEmit(SessionEvent.FrameIn(frame))
        }
        when (msg) {
            is InboundMessage.CapabilityRequest -> {
                if (config.adoptHostResolution && msg.hostWidth != null && msg.hostHeight != null &&
                    msg.hostWidth > 0 && msg.hostHeight > 0
                ) {
                    caps = caps.copy(width = msg.hostWidth, height = msg.hostHeight)
                }
                info("capability request (host ${msg.hostWidth}x${msg.hostHeight}) → replying $caps")
                if (sendSafely(d.capabilityResponse(caps))) {
                    _state.value = SessionState.Active(d.name, caps, msg)
                    startHeartbeat(d)
                }
            }
            else -> Unit
        }
        _inbound.tryEmit(msg)
    }

    private fun startHeartbeat(d: QdLinkDialect) {
        if (heartbeatJob?.isActive == true) return
        heartbeatJob = scope.launch {
            while (isActive) {
                delay(config.heartbeatIntervalMs)
                if (!sendSafely(d.heartbeat(), logEvent = false)) break
                val silent = clock() - lastInboundAt
                if (!silenceWarned && silent > config.hostSilenceWarnMs) {
                    silenceWarned = true
                    info("host silent for $silent ms")
                }
            }
        }
    }

    private suspend fun sendSafely(frame: QdLinkFrame, logEvent: Boolean = true): Boolean {
        val d = dialect ?: return false
        return try {
            transport.send(d.codec.encode(frame))
            if (logEvent) _events.tryEmit(SessionEvent.FrameOut(frame))
            true
        } catch (t: Throwable) {
            _events.tryEmit(SessionEvent.Error("send failed: ${t.message}", t))
            false
        }
    }

    private fun shutdown(reason: String?) {
        if (_state.value is SessionState.Closed) return
        _state.value = SessionState.Closed(reason)
        info("session closed: $reason")
        heartbeatJob?.cancel()
        jobs.forEach { it.cancel() }
        jobs.clear()
    }

    private fun info(msg: String) {
        _events.tryEmit(SessionEvent.Info(msg))
    }

    companion object {
        fun defaultDialect(v: DialectDetector.Variant): QdLinkDialect = when (v) {
            DialectDetector.Variant.BIN_512 -> BinDialect()
            DialectDetector.Variant.JSON_5A5A -> JsonDialect()
        }
    }
}
