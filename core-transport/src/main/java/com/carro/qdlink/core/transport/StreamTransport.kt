package com.carro.qdlink.core.transport

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lógica común para transportes basados en un par InputStream/OutputStream bloqueantes.
 *
 * La lectura corre en un hilo dedicado (los read() de AOA bloquean indefinidamente y no
 * responden a la cancelación de coroutines: sólo se desbloquean al cerrar el descriptor).
 * Las escrituras se serializan con un [Mutex] sobre un dispatcher de un solo hilo.
 */
abstract class StreamTransport(
    private val sniffer: HexSniffer? = null,
    private val readBufferSize: Int = 16 * 1024,
) : TransportChannel {

    protected class Streams(
        val input: InputStream,
        val output: OutputStream,
        val resource: Closeable,
        val description: String,
    )

    private val _state = MutableStateFlow<TransportState>(TransportState.Idle)
    override val state: StateFlow<TransportState> = _state.asStateFlow()

    private val _incoming = MutableSharedFlow<ByteArray>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.SUSPEND,
    )
    override val incoming: Flow<ByteArray> = _incoming.asSharedFlow()

    private val readExecutor = Executors.newSingleThreadExecutor { Thread(it, "qdlink-read") }
    private val writeExecutor = Executors.newSingleThreadExecutor { Thread(it, "qdlink-write") }

    private val readDispatcher: CoroutineDispatcher = readExecutor.asCoroutineDispatcher()
    private val writeDispatcher: CoroutineDispatcher = writeExecutor.asCoroutineDispatcher()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Mutex()
    private val opened = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    @Volatile private var streams: Streams? = null
    private var readJob: Job? = null

    /** Abre el medio físico. Se ejecuta en un hilo de I/O. */
    @Throws(IOException::class)
    protected abstract fun openStreams(): Streams

    override fun open() {
        if (!opened.compareAndSet(false, true)) return
        _state.value = TransportState.Connecting
        readJob = scope.launch(readDispatcher) {
            val s = try {
                openStreams()
            } catch (t: Throwable) {
                finish("open failed: ${t.message}", t)
                return@launch
            }
            streams = s
            sniffer?.note("OPEN ${s.description}")
            _state.value = TransportState.Connected(s.description)

            val buf = ByteArray(readBufferSize)
            try {
                while (isActive) {
                    val n = s.input.read(buf)
                    if (n < 0) {
                        finish("EOF", null)
                        return@launch
                    }
                    if (n == 0) continue
                    val chunk = buf.copyOf(n)
                    sniffer?.log(HexSniffer.Direction.IN, chunk)
                    _incoming.emit(chunk)
                }
            } catch (e: IOException) {
                finish("read error: ${e.message}", e)
            }
        }
    }

    override suspend fun send(data: ByteArray) {
        val s = streams ?: throw IOException("transport not connected")
        writeLock.withLock {
            withContext(writeDispatcher) {
                try {
                    s.output.write(data)
                    s.output.flush()
                    sniffer?.log(HexSniffer.Direction.OUT, data)
                } catch (e: IOException) {
                    finish("write error: ${e.message}", e)
                    throw e
                }
            }
        }
    }

    override fun close(reason: String?) = finish(reason ?: "closed by caller", null)

    private fun finish(reason: String, error: Throwable?) {
        if (!closed.compareAndSet(false, true)) return
        sniffer?.note("CLOSE $reason")
        streams?.let { s ->
            // Cerrar el descriptor es lo único que desbloquea read() en AOA.
            runCatching { s.resource.close() }
            runCatching { s.input.close() }
            runCatching { s.output.close() }
        }
        streams = null
        _state.value = TransportState.Closed(reason, error)
        scope.cancel()
        readExecutor.shutdownNow()
        writeExecutor.shutdownNow()
        sniffer?.close()
    }
}
