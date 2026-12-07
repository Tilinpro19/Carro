package com.carro.qdlink.core.transport

import java.net.InetSocketAddress
import java.net.Socket

/**
 * Transporte TCP. Usos:
 *  - Pruebas sin auto: reproducir capturas del sniffer contra un servidor en el PC
 *    (`adb reverse tcp:5000 tcp:5000`).
 *  - Fase 5 / Camino B: puente hacia el Head Unit Server de Android Auto (127.0.0.1:5277).
 */
class TcpSocketTransport(
    private val host: String,
    private val port: Int,
    private val connectTimeoutMs: Int = 5_000,
    sniffer: HexSniffer? = null,
) : StreamTransport(sniffer) {

    override fun openStreams(): Streams {
        val socket = Socket().apply {
            tcpNoDelay = true // baja latencia para video/táctil
            connect(InetSocketAddress(host, port), connectTimeoutMs)
        }
        return Streams(
            input = socket.getInputStream(),
            output = socket.getOutputStream(),
            resource = socket,
            description = "TCP $host:$port",
        )
    }
}
