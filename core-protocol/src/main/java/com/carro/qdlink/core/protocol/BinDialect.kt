package com.carro.qdlink.core.protocol

/**
 * Dialecto `!BIN` (cabecera binaria de 512 bytes).
 *
 * ⚠️ Los códigos de mensaje y la disposición de los payloads son PLACEHOLDERS.
 * Sustitúyelos por los observados en el sniffer (sólo hay que tocar [Types] y los parsers).
 */
class BinDialect(
    layout: FrameLayout = FrameLayout.BIN_512,
    private val types: Types = Types(),
) : QdLinkDialect {

    data class Types(
        val capabilityRequest: Int = 0x0001,
        val capabilityResponse: Int = 0x0002,
        val heartbeat: Int = 0x0003,
        val videoFrame: Int = 0x0010,
        val keyFrameRequest: Int = 0x0011,
        val videoStart: Int = 0x0012,
        val videoStop: Int = 0x0013,
        val touch: Int = 0x0020,
        /** Tipo de "hello" iniciado por el teléfono; null = esperar a la radio. */
        val hello: Int? = null,
    )

    override val name = "BIN_512"
    override val codec: FrameCodec = LengthPrefixedCodec(layout, LengthPrefixedCodec.Kind.BIN, name)

    override fun interpret(frame: QdLinkFrame): InboundMessage {
        if (frame !is QdLinkFrame.Bin) return InboundMessage.Other(frame)
        val p = frame.payload
        return when (frame.type) {
            // Hipótesis: width u32 | height u32 | touchMaxX u32 | touchMaxY u32 (LE, opcionales).
            types.capabilityRequest -> InboundMessage.CapabilityRequest(
                hostWidth = p.u32leOrNull(0),
                hostHeight = p.u32leOrNull(4),
                touchMaxX = p.u32leOrNull(8),
                touchMaxY = p.u32leOrNull(12),
            )
            types.heartbeat -> InboundMessage.Heartbeat
            types.keyFrameRequest -> InboundMessage.KeyFrameRequest
            types.videoStart -> InboundMessage.VideoControl(true)
            types.videoStop -> InboundMessage.VideoControl(false)
            // Hipótesis: action u32 (0=down,1=up,2=move,3=cancel) | x u32 | y u32 | pointerId u32.
            types.touch -> if (p.size >= 12) {
                val action = when (p.u32le(0)) {
                    0 -> TouchAction.DOWN
                    1 -> TouchAction.UP
                    2 -> TouchAction.MOVE
                    else -> TouchAction.CANCEL
                }
                InboundMessage.Touch(action, p.u32leOrNull(12) ?: 0, p.u32le(4), p.u32le(8))
            } else InboundMessage.Other(frame)
            else -> InboundMessage.Other(frame)
        }
    }

    override fun hello(caps: DisplayCapabilities) =
        types.hello?.let { QdLinkFrame.Bin(it, capsPayload(caps)) }

    override fun capabilityResponse(caps: DisplayCapabilities) =
        QdLinkFrame.Bin(types.capabilityResponse, capsPayload(caps))

    override fun heartbeat() = QdLinkFrame.Bin(types.heartbeat, ByteArray(0))

    /** Hipótesis: ptsUs u64 LE | flags u8 (bit0=keyframe) | Annex-B. */
    override fun encodeVideo(annexB: ByteArray, ptsUs: Long, keyFrame: Boolean): ByteArray {
        val payload = ByteArray(9 + annexB.size)
        payload.writeUInt(0, 4, ptsUs and 0xFFFFFFFFL, false)
        payload.writeUInt(4, 4, (ptsUs ushr 32) and 0xFFFFFFFFL, false)
        payload[8] = if (keyFrame) 1 else 0
        System.arraycopy(annexB, 0, payload, 9, annexB.size)
        return codec.encode(QdLinkFrame.Bin(types.videoFrame, payload))
    }

    /** width | height | dpi | fps | orientation(0=landscape) — u32 LE cada uno (hipótesis). */
    private fun capsPayload(c: DisplayCapabilities): ByteArray {
        val out = ByteArray(20)
        out.writeUInt(0, 4, c.width.toLong(), false)
        out.writeUInt(4, 4, c.height.toLong(), false)
        out.writeUInt(8, 4, c.densityDpi.toLong(), false)
        out.writeUInt(12, 4, c.fps.toLong(), false)
        out.writeUInt(16, 4, if (c.landscape) 0 else 1, false)
        return out
    }

    private fun ByteArray.u32le(o: Int): Int =
        (this[o].toInt() and 0xFF) or ((this[o + 1].toInt() and 0xFF) shl 8) or
            ((this[o + 2].toInt() and 0xFF) shl 16) or ((this[o + 3].toInt() and 0xFF) shl 24)

    private fun ByteArray.u32leOrNull(o: Int): Int? =
        if (size >= o + 4) u32le(o).takeIf { it > 0 } else null
}
