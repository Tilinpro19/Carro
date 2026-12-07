package com.carro.qdlink.core.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LengthPrefixedCodecTest {

    private val bin = LengthPrefixedCodec(FrameLayout.BIN_512, LengthPrefixedCodec.Kind.BIN)
    private val json = LengthPrefixedCodec(FrameLayout.JSON_5A5A, LengthPrefixedCodec.Kind.JSON)

    @Test fun binRoundTrip() {
        val payload = ByteArray(100) { it.toByte() }
        val bytes = bin.encode(QdLinkFrame.Bin(0x42, payload))
        assertEquals(512 + 100, bytes.size)
        assertEquals("!BIN", String(bytes, 0, 4, Charsets.US_ASCII))
        val frames = bin.decode(bytes)
        assertEquals(1, frames.size)
        val f = frames[0] as QdLinkFrame.Bin
        assertEquals(0x42, f.type)
        assertArrayEquals(payload, f.payload)
    }

    @Test fun binReassemblesAcrossChunks() {
        val bytes = bin.encode(QdLinkFrame.Bin(7, ByteArray(3000) { 1 }))
        val out = mutableListOf<QdLinkFrame>()
        bytes.toList().chunked(333).forEach { out += bin.decode(it.toByteArray()) }
        assertEquals(1, out.size)
        assertEquals(3000, (out[0] as QdLinkFrame.Bin).payload.size)
    }

    @Test fun jsonRoundTripAndMultipleFramesInOneChunk() {
        val a = json.encode(QdLinkFrame.Json("""{"cmd":"a"}"""))
        val b = json.encode(QdLinkFrame.Json("""{"cmd":"b"}"""))
        assertEquals(0x5A.toByte(), a[0]); assertEquals(0x5A.toByte(), a[1])
        val frames = json.decode(a + b)
        assertEquals(listOf(QdLinkFrame.Json("""{"cmd":"a"}"""), QdLinkFrame.Json("""{"cmd":"b"}""")), frames)
    }

    @Test fun resyncsAfterGarbage() {
        val good = json.encode(QdLinkFrame.Json("{}"))
        val frames = json.decode(byteArrayOf(1, 2, 3) + good)
        assertTrue(frames[0] is QdLinkFrame.Unknown)
        assertEquals(3, (frames[0] as QdLinkFrame.Unknown).raw.size)
        assertEquals(QdLinkFrame.Json("{}"), frames[1])
    }

    @Test fun keepsPartialMagicAtEnd() {
        val good = json.encode(QdLinkFrame.Json("{}"))
        assertTrue(json.decode(byteArrayOf(9) + good.copyOf(1)).all { it is QdLinkFrame.Unknown })
        assertEquals(listOf(QdLinkFrame.Json("{}")), json.decode(good.copyOfRange(1, good.size)))
    }

    @Test fun detector() {
        assertEquals(DialectDetector.Variant.BIN_512, DialectDetector.detect("!BIN....".toByteArray()))
        assertEquals(DialectDetector.Variant.JSON_5A5A, DialectDetector.detect(byteArrayOf(0x5A, 0x5A, 0)))
        assertNull(DialectDetector.detect(byteArrayOf(0x5A)))
    }

    @Test fun jsonFieldExtractor() {
        val j = """{"cmd":"capability","width":1920, "height" : 720,"s":"a\"b"}"""
        assertEquals("capability", JsonDialect.field(j, "cmd"))
        assertEquals("1920", JsonDialect.field(j, "width"))
        assertEquals("720", JsonDialect.field(j, "height"))
        assertEquals("a\\\"b", JsonDialect.field(j, "s"))
        assertNull(JsonDialect.field(j, "missing"))
    }
}
