package com.carro.qdlink.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DialectVideoAndTouchTest {

    @Test fun jsonParsesTouchAndControls() {
        val d = JsonDialect()
        val touch = d.interpret(QdLinkFrame.Json("""{"cmd":"touch","action":"down","x":120,"y":340,"id":2}"""))
        assertEquals(InboundMessage.Touch(TouchAction.DOWN, 2, 120, 340), touch)
        assertEquals(InboundMessage.KeyFrameRequest, d.interpret(QdLinkFrame.Json("""{"cmd":"request_idr"}""")))
        assertEquals(InboundMessage.VideoControl(false), d.interpret(QdLinkFrame.Json("""{"cmd":"video_stop"}""")))
        assertEquals(InboundMessage.VideoControl(true), d.interpret(QdLinkFrame.Json("""{"cmd":"video_start"}""")))

        val annexB = byteArrayOf(0, 0, 0, 1, 0x65, 1, 2, 3)
        val wire = d.encodeVideo(annexB, ptsUs = 123_456L, keyFrame = true)
        assertEquals(0x5A.toByte(), wire[0])
        assertEquals(0x5B.toByte(), wire[1])
        assertEquals(15 + annexB.size, wire.size)
        assertEquals(1.toByte(), wire[14])
    }

    @Test fun binParsesTouchAndEncodesVideo() {
        val d = BinDialect()
        val payload = ByteArray(16).apply {
            writeUInt(0, 4, 2, false) // MOVE
            writeUInt(4, 4, 800, false)
            writeUInt(8, 4, 400, false)
            writeUInt(12, 4, 1, false)
        }
        val msg = d.interpret(QdLinkFrame.Bin(0x0020, payload))
        assertEquals(InboundMessage.Touch(TouchAction.MOVE, 1, 800, 400), msg)

        val annexB = byteArrayOf(0, 0, 0, 1, 0x41, 9)
        val wire = d.encodeVideo(annexB, ptsUs = 999L, keyFrame = false)
        assertTrue(wire.size == 512 + 9 + annexB.size)
    }
}
