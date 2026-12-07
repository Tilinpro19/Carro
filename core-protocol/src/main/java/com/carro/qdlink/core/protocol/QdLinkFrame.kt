package com.carro.qdlink.core.protocol

/** Trama lógica de QDLink, ya separada del flujo de bytes. */
sealed interface QdLinkFrame {

    /** Variante con cabecera binaria fija (p. ej. `!BIN` de 512 bytes). */
    class Bin(val type: Int, val payload: ByteArray) : QdLinkFrame {
        override fun toString() = "Bin(type=0x%04X, payload=%d bytes)".format(type, payload.size)
    }

    /** Variante `5A5A` + JSON. */
    data class Json(val json: String) : QdLinkFrame

    /** Bytes que no encajan en ningún framing (basura antes de un magic, o variante desconocida). */
    class Unknown(val raw: ByteArray) : QdLinkFrame {
        override fun toString() = "Unknown(${raw.size} bytes)"
    }
}

/** Codificador/decodificador de tramas. [decode] reensambla tramas partidas entre lecturas USB. */
interface FrameCodec {
    val name: String

    /** Alimenta un bloque crudo y devuelve todas las tramas completas disponibles. */
    fun decode(chunk: ByteArray): List<QdLinkFrame>

    fun encode(frame: QdLinkFrame): ByteArray

    fun reset()
}
