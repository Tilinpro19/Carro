package com.carro.qdlink.core.protocol

import com.carro.qdlink.core.transport.TransportChannel
import com.carro.qdlink.core.transport.TransportState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeTransport : TransportChannel {
    override val state = MutableStateFlow<TransportState>(TransportState.Idle)
    override val incoming = MutableSharedFlow<ByteArray>()
    val sent = mutableListOf<ByteArray>()
    override fun open() { state.value = TransportState.Connected("fake") }
    override suspend fun send(data: ByteArray) { sent += data }
    override fun close(reason: String?) { state.value = TransportState.Closed(reason) }
}

@OptIn(ExperimentalCoroutinesApi::class)
class QdLinkSessionManagerTest {

    private val jsonCodec = LengthPrefixedCodec(FrameLayout.JSON_5A5A, LengthPrefixedCodec.Kind.JSON)
    private val binCodec = LengthPrefixedCodec(FrameLayout.BIN_512, LengthPrefixedCodec.Kind.BIN)

    private fun TestScope.newSession(t: FakeTransport, cfg: SessionConfig = SessionConfig()) =
        QdLinkSessionManager(
            transport = t,
            initialCaps = DisplayCapabilities(1280, 720, 160, 30, true),
            scope = backgroundScope,
            config = cfg,
            clock = { testScheduler.currentTime },
        )

    @Test fun jsonHandshakeActivatesAndSendsHeartbeats() = runTest {
        val t = FakeTransport()
        val s = newSession(t)
        s.start(); runCurrent()
        assertEquals(SessionState.Detecting, s.state.value)

        t.incoming.emit(jsonCodec.encode(QdLinkFrame.Json("""{"cmd":"capability","width":1920,"height":720}""")))
        runCurrent()

        val st = s.state.value
        assertTrue("state=$st", st is SessionState.Active)
        assertEquals(1920, (st as SessionState.Active).caps.width)
        assertEquals(1, t.sent.size)
        val reply = (jsonCodec.decode(t.sent[0]).single() as QdLinkFrame.Json).json
        assertEquals("capability_ack", JsonDialect.field(reply, "cmd"))
        assertEquals("1920", JsonDialect.field(reply, "width"))

        advanceTimeBy(2_050)
        // 1 respuesta + 4 heartbeats (500, 1000, 1500, 2000 ms)
        assertEquals(5, t.sent.size)
        val hb = (jsonCodec.decode(t.sent.last()).single() as QdLinkFrame.Json).json
        assertEquals("heartbeat", JsonDialect.field(hb, "cmd"))
    }

    @Test fun binHandshakeWithSplitChunks() = runTest {
        val t = FakeTransport()
        val s = newSession(t)
        s.start(); runCurrent()
        val req = binCodec.encode(QdLinkFrame.Bin(0x0001, ByteArray(0)))
        t.incoming.emit(req.copyOfRange(0, 3)) // magic partido: aún no se puede detectar
        t.incoming.emit(req.copyOfRange(3, 300))
        t.incoming.emit(req.copyOfRange(300, req.size))
        runCurrent()
        assertTrue(s.state.value is SessionState.Active)
        val reply = binCodec.decode(t.sent.single()).single() as QdLinkFrame.Bin
        assertEquals(0x0002, reply.type)
        assertEquals(20, reply.payload.size)
    }

    @Test fun transportCloseStopsHeartbeat() = runTest {
        val t = FakeTransport()
        val s = newSession(t)
        s.start(); runCurrent()
        t.incoming.emit(jsonCodec.encode(QdLinkFrame.Json("""{"cmd":"capability"}""")))
        runCurrent()
        t.close("unplugged"); runCurrent()
        assertEquals(SessionState.Closed("unplugged"), s.state.value)
        val before = t.sent.size
        advanceTimeBy(5_000)
        assertEquals(before, t.sent.size)
    }

    @Test fun forcedVariantSkipsDetection() = runTest {
        val t = FakeTransport()
        val s = newSession(t, SessionConfig(forcedVariant = DialectDetector.Variant.JSON_5A5A))
        s.start(); runCurrent()
        assertEquals(SessionState.Handshaking("JSON_5A5A"), s.state.value)
    }
}
