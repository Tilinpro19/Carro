package com.carro.qdlink.core.protocol

/** Lo que el teléfono anuncia a la radio en el handshake. */
data class DisplayCapabilities(
    val width: Int = 1280,
    val height: Int = 720,
    val densityDpi: Int = 160,
    val fps: Int = 30,
    val landscape: Boolean = true,
)

enum class TouchAction { DOWN, MOVE, UP, CANCEL }

/** Mensaje entrante ya interpretado por un [QdLinkDialect]. */
sealed interface InboundMessage {
    /**
     * La radio pide/anuncia capacidades. Campos null si la variante no los incluye.
     * [touchMaxX]/[touchMaxY]: rango crudo del digitalizador (p. ej. 4095) si difiere del video.
     */
    data class CapabilityRequest(
        val hostWidth: Int?,
        val hostHeight: Int?,
        val touchMaxX: Int? = null,
        val touchMaxY: Int? = null,
    ) : InboundMessage

    data object Heartbeat : InboundMessage

    /** Evento táctil en coordenadas crudas de la radio. */
    data class Touch(val action: TouchAction, val pointerId: Int, val x: Int, val y: Int) : InboundMessage

    /** La radio pide un IDR (p. ej. tras perder paquetes o volver de otra pantalla). */
    data object KeyFrameRequest : InboundMessage

    /** La radio pide pausar/reanudar el video (p. ej. al mostrar la cámara de retroceso). */
    data class VideoControl(val enabled: Boolean) : InboundMessage

    data class Other(val frame: QdLinkFrame) : InboundMessage
}

/**
 * Semántica de mensajes sobre un framing concreto. Separa "cómo se parten los bytes"
 * ([codec]) de "qué significa cada trama" (tipos de comando, payloads).
 */
interface QdLinkDialect {
    val name: String
    val codec: FrameCodec

    fun interpret(frame: QdLinkFrame): InboundMessage

    /** Trama que el teléfono envía nada más abrir el enlace, o null si debe esperar a la radio. */
    fun hello(caps: DisplayCapabilities): QdLinkFrame?

    fun capabilityResponse(caps: DisplayCapabilities): QdLinkFrame

    fun heartbeat(): QdLinkFrame

    /**
     * Bytes listos para el cable de una unidad de acceso H.264 (Annex-B, con start codes).
     * Devuelve bytes y no una [QdLinkFrame] para evitar copias extra en la ruta caliente.
     */
    fun encodeVideo(annexB: ByteArray, ptsUs: Long, keyFrame: Boolean): ByteArray
}

/** Decide la variante mirando los primeros bytes que envía la radio. */
object DialectDetector {
    enum class Variant { BIN_512, JSON_5A5A }

    /** null = aún no hay bytes suficientes o no se reconoce ningún magic. */
    fun detect(firstBytes: ByteArray): Variant? = when {
        firstBytes.startsWith(FrameLayout.BIN_512.magic) -> Variant.BIN_512
        firstBytes.startsWith(FrameLayout.JSON_5A5A.magic) -> Variant.JSON_5A5A
        else -> null
    }

    /**
     * Busca el magic de alguna variante en cualquier desplazamiento de [buffer].
     * Útil si la radio envía bytes de relleno o cabecera previa antes de `!BIN` o `5A5A`.
     */
    fun detectInBuffer(buffer: ByteArray): Pair<Variant, Int>? {
        val binIdx = buffer.indexOfSequence(FrameLayout.BIN_512.magic)
        val jsonIdx = buffer.indexOfSequence(FrameLayout.JSON_5A5A.magic)
        return when {
            binIdx >= 0 && (jsonIdx < 0 || binIdx <= jsonIdx) -> Variant.BIN_512 to binIdx
            jsonIdx >= 0 -> Variant.JSON_5A5A to jsonIdx
            else -> null
        }
    }

    private fun ByteArray.startsWith(p: ByteArray) =
        size >= p.size && p.indices.all { this[it] == p[it] }

    private fun ByteArray.indexOfSequence(p: ByteArray): Int {
        if (p.isEmpty() || size < p.size) return -1
        outer@ for (i in 0..(size - p.size)) {
            for (j in p.indices) {
                if (this[i + j] != p[j]) continue@outer
            }
            return i
        }
        return -1
    }
}
