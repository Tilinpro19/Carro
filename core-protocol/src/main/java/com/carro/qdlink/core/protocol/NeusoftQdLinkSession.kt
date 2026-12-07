package com.carro.qdlink.core.protocol

import com.carro.qdlink.core.transport.TransportChannel
import com.carro.qdlink.core.transport.TransportState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Geometría de pantalla informada a la radio Neusoft QDLink.
 */
data class PhoneDisplayGeometry(
    val phoneLong: Int = 2400,
    val phoneShort: Int = 1080,
    val inAppWidth: Int = 1280,
    val inAppHeight: Int = 720,
    val outAppWidth: Int = 1280,
    val outAppHeight: Int = 720,
) {
    companion object {
        fun compute(phoneLong: Int, phoneShort: Int, carW: Int, carH: Int): PhoneDisplayGeometry {
            val inW = even(carW.coerceAtLeast(320))
            val inH = even(carH.coerceAtLeast(240))
            if (carW <= carH) {
                return PhoneDisplayGeometry(phoneLong, phoneShort, inW, inH, inW, inH)
            }
            val carRatio = carW.toFloat() / carH.toFloat()
            val phoneRatio = phoneLong.toFloat() / phoneShort.coerceAtLeast(1).toFloat()
            val (outW, outH) = if (carRatio > phoneRatio) {
                (inH * phoneRatio).toInt() to inH
            } else {
                inW to (inW / phoneRatio).toInt()
            }
            return PhoneDisplayGeometry(phoneLong, phoneShort, inW, inH, even(outW), even(outH))
        }

        private fun even(v: Int): Int = if (v % 2 != 0) v + 1 else v
    }
}

/** Información del teléfono que se envía en el handshake Neusoft QDLink. */
data class PhoneDeviceInfo(
    val sdkInt: Int = 34,
    val phoneLong: Int = 2400,
    val phoneShort: Int = 1080,
    val brand: String = "Android",
    val model: String = "Phone",
    val uuid: String = "00000000-0000-0000-0000-000000000001",
    val btAddress: String = "00:00:00:00:00:00",
)

/**
 * Motor real del protocolo Neusoft QDriveLink / QDLink sobre USB AOA (y TCP de pruebas):
 *
 * - Soporta ambos protocolos reales:
 *   1. `!BIN` (bloques big-endian de 512 bytes + capa de aplicación `A6A6` con CRC16).
 *   2. `5A5A` (cabecera ASCII `"5A5A"` de 16 bytes big-endian + comandos JSON, rellenado a 512 bytes).
 * - Envía automáticamente `AppStatus` (`!BIN`, `cmd=1`, `sdk`) al conectar y cada 3 s mientras
 *   la radio no responda (las radios Neusoft/Geely esperan este paquete inicial para despertar).
 */
class NeusoftQdLinkSession(
    private val transport: TransportChannel,
    private val deviceInfo: PhoneDeviceInfo,
    private val scope: CoroutineScope,
    private val forcedVariant: DialectDetector.Variant? = null,
) {
    enum class Proto { UNKNOWN, BIN_OLD, JSON_5A5A }

    private data class VideoParams(
        var width: Int = 800,
        var height: Int = 480,
        var angle: Int = 90,
        var orientation: Int = 1,
        var encodingType: Int = 3,
        var frameRate: Int = 24,
        var bitRate: Int = 0,
        var frameInterval: Int = 4,
        var appCapture: Int = 1,
        var phoneWidth: Int = 2400,
        var phoneHeight: Int = 1080,
        var frameWidth: Int = 0,
        var frameHeight: Int = 0,
    )

    private val _state = MutableStateFlow<SessionState>(SessionState.Idle)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<SessionEvent>(extraBufferCapacity = 512)
    val events: SharedFlow<SessionEvent> = _events.asSharedFlow()

    private val _inbound = MutableSharedFlow<InboundMessage>(extraBufferCapacity = 512)
    val inbound: SharedFlow<InboundMessage> = _inbound.asSharedFlow()

    private val lock = Mutex()
    private val jobs = mutableListOf<Job>()
    private var tickJob: Job? = null
    private var legalJob: Job? = null

    private var proto: Proto = Proto.UNKNOWN
    private val acc = ByteAccumulator(16 * 1024)
    private var screenReq: ByteArray? = null
    private var carWidth: Int = 800
    private var carHeight: Int = 480
    private var geometry: PhoneDisplayGeometry? = null
    private val video = VideoParams()
    private var appStatusSent = 0
    private var heartbeatsReceived = 0
    private var newLegalWatch = false
    @Volatile private var videoRunning = false

    private val videoFrames = AtomicLong()
    private val videoBytes = AtomicLong()

    fun videoStats(): Pair<Long, Long> = videoFrames.get() to videoBytes.get()

    fun start() {
        check(_state.value == SessionState.Idle) { "session already started" }
        _state.value = SessionState.Connecting
        jobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            transport.incoming.collect { onChunk(it) }
        }
        jobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            transport.state.collect { onTransportState(it) }
        }
        transport.open()
    }

    fun stop(reason: String = "stopped") {
        transport.close(reason)
        shutdown(reason)
    }

    /** Envía manualmente el paquete inicial AppStatus (!BIN) o HEARTBEAT (5A5A). */
    suspend fun sendProbe(): Boolean {
        val p = lock.withLock { proto }
        return if (p == Proto.JSON_5A5A || forcedVariant == DialectDetector.Variant.JSON_5A5A) {
            info("→ radio: HEARTBEAT (5A5A)")
            sendRaw(buildNewJsonPacket(NEW_TYPE_CMD, """{"CMD":"HEARTBEAT"}"""))
        } else {
            appStatusSent++
            info("→ radio: AppStatus (!BIN cmd=1, sdk=${deviceInfo.sdkInt}), intento #$appStatusSent")
            sendRaw(buildOldAppStatus(deviceInfo.sdkInt))
        }
    }

    /** Empaqueta y envía un frame H.264 Annex-B en el formato real de la radio activa. */
    suspend fun sendVideo(annexB: ByteArray, ptsUs: Long, keyFrame: Boolean): Boolean {
        if (!videoRunning && _state.value !is SessionState.Active) return false
        val wire = lock.withLock {
            when (proto) {
                Proto.JSON_5A5A -> buildNewVideoPacket(video, annexB)
                else -> {
                    val req = screenReq ?: ByteArray(BLOCK).also { applyOldScreenDefaults(it) }
                    buildOldVideoPacket(req, video, annexB)
                }
            }
        }
        return try {
            transport.send(wire)
            videoFrames.incrementAndGet()
            videoBytes.addAndGet(wire.size.toLong())
            true
        } catch (t: Throwable) {
            _events.tryEmit(SessionEvent.Error("error enviando video: ${t.message}", t))
            false
        }
    }

    fun updateEncodedFrameSize(width: Int, height: Int) {
        video.frameWidth = width
        video.frameHeight = height
    }

    private suspend fun onTransportState(s: TransportState) {
        when (s) {
            is TransportState.Connected -> {
                info("transporte conectado: ${s.description}")
                _state.value = SessionState.Detecting
                startTickLoop()
            }
            is TransportState.Closed -> shutdown(s.reason)
            else -> Unit
        }
    }

    private fun startTickLoop() {
        tickJob?.cancel()
        tickJob = scope.launch {
            var silentWarned = false
            val startedAt = System.nanoTime() / 1_000_000L
            while (isActive) {
                val p = lock.withLock { proto }
                var nextDelayMs = 3_000L
                when {
                    p == Proto.JSON_5A5A -> {
                        sendRaw(buildNewJsonPacket(NEW_TYPE_CMD, """{"CMD":"HEARTBEAT"}"""))
                    }
                    p == Proto.UNKNOWN -> {
                        val elapsedMs = (System.nanoTime() / 1_000_000L) - startedAt
                        if (!silentWarned && elapsedMs >= 5_000L) {
                            silentWarned = true
                            info("⚠ la radio no responde tras 5 s (¿está en radio normal?). Abre QDLink en la pantalla del carro o reconecta el cable tras 3 s; sigo esperando en segundo plano.")
                        }
                        if (forcedVariant == DialectDetector.Variant.JSON_5A5A) {
                            appStatusSent++
                            if (appStatusSent == 1 || appStatusSent % 5 == 0) {
                                info("→ radio: HEARTBEAT inicial (5A5A), intento #$appStatusSent")
                            }
                            sendRaw(buildNewJsonPacket(NEW_TYPE_CMD, """{"CMD":"HEARTBEAT"}"""))
                        } else if (forcedVariant == DialectDetector.Variant.BIN_512) {
                            appStatusSent++
                            if (appStatusSent == 1 || appStatusSent % 5 == 0) {
                                info("→ radio: AppStatus (!BIN cmd=1, sdk=${deviceInfo.sdkInt}), intento #$appStatusSent")
                            }
                            sendRaw(buildOldAppStatus(deviceInfo.sdkInt))
                        } else {
                            // Modo Auto: alterna !BIN AppStatus y 5A5A HEARTBEAT para despertar ambos tipos de radio.
                            appStatusSent++
                            if (appStatusSent % 2 == 1) {
                                if (appStatusSent == 1 || appStatusSent % 5 == 0) {
                                    info("→ radio: AppStatus (!BIN cmd=1, sdk=${deviceInfo.sdkInt}), intento #$appStatusSent")
                                }
                                sendRaw(buildOldAppStatus(deviceInfo.sdkInt))
                            } else {
                                if (appStatusSent == 2) {
                                    info("→ radio: probando HEARTBEAT (5A5A), intento #$appStatusSent")
                                }
                                sendRaw(buildNewJsonPacket(NEW_TYPE_CMD, """{"CMD":"HEARTBEAT"}"""))
                            }
                        }
                        if (silentWarned) nextDelayMs = 8_000L
                    }
                }
                delay(nextDelayMs)
            }
        }
    }

    private suspend fun onChunk(chunk: ByteArray) = lock.withLock {
        acc.append(chunk)
        parseBuffer()
    }

    private suspend fun parseBuffer() {
        while (true) {
            val all = acc.copy(0, acc.size)
            val start = findMagic(all, 0, all.size)
            if (start < 0) {
                val keep = minOf(3, all.size)
                val skip = all.size - keep
                if (skip > 0) {
                    if (all.take(skip).any { it != 0.toByte() }) {
                        info("← radio: omitidos $skip bytes fuera de trama (${hexPreview(all, 0, skip, 24)})")
                    }
                    acc.consume(skip)
                }
                return
            }
            if (start > 0) {
                if (all.take(start).any { it != 0.toByte() }) {
                    info("← radio: omitidos $start bytes previos (${hexPreview(all, 0, start, 24)})")
                }
                acc.consume(start)
            }
            if (acc.size < 16) return

            val head = acc.copy(0, 16)
            if (head[0] == '5'.code.toByte()) {
                val total = i32be(head, 4)
                if (total < NEW_HEADER || total > MAX_PACKET) {
                    info("← radio: paquete 5A5A con tamaño inválido $total")
                    acc.consume(4)
                    continue
                }
                if (acc.size < total) return
                val pkt = acc.copy(0, total)
                acc.consume(total)
                setProto(Proto.JSON_5A5A)
                handleNew(pkt)
            } else {
                var total = i32be(head, 8)
                if (total < BLOCK || total > MAX_PACKET) total = BLOCK
                if (acc.size < total) return
                val pkt = acc.copy(0, total)
                acc.consume(total)
                setProto(Proto.BIN_OLD)
                handleOld(pkt)
            }
        }
    }

    private fun setProto(p: Proto) {
        if (proto == p) return
        proto = p
        val label = if (p == Proto.JSON_5A5A) "5A5A+JSON" else "!BIN"
        _state.value = SessionState.Handshaking(label)
        info("✔ protocolo detectado: $label")
    }

    // ==================== PROTOCOLO !BIN (512-byte big-endian) ====================

    private suspend fun handleOld(pkt: ByteArray) {
        val dataType = i32be(pkt, 4)
        val action = i32be(pkt, 28)
        when (dataType) {
            OLD_DT_CONTROL -> {
                val cmd = i32be(pkt, 68)
                val value = i32be(pkt, 72)
                if (cmd == OLD_CMD_HEARTBEAT) {
                    if (heartbeatsReceived++ % 20 == 0) {
                        info("← radio: heartbeat (!BIN cmd=10, #$heartbeatsReceived)")
                    }
                    if (value == 1) sendRaw(buildOldReply(pkt, copyValue = true, 1))
                    _inbound.tryEmit(InboundMessage.Heartbeat)
                    return
                }
                if (cmd == OLD_CMD_KEY_FRAME && action == OLD_ACTION_REQUEST) {
                    info("← radio: solicitud de keyframe (!BIN cmd=17)")
                    _inbound.tryEmit(InboundMessage.KeyFrameRequest)
                    return
                }
                info("← radio: !BIN control action=$action cmd=$cmd value=$value")
                if (action != OLD_ACTION_REQUEST) return
                onOldCommand(pkt, cmd, value)
            }
            OLD_DT_SCREEN -> onOldScreen(pkt, action)
            OLD_DT_TOUCH -> {
                val act = i16be(pkt, 66)
                val x = i16be(pkt, 68).toInt()
                val y = i16be(pkt, 70).toInt()
                val touchAction = when (act) {
                    Short.MIN_VALUE -> TouchAction.DOWN
                    (Short.MIN_VALUE + 1).toShort() -> TouchAction.MOVE
                    else -> TouchAction.UP
                }
                val fingerId = if (pkt.size >= 76 && i16be(pkt, 72) == 1.toShort()) {
                    i16be(pkt, 74).toInt() and 0xFFFF
                } else 0
                _inbound.tryEmit(InboundMessage.Touch(touchAction, fingerId, x, y))
            }
            OLD_DT_HU_MSG -> onOldAppPacket(pkt, action)
            else -> info("← radio: !BIN dataType=$dataType action=$action (${pkt.size} bytes)")
        }
    }

    private suspend fun onOldCommand(pkt: ByteArray, cmd: Int, value: Int) {
        when (cmd) {
            OLD_CMD_VERSION -> {
                val carType = asciiTrim(pkt, 72, 32)
                val w = i32be(pkt, 128)
                val h = i32be(pkt, 132)
                carWidth = if (w > 0) w else 800
                carHeight = if (h > 0) h else 480
                val geom = PhoneDisplayGeometry.compute(deviceInfo.phoneLong, deviceInfo.phoneShort, carWidth, carHeight)
                geometry = geom
                info("✔ radio '$carType' pantalla ${carWidth}×${carHeight}")
                sendRaw(
                    buildOldReply(
                        pkt, copyValue = false,
                        deviceInfo.sdkInt, geom.phoneLong, geom.phoneShort, geom.outAppWidth, geom.outAppHeight,
                    )
                )
                info("→ radio: versión teléfono + geometría ${geom.outAppWidth}×${geom.outAppHeight}")
                sendRaw(buildOldUpgradeStatus())
                info("→ radio: upgradeStatus (cmd=13, value=5)")
            }
            OLD_CMD_LAND_MODE -> {
                sendRaw(buildOldReply(pkt, copyValue = true, value, 2))
                info("→ radio: orientación aceptada ($value)")
            }
            OLD_CMD_MIRROR_SUPPORT -> {
                val reply = buildOldReply(pkt, copyValue = false, 1)
                scheduleLater(300) { sendOldApp("phoneready") }
                scheduleLater(600) { sendOldApp("phonereadynew") }
                scheduleLater(1000) {
                    sendRaw(reply)
                    info("→ radio: mirroring soportado (cmd=16 → 1)")
                }
            }
            OLD_CMD_PLAY_STATUS -> {
                if (value == 1) {
                    info("✔ radio autorizó reproducción de video (PLAY_STATUS=1)")
                    activateVideo()
                } else {
                    info("radio pausó video (PLAY_STATUS=$value)")
                    deactivateVideo()
                }
            }
        }
    }

    private suspend fun onOldScreen(pkt: ByteArray, action: Int) {
        if (action == OLD_SCREEN_ACTION_ARGS) {
            video.frameRate = i32be(pkt, 64).takeIf { it > 0 } ?: video.frameRate
            video.bitRate = i32be(pkt, 68).takeIf { it > 0 } ?: video.bitRate
            video.frameInterval = i32be(pkt, 72).takeIf { it > 0 } ?: video.frameInterval
            info("← radio: parámetros video (!BIN action=18): ${video.frameRate} fps, ${video.bitRate} bps")
            return
        }
        val req = pkt.copyOf(BLOCK)
        applyOldScreenDefaults(req)
        screenReq = req
        val w = i32be(pkt, 64)
        val h = i32be(pkt, 68)
        val enc = i32be(pkt, 80)
        val fps = i32be(pkt, 180)
        val bitRate = i32be(pkt, 184)
        val interval = i32be(pkt, 188)
        video.width = if (w > 0) w else carWidth
        video.height = if (h > 0) h else carHeight
        video.encodingType = if (enc > 0) enc else 3
        video.frameRate = if (fps > 0) fps else 24
        video.bitRate = if (bitRate > 0) bitRate else video.width * video.height * 3
        video.frameInterval = if (interval > 0) interval else 4
        info("← radio: solicitud pantalla ${video.width}×${video.height} (${video.frameRate} fps)")
        sendRaw(buildOldSpeechArgs())
        info("→ radio: parámetros micrófono (!BIN tipo 12)")
    }

    private suspend fun onOldAppPacket(pkt: ByteArray, action: Int) {
        if (action != OLD_ACTION_REQUEST) return
        val size = i32be(pkt, 64)
        if (size <= 0 || BLOCK + size > pkt.size) return
        val msg = parseA6A6(pkt, BLOCK, size) ?: return
        info("← radio [A6A6] ${msg.logicId}")
        when (msg.logicId) {
            "BTADDRESS" -> sendOldApp("BTADDRESS", a6UnitString(deviceInfo.btAddress))
            "HUINFO" -> {
                val raw = msg.data.firstOrNull().orEmpty()
                val legalWatch = raw.contains("\"legal_app_watch\":1") || raw.contains("\\\"legal_app_watch\\\":1")
                scheduleLater(500) {
                    sendOldApp("phoneinitok")
                    sendOldApp("NEEDUPGRADE", a6UnitInt(1))
                    if (legalWatch) {
                        info("radio requiere LEGAL_APP_ON periódico (1 s)")
                        startOldLegalTimer()
                    }
                }
            }
            "CARBTADDRESS" -> sendOldApp("COMPARE_OK")
            "BT_AUTO_CONNECTED" -> sendOldApp("BT_AUTO_CONNECTED", a6Tuple("(is)", a6UnitInt(2), a6UnitString("")))
            "ASSISTANT-04" -> {
                val ver = extractJsonVString(msg.data.firstOrNull().orEmpty()) ?: ""
                sendOldApp("SUBAPP_PKGMD5", a6Tuple("(sss)", a6UnitString(ver), a6UnitString(""), a6UnitString("")))
            }
        }
    }

    private suspend fun sendOldApp(logicId: String, vararg data: String) {
        val text = createA6A6(PHONE_APP_ID, logicId, *data)
        info("→ radio [A6A6] $logicId")
        sendRaw(buildOldAppPacket(text))
    }

    private fun startOldLegalTimer() {
        if (legalJob?.isActive == true) return
        val pkt = buildOldAppPacket(createA6A6(PHONE_APP_ID, "LEGAL_APP_ON", a6UnitInt(1)))
        legalJob = scope.launch {
            while (isActive) {
                delay(1_000)
                if (!sendRaw(pkt)) break
            }
        }
    }

    // ==================== PROTOCOLO 5A5A + JSON ====================

    private suspend fun handleNew(pkt: ByteArray) {
        val ext = i16be(pkt, 8).toInt() and 0xFFFF
        val msgType = pkt[10].toInt() and 0xFF
        val fmt = pkt[13].toInt() and 0xFF
        val bodyOff = NEW_HEADER + ext
        val bodyLen = pkt.size - bodyOff
        if (bodyLen < 0) return

        when (msgType) {
            NEW_TYPE_CMD -> if (fmt == NEW_FORMAT_JSON) {
                val json = String(pkt, bodyOff, bodyLen, StandardCharsets.UTF_8).trim()
                onNewCommand(json)
            }
            NEW_TYPE_TOUCH -> onNewTouch(pkt, bodyOff, bodyLen)
            else -> info("← radio: 5A5A tipo=$msgType fmt=$fmt (${pkt.size} bytes)")
        }
    }

    private suspend fun onNewCommand(json: String) {
        val cmd = JsonDialect.field(json, "CMD") ?: return
        if (cmd == "HEARTBEAT") {
            if (heartbeatsReceived++ % 20 == 0) {
                info("← radio: HEARTBEAT (5A5A, #$heartbeatsReceived)")
            }
            _inbound.tryEmit(InboundMessage.Heartbeat)
            return
        }
        info("← radio [5A5A]: $cmd")
        when (cmd) {
            "CAR_INFO" -> {
                val w = JsonDialect.field(json, "CarWidth")?.toIntOrNull() ?: 800
                val h = JsonDialect.field(json, "CarHeight")?.toIntOrNull() ?: 480
                carWidth = if (w > 0) w else 800
                carHeight = if (h > 0) h else 480
                val geom = PhoneDisplayGeometry.compute(deviceInfo.phoneLong, deviceInfo.phoneShort, carWidth, carHeight)
                geometry = geom
                val mirrorReq = JsonDialect.field(json, "MirrorTypeReq")?.toIntOrNull() ?: 0
                newLegalWatch = JsonDialect.field(json, "legal_app_watch")?.toIntOrNull() == 1
                info("✔ radio 5A5A pantalla ${carWidth}×${carHeight}")

                val phoneInfo = """{"CMD":"PHONE_INFO","PARA":{""" +
                    """"PhoneWidth":${geom.phoneLong},"PhoneHeight":${geom.phoneShort},""" +
                    """"MirrorWidth":${geom.outAppWidth},"MirrorHeight":${geom.outAppHeight},""" +
                    """"PhoneWidthInApp":$carWidth,"PhoneHeightInApp":$carHeight,""" +
                    """"MirrorWidthInApp":$carWidth,"MirrorHeightInApp":$carHeight,""" +
                    """"MirrorTypeSupport":$mirrorReq,""" +
                    """"PhoneBrand":"${esc(deviceInfo.brand)}","PhoneModel":"${esc(deviceInfo.model)}","PhoneName":"${esc(deviceInfo.model)}",""" +
                    """"PhoneUUID":"${esc(deviceInfo.uuid)}","PhoneSystemTime":0,"Platform":0,""" +
                    """"PlatformVersion":"${deviceInfo.sdkInt}","Version":"1.9.7","PhoneFeature":{"PassistMobileNum":""}}}"""
                sendRaw(buildNewJsonPacket(NEW_TYPE_CMD, phoneInfo))
                sendRaw(buildNewJsonPacket(NEW_TYPE_CMD, """{"CMD":"UPDATE_NOTIFY","PARA":{"UpdateStatus":5}}"""))
                sendRaw(buildNewJsonPacket(NEW_TYPE_CMD, """{"CMD":"HEARTBEAT"}"""))
                info("→ radio: PHONE_INFO + UPDATE_NOTIFY + HEARTBEAT")
            }
            "VIDEO_SUP_REQ" -> {
                sendRaw(buildNewJsonPacket(NEW_TYPE_CMD, """{"CMD":"VIDEO_SUP_RSP","PARA":{"VideoFormat":3,"VideoSupport":1}}"""))
                info("→ radio: VIDEO_SUP_RSP")
                if (newLegalWatch) startNewWhitelistTimer()
            }
            "VIDEO_ARGS" -> {
                video.width = JsonDialect.field(json, "Width")?.toIntOrNull()?.takeIf { it > 0 } ?: carWidth
                video.height = JsonDialect.field(json, "Height")?.toIntOrNull()?.takeIf { it > 0 } ?: carHeight
                video.encodingType = JsonDialect.field(json, "EncodingType")?.toIntOrNull() ?: 3
                video.frameRate = JsonDialect.field(json, "FrameRate")?.toIntOrNull()?.takeIf { it > 0 } ?: 24
                video.bitRate = JsonDialect.field(json, "BitRate")?.toIntOrNull() ?: 0
                video.frameInterval = JsonDialect.field(json, "FrameInterval")?.toIntOrNull()?.takeIf { it > 0 } ?: 4
                sendRaw(
                    buildNewJsonPacket(
                        NEW_TYPE_CMD,
                        """{"CMD":"SPEECH_ARGS","PARA":{"EncodingType":1,"SampleRate":16000,"ChannelConfig":1,"AudioFormat":16}}""",
                    )
                )
                info("→ radio: SPEECH_ARGS (${video.width}×${video.height} @ ${video.frameRate} fps)")
            }
            "VIDEO_CTRL" -> {
                if (JsonDialect.field(json, "PlayStatus")?.toIntOrNull() == 1) {
                    info("✔ radio autorizó video (VIDEO_CTRL PlayStatus=1)")
                    activateVideo()
                } else {
                    info("radio detuvo video (VIDEO_CTRL)")
                    deactivateVideo()
                }
            }
            "KEY_FRAME_REQ" -> _inbound.tryEmit(InboundMessage.KeyFrameRequest)
            "LAND_MODE_REQ" -> {
                val ori = JsonDialect.field(json, "Orientation")?.toIntOrNull() ?: 0
                sendRaw(
                    buildNewJsonPacket(
                        NEW_TYPE_CMD,
                        """{"CMD":"LAND_MODE_RSP","PARA":{"Orientation":$ori,"Authority":2,"StatusArg":0}}""",
                    )
                )
            }
            "DISCONNECT_REQ" -> deactivateVideo()
        }
    }

    private fun onNewTouch(pkt: ByteArray, off: Int, len: Int) {
        if (len < 5) return
        val count = pkt[off + 4].toInt() and 0xFF
        if (len - 5 < count * 10) return
        val bb = ByteBuffer.wrap(pkt, off + 5, len - 5)
        repeat(count) {
            val id = bb.get().toInt() and 0xFF
            val fingerAction = bb.get().toInt()
            val x = bb.float
            val y = bb.float
            if (!x.isFinite() || !y.isFinite()) return
            val action = when (fingerAction) {
                1 -> TouchAction.DOWN
                2 -> TouchAction.UP
                3 -> TouchAction.MOVE
                else -> TouchAction.CANCEL
            }
            _inbound.tryEmit(InboundMessage.Touch(action, id, x.toInt(), y.toInt()))
        }
    }

    private fun startNewWhitelistTimer() {
        if (legalJob?.isActive == true) return
        val pkt = buildNewJsonPacket(
            NEW_TYPE_APP,
            """{"AppID":"Mirror","FunctionID":"WhitelistAppOn","Para":{"WhitelistAppOn":1}}""",
        )
        legalJob = scope.launch {
            while (isActive) {
                delay(1_000)
                if (!sendRaw(pkt)) break
            }
        }
    }

    // ==================== ACTIVACIÓN DE VIDEO ====================

    private fun activateVideo() {
        if (video.width <= 0 || video.height <= 0) {
            video.width = carWidth
            video.height = carHeight
        }
        val geom = geometry ?: PhoneDisplayGeometry.compute(
            deviceInfo.phoneLong, deviceInfo.phoneShort, carWidth, carHeight
        ).also { geometry = it }

        video.orientation = 1
        video.angle = 90
        video.appCapture = 1
        video.phoneWidth = geom.phoneLong
        video.phoneHeight = geom.phoneShort
        if (video.frameRate <= 0) video.frameRate = 24
        if (video.bitRate <= 0) video.bitRate = video.width * video.height * 3
        if (video.frameInterval <= 0) video.frameInterval = 4

        val caps = DisplayCapabilities(
            width = video.width,
            height = video.height,
            densityDpi = 160,
            fps = video.frameRate,
            landscape = true,
        )
        val dialectName = if (proto == Proto.JSON_5A5A) "5A5A+JSON" else "!BIN"
        videoRunning = true
        _state.value = SessionState.Active(
            dialect = dialectName,
            caps = caps,
            host = InboundMessage.CapabilityRequest(
                hostWidth = carWidth,
                hostHeight = carHeight,
                touchMaxX = carWidth - 1,
                touchMaxY = carHeight - 1,
            ),
        )
        _inbound.tryEmit(InboundMessage.VideoControl(true))
    }

    private fun deactivateVideo() {
        videoRunning = false
        _inbound.tryEmit(InboundMessage.VideoControl(false))
    }

    private fun scheduleLater(delayMs: Long, block: suspend () -> Unit) {
        jobs += scope.launch {
            delay(delayMs)
            if (_state.value !is SessionState.Closed) {
                lock.withLock { block() }
            }
        }
    }

    private suspend fun sendRaw(bytes: ByteArray): Boolean = try {
        transport.send(bytes)
        true
    } catch (t: Throwable) {
        _events.tryEmit(SessionEvent.Error("error de envío: ${t.message}", t))
        false
    }

    private fun shutdown(reason: String?) {
        if (_state.value is SessionState.Closed) return
        videoRunning = false
        _state.value = SessionState.Closed(reason)
        info("sesión cerrada: $reason")
        tickJob?.cancel()
        legalJob?.cancel()
        jobs.forEach { it.cancel() }
        jobs.clear()
    }

    private fun info(msg: String) {
        _events.tryEmit(SessionEvent.Info(msg))
    }

    companion object {
        const val BLOCK = 512
        private const val MAX_PACKET = 8 * 1024 * 1024
        const val PHONE_APP_ID = "QDRIVE_ASSISTANT"

        const val OLD_DT_CONTROL = 0
        const val OLD_DT_SCREEN = 1
        const val OLD_DT_HU_MSG = 3
        const val OLD_DT_TOUCH = 10
        const val OLD_DT_SPEECH = 12
        const val OLD_ACTION_REQUEST = 1
        const val OLD_CMD_APP_STATUS = 1
        const val OLD_CMD_VERSION = 3
        const val OLD_CMD_LAND_MODE = 5
        const val OLD_CMD_HEARTBEAT = 10
        const val OLD_CMD_PLAY_STATUS = 12
        const val OLD_CMD_UPGRADE = 13
        const val OLD_CMD_MIRROR_SUPPORT = 16
        const val OLD_CMD_KEY_FRAME = 17
        const val OLD_SCREEN_ACTION_ARGS = 18

        const val NEW_HEADER = 16
        const val NEW_VIDEO_EXT = 32
        const val NEW_TYPE_CMD = 0
        const val NEW_TYPE_VIDEO = 1
        const val NEW_TYPE_TOUCH = 2
        const val NEW_TYPE_APP = 13
        const val NEW_FORMAT_JSON = 1
        const val NEW_FORMAT_VIDEO = 2

        fun padded512(size: Int): Int {
            val rem = size % BLOCK
            return if (rem == 0) size else size + BLOCK - rem
        }

        private fun i32be(b: ByteArray, off: Int): Int = ByteBuffer.wrap(b, off, 4).int
        private fun i16be(b: ByteArray, off: Int): Short = ByteBuffer.wrap(b, off, 2).short

        private fun freshOld(dataType: Int, total: Int, req: Int, rsp: Int, action: Int): ByteBuffer {
            val b = ByteBuffer.allocate(BLOCK)
            b.put('!'.code.toByte()).put('B'.code.toByte()).put('I'.code.toByte()).put('N'.code.toByte())
            b.putInt(dataType).putInt(total).putInt(BLOCK).putInt(64).putInt(req).putInt(rsp).putInt(action)
            for (i in 0 until 32) b.put((i + 32).toByte())
            return b
        }

        fun buildOldAppStatus(sdk: Int): ByteArray {
            val b = freshOld(OLD_DT_CONTROL, BLOCK, 128, 128, 2)
            b.putInt(64, 0).putInt(68, OLD_CMD_APP_STATUS).putInt(72, 1).putInt(76, sdk).putInt(80, 2)
            return b.array()
        }

        fun buildOldUpgradeStatus(): ByteArray {
            val b = freshOld(OLD_DT_CONTROL, BLOCK, 128, 128, 2)
            b.putInt(64, 0).putInt(68, OLD_CMD_UPGRADE).putInt(72, 5)
            return b.array()
        }

        fun buildOldSpeechArgs(): ByteArray {
            val b = freshOld(OLD_DT_SPEECH, BLOCK, 16, 16, 0)
            b.putInt(64, 1).putInt(68, 16000).putInt(72, 1).putInt(76, 16)
            return b.array()
        }

        fun buildOldReply(req: ByteArray, copyValue: Boolean, vararg response: Int): ByteArray {
            val out = ByteArray(BLOCK)
            System.arraycopy(req, 0, out, 0, minOf(72, req.size))
            if (copyValue && req.size >= 76) System.arraycopy(req, 72, out, 72, 4)
            val b = ByteBuffer.wrap(out)
            response.forEachIndexed { idx, v -> b.putInt(192 + idx * 4, v) }
            return out
        }

        private fun applyOldScreenDefaults(req: ByteArray) {
            val b = ByteBuffer.wrap(req)
            val fps = if (b.getInt(180) == 0) 24 else b.getInt(180)
            val bitRate = if (b.getInt(184) == 0) b.getInt(116) * b.getInt(120) * 3 else b.getInt(184)
            val interval = if (b.getInt(188) == 0) 4 else b.getInt(188)
            b.putInt(180, fps).putInt(184, bitRate).putInt(188, interval)
            b.putInt(192, fps).putInt(196, bitRate).putInt(200, interval)
        }

        private fun buildOldVideoPacket(screenReq: ByteArray, v: VideoParams, data: ByteArray): ByteArray {
            val total = padded512(BLOCK + data.size)
            val out = ByteArray(total)
            System.arraycopy(screenReq, 0, out, 0, BLOCK)
            val b = ByteBuffer.wrap(out)
            if (i32be(out, 12) == 0) {
                b.put(0, '!'.code.toByte()).put(1, 'B'.code.toByte()).put(2, 'I'.code.toByte()).put(3, 'N'.code.toByte())
                b.putInt(4, OLD_DT_SCREEN).putInt(12, BLOCK).putInt(16, 64).putInt(20, 28).putInt(24, 88)
            }
            b.putInt(8, total)
            b.putInt(92, data.size)
            b.putInt(100, v.phoneWidth).putInt(104, v.phoneHeight)
            b.putInt(116, if (v.frameWidth > 0) v.frameWidth else v.width)
            b.putInt(120, if (v.frameHeight > 0) v.frameHeight else v.height)
            b.putInt(132, 3)
            b.putInt(136, v.angle)
            b.putInt(140, v.orientation)
            b.putInt(148, 1920).putInt(152, 1080)
            b.putInt(204, v.appCapture)
            System.arraycopy(data, 0, out, BLOCK, data.size)
            return out
        }

        fun buildNewJsonPacket(msgType: Int, json: String): ByteArray {
            val payload = json.toByteArray(StandardCharsets.UTF_8)
            val total = NEW_HEADER + payload.size
            val b = ByteBuffer.allocate(padded512(total))
            putNewHeader(b, total, 0, msgType, NEW_FORMAT_JSON)
            b.put(payload)
            return b.array()
        }

        private fun buildNewVideoPacket(v: VideoParams, data: ByteArray): ByteArray {
            val total = NEW_HEADER + NEW_VIDEO_EXT + data.size
            val b = ByteBuffer.allocate(padded512(total))
            putNewHeader(b, total, NEW_VIDEO_EXT, NEW_TYPE_VIDEO, NEW_FORMAT_VIDEO)
            b.putShort(NEW_VIDEO_EXT.toShort())
            b.put(1)
            b.put(0)
            b.putInt(if (v.frameWidth > 0) v.frameWidth else v.width)
            b.putInt(if (v.frameHeight > 0) v.frameHeight else v.height)
            b.putShort(v.angle.toShort())
            b.put(v.orientation.toByte())
            b.put(v.encodingType.toByte())
            b.putInt(v.frameRate)
            b.putInt(v.bitRate)
            b.putInt(v.frameInterval)
            b.put(v.appCapture.toByte())
            b.position(NEW_HEADER + NEW_VIDEO_EXT)
            b.put(data)
            return b.array()
        }

        private fun putNewHeader(b: ByteBuffer, total: Int, ext: Int, msgType: Int, fmt: Int) {
            b.put('5'.code.toByte()).put('A'.code.toByte()).put('5'.code.toByte()).put('A'.code.toByte())
            b.putInt(total)
            b.putShort(ext.toShort())
            b.put(msgType.toByte())
            b.put(0).put(0)
            b.put(fmt.toByte())
            b.put(0).put(0)
        }

        // ---- Capa de aplicación A6A6 (CRC-16/CCITT) ----

        internal data class A6Message(val appId: String, val logicId: String, val data: List<String>)

        internal fun crc16(b: ByteArray, from: Int, to: Int): Int {
            var crc = 0
            for (i in from until to) {
                var mask = 0x80
                while (mask != 0) {
                    crc = if ((crc and 0x8000) != 0) (crc shl 1) xor 0x1021 else crc shl 1
                    if ((b[i].toInt() and mask) != 0) crc = crc xor 0x1021
                    mask = mask ushr 1
                }
            }
            return crc and 0xFFFF
        }

        internal fun createA6A6(appId: String, logicId: String, vararg data: String): String {
            val appLen = appId.toByteArray(StandardCharsets.UTF_8).size
            val logicLen = logicId.toByteArray(StandardCharsets.UTF_8).size
            var total = appLen + 16 + 2 + logicLen + 2
            val lens = IntArray(data.size) { i ->
                data[i].toByteArray(StandardCharsets.UTF_8).size.also { total += it + 8 }
            }
            val sb = StringBuilder("A6A6")
            sb.append(String.format(Locale.US, "%02x", 0))
            sb.append(String.format(Locale.US, "%08x", total + 4))
            sb.append(String.format(Locale.US, "%02x", appLen)).append(appId)
            sb.append(String.format(Locale.US, "%02x", logicLen)).append(logicId)
            sb.append(String.format(Locale.US, "%02x", data.size))
            for (i in data.indices) {
                sb.append(String.format(Locale.US, "%08x", lens[i])).append(data[i])
            }
            val body = sb.toString().toByteArray(StandardCharsets.UTF_8)
            sb.append(String.format(Locale.US, "%04x", crc16(body, 0, body.size)))
            return sb.toString()
        }

        internal fun parseA6A6(b: ByteArray, off: Int, len: Int): A6Message? {
            if (len < 20) return null
            val magic = String(b, off, 4, StandardCharsets.US_ASCII)
            if (!magic.equals("A6A6", ignoreCase = true)) return null
            val end = off + len
            val crc = runCatching { String(b, end - 4, 4, StandardCharsets.US_ASCII).toInt(16) }.getOrNull() ?: return null
            if (crc16(b, off, end - 4) != crc) return null
            return runCatching {
                var p = off + 14
                val appLen = String(b, p, 2, StandardCharsets.US_ASCII).toInt(16); p += 2
                val appId = String(b, p, appLen, StandardCharsets.UTF_8); p += appLen
                val logicLen = String(b, p, 2, StandardCharsets.US_ASCII).toInt(16); p += 2
                val logicId = String(b, p, logicLen, StandardCharsets.UTF_8); p += logicLen
                val count = String(b, p, 2, StandardCharsets.US_ASCII).toInt(16); p += 2
                val items = ArrayList<String>(count)
                repeat(count) {
                    val dl = String(b, p, 8, StandardCharsets.US_ASCII).toInt(16); p += 8
                    items += String(b, p, dl, StandardCharsets.UTF_8); p += dl
                }
                A6Message(appId, logicId, items)
            }.getOrNull()
        }

        private fun buildOldAppPacket(message: String): ByteArray {
            val data = message.toByteArray(StandardCharsets.UTF_8)
            val total = padded512(BLOCK + data.size)
            val out = ByteArray(total)
            val b = ByteBuffer.wrap(out)
            b.put('!'.code.toByte()).put('B'.code.toByte()).put('I'.code.toByte()).put('N'.code.toByte())
            b.putInt(OLD_DT_HU_MSG).putInt(total).putInt(BLOCK).putInt(64).putInt(64).putInt(0).putInt(2)
            for (i in 0 until 32) b.put((i + 32).toByte())
            b.putInt(64, data.size).putInt(68, 0)
            System.arraycopy(data, 0, out, BLOCK, data.size)
            return out
        }

        private fun a6UnitInt(v: Int) = """{"D":0,"T":"i","V":$v}"""
        private fun a6UnitString(v: String) = """{"D":0,"T":"s","V":"${esc(v)}"}"""
        private fun a6Tuple(fmt: String, vararg units: String) =
            """{"D":1,"T":"${esc(fmt)}","V":[${units.joinToString(",")}]}"""

        private fun extractJsonVString(raw: String): String? = JsonDialect.field(raw, "V")
        private fun esc(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")

        private fun findMagic(b: ByteArray, from: Int, len: Int): Int {
            for (i in from..(len - 4)) {
                if (b[i] == '!'.code.toByte() && b[i + 1] == 'B'.code.toByte() &&
                    b[i + 2] == 'I'.code.toByte() && b[i + 3] == 'N'.code.toByte()
                ) return i
                if (b[i] == '5'.code.toByte() && b[i + 1] == 'A'.code.toByte() &&
                    b[i + 2] == '5'.code.toByte() && b[i + 3] == 'A'.code.toByte()
                ) return i
            }
            return -1
        }

        private fun asciiTrim(b: ByteArray, off: Int, len: Int): String {
            val end = minOf(off + len, b.size)
            val sb = StringBuilder()
            for (i in off until end) {
                val c = b[i].toInt() and 0xFF
                if (c == 0) break
                if (c in 0x20..0x7E) sb.append(c.toChar())
            }
            return sb.toString().trim()
        }

        private fun hexPreview(b: ByteArray, off: Int, len: Int, max: Int): String {
            val n = minOf(len, max)
            return (0 until n).joinToString(" ") { "%02X".format(b[off + it]) }
        }
    }
}
