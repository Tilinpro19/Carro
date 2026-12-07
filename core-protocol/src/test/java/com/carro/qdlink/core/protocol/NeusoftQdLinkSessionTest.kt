package com.carro.qdlink.core.protocol

import com.carro.qdlink.core.transport.TransportChannel
import com.carro.qdlink.core.transport.TransportState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList

class NeusoftQdLinkSessionTest {

    private class FakeTransport : TransportChannel {
        private val _state = MutableStateFlow<TransportState>(TransportState.Idle)
        override val state: StateFlow<TransportState> = _state
        private val _incoming = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
        override val incoming: Flow<ByteArray> = _incoming
        val sent = CopyOnWriteArrayList<ByteArray>()

        override fun open() {
            _state.value = TransportState.Connected("fake-aoa")
        }

        override suspend fun send(data: ByteArray) {
            sent.add(data)
        }

        override fun close(reason: String?) {
            _state.value = TransportState.Closed(reason)
        }

        suspend fun feed(bytes: ByteArray) {
            _incoming.emit(bytes)
        }
    }

    @Test
    fun oldBinHandshakeAndVideoAndTouch() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val transport = FakeTransport()
        val session = NeusoftQdLinkSession(
            transport = transport,
            deviceInfo = PhoneDeviceInfo(sdkInt = 34, phoneLong = 2400, phoneShort = 1080),
            scope = scope,
        )
        val touches = CopyOnWriteArrayList<InboundMessage.Touch>()
        val collectJob = scope.launch {
            session.inbound.collect { if (it is InboundMessage.Touch) touches.add(it) }
        }

        session.start()
        delay(50)

        // 1. Debe enviar AppStatus (!BIN, 512 bytes, big-endian, cmd=1, sdk=34) automáticamente.
        assertTrue("expected initial AppStatus packet", transport.sent.isNotEmpty())
        val appStatus = transport.sent.first()
        assertEquals(512, appStatus.size)
        assertEquals("!BIN", String(appStatus, 0, 4, StandardCharsets.US_ASCII))
        assertEquals(0, ByteBuffer.wrap(appStatus, 4, 4).int) // DT_CONTROL
        assertEquals(1, ByteBuffer.wrap(appStatus, 68, 4).int) // CMD_APP_STATUS
        assertEquals(34, ByteBuffer.wrap(appStatus, 76, 4).int) // sdk

        // 2. La radio responde CMD_VERSION (pantalla 1280x720)
        val ver = ByteArray(512)
        ByteBuffer.wrap(ver).apply {
            put('!'.code.toByte()).put('B'.code.toByte()).put('I'.code.toByte()).put('N'.code.toByte())
            putInt(NeusoftQdLinkSession.OLD_DT_CONTROL)
            putInt(512)
            putInt(512)
            putInt(64); putInt(128); putInt(128)
            putInt(NeusoftQdLinkSession.OLD_ACTION_REQUEST)
            putInt(68, NeusoftQdLinkSession.OLD_CMD_VERSION)
            putInt(128, 1280)
            putInt(132, 720)
        }
        transport.feed(ver)
        delay(50)
        assertTrue(session.state.value is SessionState.Handshaking)

        // 3. La radio manda DT_SCREEN + CMD_PLAY_STATUS=1
        val screen = ByteArray(512)
        ByteBuffer.wrap(screen).apply {
            put('!'.code.toByte()).put('B'.code.toByte()).put('I'.code.toByte()).put('N'.code.toByte())
            putInt(NeusoftQdLinkSession.OLD_DT_SCREEN)
            putInt(512)
            putInt(512)
            putInt(64); putInt(28); putInt(88); putInt(1)
            putInt(64, 1280); putInt(68, 720)
        }
        transport.feed(screen)

        val play = ByteArray(512)
        ByteBuffer.wrap(play).apply {
            put('!'.code.toByte()).put('B'.code.toByte()).put('I'.code.toByte()).put('N'.code.toByte())
            putInt(NeusoftQdLinkSession.OLD_DT_CONTROL)
            putInt(512)
            putInt(512)
            putInt(64); putInt(128); putInt(128)
            putInt(NeusoftQdLinkSession.OLD_ACTION_REQUEST)
            putInt(68, NeusoftQdLinkSession.OLD_CMD_PLAY_STATUS)
            putInt(72, 1)
        }
        transport.feed(play)
        delay(50)

        val st = session.state.value
        assertTrue("expected Active, got $st", st is SessionState.Active)
        assertEquals(1280, (st as SessionState.Active).caps.width)
        assertEquals(720, st.caps.height)

        // 4. Envío de video H.264 debe quedar alineado a 512 bytes
        val h264 = byteArrayOf(0, 0, 0, 1, 0x65, 0x11, 0x22)
        assertTrue(session.sendVideo(h264, 1000L, true))
        val videoPkt = transport.sent.last()
        assertEquals(0, videoPkt.size % 512)
        assertEquals(h264.size, ByteBuffer.wrap(videoPkt, 92, 4).int)

        // 5. Toque entrante (!BIN DT_TOUCH)
        val touch = ByteArray(512)
        ByteBuffer.wrap(touch).apply {
            put('!'.code.toByte()).put('B'.code.toByte()).put('I'.code.toByte()).put('N'.code.toByte())
            putInt(NeusoftQdLinkSession.OLD_DT_TOUCH)
            putInt(512)
            putShort(66, Short.MIN_VALUE) // 0x8000 = DOWN
            putShort(68, 320)
            putShort(70, 240)
        }
        transport.feed(touch)
        delay(30)
        assertEquals(1, touches.size)
        assertEquals(TouchAction.DOWN, touches[0].action)
        assertEquals(320, touches[0].x)
        assertEquals(240, touches[0].y)

        collectJob.cancel()
        session.stop()
        scope.cancel()
    }

    @Test
    fun new5a5aHandshakeReachesActive() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val transport = FakeTransport()
        val session = NeusoftQdLinkSession(
            transport = transport,
            deviceInfo = PhoneDeviceInfo(sdkInt = 34),
            scope = scope,
        )
        session.start()
        delay(30)

        transport.feed(
            NeusoftQdLinkSession.buildNewJsonPacket(
                NeusoftQdLinkSession.NEW_TYPE_CMD,
                """{"CMD":"CAR_INFO","PARA":{"CarWidth":1024,"CarHeight":600,"MirrorTypeReq":0}}""",
            )
        )
        transport.feed(
            NeusoftQdLinkSession.buildNewJsonPacket(
                NeusoftQdLinkSession.NEW_TYPE_CMD,
                """{"CMD":"VIDEO_ARGS","PARA":{"Width":1024,"Height":600,"FrameRate":30}}""",
            )
        )
        transport.feed(
            NeusoftQdLinkSession.buildNewJsonPacket(
                NeusoftQdLinkSession.NEW_TYPE_CMD,
                """{"CMD":"VIDEO_CTRL","PARA":{"PlayStatus":1}}""",
            )
        )
        delay(50)

        val st = session.state.value
        assertTrue("expected Active, got $st", st is SessionState.Active)
        assertEquals("5A5A+JSON", (st as SessionState.Active).dialect)
        assertEquals(1024, st.caps.width)
        assertEquals(600, st.caps.height)

        session.stop()
        scope.cancel()
    }

    @Test
    fun a6a6CreateAndParseRoundTrip() {
        val raw = NeusoftQdLinkSession.createA6A6("QDRIVE_ASSISTANT", "HUINFO", """{"D":0,"T":"i","V":1}""")
        val bytes = raw.toByteArray(StandardCharsets.UTF_8)
        val parsed = NeusoftQdLinkSession.parseA6A6(bytes, 0, bytes.size)
        assertNotNull(parsed)
        assertEquals("QDRIVE_ASSISTANT", parsed!!.appId)
        assertEquals("HUINFO", parsed.logicId)
        assertEquals(1, parsed.data.size)
    }
}
