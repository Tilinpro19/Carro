package com.carro.qdlink.core.transport

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Fase 5 — Camino B (Puente hacia Android Auto Head Unit Server en `127.0.0.1:5277`).
 *
 * Conecta el canal USB AOA (o cualquier [TransportChannel]) con el socket TCP local del
 * servidor de unidad principal de Android Auto (activable en Ajustes de desarrollador de AA).
 */
class AndroidAutoBridge(
    private val upstream: TransportChannel,
    private val scope: CoroutineScope,
    private val host: String = "127.0.0.1",
    private val port: Int = 5277,
    private val onLog: (String) -> Unit = {},
    private val onState: (connected: Boolean, detail: String) -> Unit = { _, _ -> },
) {
    private val huSocket = TcpSocketTransport(host, port)
    private val jobs = mutableListOf<Job>()

    fun start() {
        onLog("AA Bridge: esperando enlace físico (USB/TCP)…")
        onState(false, "Esperando enlace físico")
        jobs += scope.launch {
            val upState = upstream.state.first { it is TransportState.Connected || it is TransportState.Closed }
            if (upState is TransportState.Closed) {
                val msg = "Enlace físico cerrado: ${upState.reason ?: "sin detalle"}"
                onLog("AA Bridge error: $msg")
                onState(false, msg)
                return@launch
            }

            onLog("AA Bridge: enlace físico listo, conectando a $host:$port…")
            onState(false, "Conectando a Head Unit Server $host:$port")
            huSocket.open()
            val st = huSocket.state.first { it is TransportState.Connected || it is TransportState.Closed }
            if (st is TransportState.Closed) {
                val msg = "${st.reason ?: "conexión rechazada"} (¿está activo el Head Unit Server de Android Auto?)"
                onLog("AA Bridge error: $msg")
                onState(false, msg)
                upstream.close("aa bridge failed")
                return@launch
            }

            onLog("AA Bridge conectado → reenviando tráfico bidireccional")
            onState(true, "Puente activo ($host:$port)")
            jobs += scope.launch {
                upstream.incoming.collect { bytes -> runCatching { huSocket.send(bytes) } }
            }
            jobs += scope.launch {
                huSocket.incoming.collect { bytes -> runCatching { upstream.send(bytes) } }
            }
            jobs += scope.launch {
                val closed = huSocket.state.first { it is TransportState.Closed } as TransportState.Closed
                onLog("AA Bridge: Head Unit Server cerrado (${closed.reason})")
                onState(false, "Head Unit Server cerrado: ${closed.reason ?: "EOF"}")
                upstream.close("hu socket closed")
            }
            jobs += scope.launch {
                val closed = upstream.state.first { it is TransportState.Closed } as TransportState.Closed
                onLog("AA Bridge: enlace físico cerrado (${closed.reason})")
                onState(false, "Enlace cerrado: ${closed.reason ?: "EOF"}")
                huSocket.close("upstream closed")
            }
        }
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        huSocket.close("bridge stopped")
    }
}
