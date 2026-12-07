package com.carro.qdlink.core.protocol

/**
 * Dialecto `5A5A` + JSON.
 *
 * ⚠️ Claves, valores de comando y el formato del canal de video son PLACEHOLDERS.
 * Ajústalos tras capturar el tráfico real. Se usa un extractor mínimo por regex para no
 * depender de org.json (no disponible en tests JVM).
 */
class JsonDialect(
    private val layout: FrameLayout = FrameLayout.JSON_5A5A,
    private val keys: Keys = Keys(),
    /** Framing del canal de video binario (hipótesis: mismo magic, longitud u32 BE). */
    videoLayout: FrameLayout = FrameLayout(
        magic = byteArrayOf(0x5A, 0x5B),
        headerSize = 15, // magic(2) | len u32 BE | pts u64 BE | flags u8
        lengthOffset = 2, lengthWidth = 4,
        typeOffset = null,
        bigEndian = true,
    ),
) : QdLinkDialect {

    data class Keys(
        val command: String = "cmd",
        val capabilityRequest: String = "capability",
        val capabilityResponse: String = "capability_ack",
        val heartbeat: String = "heartbeat",
        val touch: String = "touch",
        val keyFrameRequest: String = "request_idr",
        val videoStart: String = "video_start",
        val videoStop: String = "video_stop",
        val hello: String? = null,
        val width: String = "width",
        val height: String = "height",
        val touchMaxX: String = "touch_max_x",
        val touchMaxY: String = "touch_max_y",
        val action: String = "action",
        val x: String = "x",
        val y: String = "y",
        val pointerId: String = "id",
    )

    override val name = "JSON_5A5A"
    override val codec: FrameCodec = LengthPrefixedCodec(layout, LengthPrefixedCodec.Kind.JSON, name)
    private val video = videoLayout

    override fun interpret(frame: QdLinkFrame): InboundMessage {
        if (frame !is QdLinkFrame.Json) return InboundMessage.Other(frame)
        val j = frame.json
        return when (field(j, keys.command)) {
            keys.capabilityRequest -> InboundMessage.CapabilityRequest(
                hostWidth = int(j, keys.width),
                hostHeight = int(j, keys.height),
                touchMaxX = int(j, keys.touchMaxX),
                touchMaxY = int(j, keys.touchMaxY),
            )
            keys.heartbeat -> InboundMessage.Heartbeat
            keys.keyFrameRequest -> InboundMessage.KeyFrameRequest
            keys.videoStart -> InboundMessage.VideoControl(true)
            keys.videoStop -> InboundMessage.VideoControl(false)
            keys.touch -> {
                val x = int(j, keys.x)
                val y = int(j, keys.y)
                val action = when (field(j, keys.action)?.lowercase()) {
                    "down", "0" -> TouchAction.DOWN
                    "up", "1" -> TouchAction.UP
                    "move", "2" -> TouchAction.MOVE
                    "cancel", "3" -> TouchAction.CANCEL
                    else -> null
                }
                if (x == null || y == null || action == null) InboundMessage.Other(frame)
                else InboundMessage.Touch(action, int(j, keys.pointerId) ?: 0, x, y)
            }
            else -> InboundMessage.Other(frame)
        }
    }

    override fun hello(caps: DisplayCapabilities) = keys.hello?.let { obj(it, caps) }

    override fun capabilityResponse(caps: DisplayCapabilities) = obj(keys.capabilityResponse, caps)

    override fun heartbeat() = QdLinkFrame.Json("""{"${keys.command}":"${keys.heartbeat}"}""")

    override fun encodeVideo(annexB: ByteArray, ptsUs: Long, keyFrame: Boolean): ByteArray {
        val out = ByteArray(video.headerSize + annexB.size)
        System.arraycopy(video.magic, 0, out, 0, video.magic.size)
        out.writeUInt(video.lengthOffset, video.lengthWidth, annexB.size.toLong(), true)
        out.writeUInt(6, 4, (ptsUs ushr 32) and 0xFFFFFFFFL, true)
        out.writeUInt(10, 4, ptsUs and 0xFFFFFFFFL, true)
        out[14] = if (keyFrame) 1 else 0
        System.arraycopy(annexB, 0, out, video.headerSize, annexB.size)
        return out
    }

    private fun obj(cmd: String, c: DisplayCapabilities) = QdLinkFrame.Json(
        """{"${keys.command}":"$cmd","${keys.width}":${c.width},"${keys.height}":${c.height},""" +
            """"dpi":${c.densityDpi},"fps":${c.fps},"codec":"h264","orientation":"${if (c.landscape) "landscape" else "portrait"}"}"""
    )

    private fun int(json: String, key: String) = field(json, key)?.toDoubleOrNull()?.toInt()

    companion object {
        /** Devuelve el valor (string o número) de una clave de primer nivel. */
        internal fun field(json: String, key: String): String? {
            val re = Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*(\"((?:[^\"\\\\]|\\\\.)*)\"|[-0-9.eE+]+|true|false|null)")
            val m = re.find(json) ?: return null
            return m.groups[2]?.value ?: m.groups[1]?.value
        }
    }
}
