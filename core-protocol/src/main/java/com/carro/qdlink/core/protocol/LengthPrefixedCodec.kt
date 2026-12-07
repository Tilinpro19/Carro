package com.carro.qdlink.core.protocol

/**
 * Describe un framing "magic + cabecera fija + longitud + payload".
 *
 * ⚠️ Los valores por defecto ([BIN_512], [JSON_5A5A]) son HIPÓTESIS de trabajo, no una
 * especificación verificada de QDLink. Ajústalos con lo que muestre el volcado del sniffer
 * (offset/anchura/endianness del campo de longitud, tamaño de cabecera, etc.).
 */
data class FrameLayout(
    val magic: ByteArray,
    /** Bytes totales de cabecera (incluido el magic) antes del payload. */
    val headerSize: Int,
    val lengthOffset: Int,
    val lengthWidth: Int,
    /** Offset del campo "tipo de mensaje", o null si la variante no lo tiene en cabecera. */
    val typeOffset: Int?,
    val typeWidth: Int = 4,
    val bigEndian: Boolean,
    /** true si el campo longitud cuenta también la cabecera. */
    val lengthIncludesHeader: Boolean = false,
    val maxPayload: Int = 8 * 1024 * 1024,
) {
    init {
        require(magic.isNotEmpty() && magic.size <= headerSize)
        require(lengthWidth in 1..4 && lengthOffset + lengthWidth <= headerSize)
        require(typeOffset == null || (typeWidth in 1..4 && typeOffset + typeWidth <= headerSize))
    }

    companion object {
        /** Hipótesis: "!BIN" | type u32 LE @4 | payloadLen u32 LE @8 | relleno hasta 512 bytes. */
        val BIN_512 = FrameLayout(
            magic = "!BIN".toByteArray(Charsets.US_ASCII),
            headerSize = 512,
            lengthOffset = 8, lengthWidth = 4,
            typeOffset = 4, typeWidth = 4,
            bigEndian = false,
        )

        /** Hipótesis: 5A 5A | payloadLen u32 BE @2 | JSON UTF-8. */
        val JSON_5A5A = FrameLayout(
            magic = byteArrayOf(0x5A, 0x5A),
            headerSize = 6,
            lengthOffset = 2, lengthWidth = 4,
            typeOffset = null,
            bigEndian = true,
        )
    }
}

/**
 * Codec genérico para [FrameLayout]. Con `kind = BIN` produce [QdLinkFrame.Bin];
 * con `kind = JSON` produce [QdLinkFrame.Json]. Se resincroniza buscando el magic si
 * aparece basura o una longitud imposible.
 */
class LengthPrefixedCodec(
    private val layout: FrameLayout,
    private val kind: Kind,
    override val name: String = kind.name,
) : FrameCodec {

    enum class Kind { BIN, JSON }

    private val acc = ByteAccumulator()

    override fun decode(chunk: ByteArray): List<QdLinkFrame> {
        acc.append(chunk)
        val out = ArrayList<QdLinkFrame>()
        val magic = layout.magic
        while (true) {
            val idx = acc.indexOf(magic)
            if (idx < 0) {
                // Conservar una posible cabecera partida (magic incompleto al final).
                val keep = minOf(acc.size, magic.size - 1)
                val junk = acc.size - keep
                if (junk > 0) { out += QdLinkFrame.Unknown(acc.copy(0, junk)); acc.consume(junk) }
                break
            }
            if (idx > 0) { out += QdLinkFrame.Unknown(acc.copy(0, idx)); acc.consume(idx) }
            if (acc.size < layout.headerSize) break

            val rawLen = acc.readUInt(layout.lengthOffset, layout.lengthWidth, layout.bigEndian)
            val payloadLen = if (layout.lengthIncludesHeader) rawLen - layout.headerSize else rawLen
            if (payloadLen < 0 || payloadLen > layout.maxPayload) {
                // Falso positivo del magic o layout incorrecto: avanzar 1 byte y resincronizar.
                out += QdLinkFrame.Unknown(acc.copy(0, 1)); acc.consume(1)
                continue
            }
            val total = layout.headerSize + payloadLen.toInt()
            if (acc.size < total) break

            val payload = acc.copy(layout.headerSize, payloadLen.toInt())
            out += when (kind) {
                Kind.BIN -> {
                    val type = layout.typeOffset
                        ?.let { acc.readUInt(it, layout.typeWidth, layout.bigEndian).toInt() } ?: 0
                    QdLinkFrame.Bin(type, payload)
                }
                Kind.JSON -> QdLinkFrame.Json(payload.toString(Charsets.UTF_8))
            }
            acc.consume(total)
        }
        return out
    }

    override fun encode(frame: QdLinkFrame): ByteArray {
        val (type, payload) = when (frame) {
            is QdLinkFrame.Bin -> frame.type to frame.payload
            is QdLinkFrame.Json -> 0 to frame.json.toByteArray(Charsets.UTF_8)
            is QdLinkFrame.Unknown -> return frame.raw
        }
        val out = ByteArray(layout.headerSize + payload.size)
        System.arraycopy(layout.magic, 0, out, 0, layout.magic.size)
        val len = if (layout.lengthIncludesHeader) out.size.toLong() else payload.size.toLong()
        out.writeUInt(layout.lengthOffset, layout.lengthWidth, len, layout.bigEndian)
        layout.typeOffset?.let { out.writeUInt(it, layout.typeWidth, type.toLong(), layout.bigEndian) }
        System.arraycopy(payload, 0, out, layout.headerSize, payload.size)
        return out
    }

    override fun reset() = acc.clear()
}
