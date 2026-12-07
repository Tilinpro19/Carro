package com.carro.qdlink.core.transport

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Estado del enlace físico (USB AOA o socket). */
sealed interface TransportState {
    data object Idle : TransportState
    data object Connecting : TransportState
    data class Connected(val description: String) : TransportState
    data class Closed(val reason: String?, val error: Throwable? = null) : TransportState
}

/**
 * Canal de bytes bidireccional, independiente del medio.
 *
 * - [incoming] emite los bloques tal y como los entrega el medio (NO son tramas completas:
 *   el reensamblado es responsabilidad de `:core-protocol`).
 * - [send] serializa las escrituras: es seguro llamarlo desde varios hilos/coroutines
 *   (video, control y heartbeat comparten el mismo FileOutputStream).
 */
interface TransportChannel {
    val state: StateFlow<TransportState>
    val incoming: Flow<ByteArray>

    /** Abre el canal y arranca el bucle de lectura. Idempotente. */
    fun open()

    suspend fun send(data: ByteArray)

    /** Cierra el canal y libera descriptores. Idempotente. */
    fun close(reason: String? = null)
}
