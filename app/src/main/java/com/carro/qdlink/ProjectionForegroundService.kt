package com.carro.qdlink

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Display
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.carro.qdlink.core.audio.BluetoothAudioMonitor
import com.carro.qdlink.core.audio.NavigationVoice
import com.carro.qdlink.core.audio.SteeringWheelController
import com.carro.qdlink.core.audio.WheelCommand
import com.carro.qdlink.core.input.AccessibilityTouchSink
import com.carro.qdlink.core.input.GestureInjectionService
import com.carro.qdlink.core.input.MotionEventInjector
import com.carro.qdlink.core.input.TouchCoordinateMapper
import com.carro.qdlink.core.protocol.DialectDetector
import com.carro.qdlink.core.protocol.DisplayCapabilities
import com.carro.qdlink.core.protocol.InboundMessage
import com.carro.qdlink.core.protocol.NativeQdLinkBridge
import com.carro.qdlink.core.protocol.NativeQdLinkSession
import com.carro.qdlink.core.protocol.NeusoftQdLinkSession
import com.carro.qdlink.core.protocol.PhoneDeviceInfo
import com.carro.qdlink.core.protocol.SessionEvent
import com.carro.qdlink.core.protocol.SessionState
import com.carro.qdlink.core.protocol.TouchAction
import com.carro.qdlink.core.transport.AccessoryInfo
import com.carro.qdlink.core.transport.AndroidAutoBridge
import com.carro.qdlink.core.transport.HexSniffer
import com.carro.qdlink.core.transport.TcpSocketTransport
import com.carro.qdlink.core.transport.TransportChannel
import com.carro.qdlink.core.transport.UsbAoaTransport
import com.carro.qdlink.core.video.DirectFrameConsumer
import com.carro.qdlink.core.video.PowerProfile
import com.carro.qdlink.core.video.ThermalVideoController
import com.carro.qdlink.core.video.VideoConfig
import com.carro.qdlink.core.video.VideoPipeline
import com.carro.qdlink.ui.launcher.ActiveMediaController
import com.carro.qdlink.ui.launcher.AutomotiveLauncherScreen
import com.carro.qdlink.ui.launcher.CarPresentation
import com.carro.qdlink.ui.launcher.LauncherTab
import com.carro.qdlink.ui.launcher.VoiceAction
import com.carro.qdlink.ui.launcher.VoiceCommandController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Servicio en primer plano (`connectedDevice`) que coordina todas las fases:
 *  - Fase 1: Transporte USB AOA / TCP + Handshake + Heartbeat (`QdLinkSessionManager`).
 *  - Fase 2: VirtualDisplay + MediaCodec H.264 zero-copy (`VideoPipeline`).
 *  - Fase 3: Retorno táctil (`TouchCoordinateMapper` + `MotionEventInjector`).
 *  - Fase 4: Audio Bluetooth A2DP/HFP, ducking TTS y mandos AVRCP del volante.
 *  - Fase 5: Launcher Compose en `CarPresentation` (Camino A) o Puente Android Auto (Camino B).
 *  - Fase 6: Control térmico (`ThermalVideoController`) y liberación ordenada ante desconexión.
 */
class ProjectionForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())

    // Transporte y protocolo (Fase 1 / 5B)
    private var transport: TransportChannel? = null
    private var session: NeusoftQdLinkSession? = null
    private var nativeSession: NativeQdLinkSession? = null
    private var aaBridge: AndroidAutoBridge? = null
    private var currentAccessory: UsbAccessory? = null
    private var activeMode: ProjectionMode = ProjectionMode.SCREEN_MIRROR
    private var activeProfile: PowerProfile = PowerProfile.BALANCED
    private var mediaProjectionResultCode: Int = Activity.RESULT_CANCELED
    private var mediaProjectionData: Intent? = null

    // Video, Presentation, Dock flotante y táctil (Fases 2, 3, 5A, 6)
    private var videoPipeline: VideoPipeline? = null
    private var thermalController: ThermalVideoController? = null
    private var presentation: CarPresentation? = null
    private var dockOverlay: CarDockOverlay? = null
    private var touchMapper: TouchCoordinateMapper? = null
    private var touchInjector: MotionEventInjector? = null
    private var mirrorTouchSink: AccessibilityTouchSink? = null
    private val projectionJobs = CopyOnWriteArrayList<Job>()

    // Audio, volante, media y voz (Fases 4 y 5A)
    private lateinit var bluetoothMonitor: BluetoothAudioMonitor
    private lateinit var navVoice: NavigationVoice
    private lateinit var wheelController: SteeringWheelController
    private lateinit var mediaController: ActiveMediaController
    private lateinit var voiceController: VoiceCommandController

    private val detachReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != UsbManager.ACTION_USB_ACCESSORY_DETACHED) return
            val acc = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
            if (acc == null || acc == currentAccessory) {
                SessionRepository.log("USB desconectado — liberando recursos")
                stopSession("accessory detached")
                stopSelf()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ContextCompat.registerReceiver(
            this, detachReceiver,
            IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED),
            ContextCompat.RECEIVER_EXPORTED,
        )
        bluetoothMonitor = BluetoothAudioMonitor(this)
        navVoice = NavigationVoice(this)
        mediaController = ActiveMediaController(this)
        voiceController = VoiceCommandController(this, ::handleVoiceAction)
        wheelController = SteeringWheelController(this, ::handleWheelCommand)

        bluetoothMonitor.start()
        mediaController.start()
        wheelController.start()

        scope.launch {
            bluetoothMonitor.status.collect { bt ->
                SessionRepository.setBluetooth(bt)
                SessionRepository.log("BT: ${bt.summary()}")
            }
        }
        scope.launch {
            mediaController.nowPlaying.collect { np ->
                SessionRepository.setNowPlaying(np)
                dockOverlay?.updatePlaying(np.isPlaying)
            }
        }
        scope.launch { voiceController.state.collect { SessionRepository.setVoice(it) } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val requestedMode = intent?.projectionMode() ?: activeMode
        val mpData = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_MP_DATA, Intent::class.java) }
        val mpCode = intent?.getIntExtra(EXTRA_MP_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        if (mpData != null && mpCode == Activity.RESULT_OK) {
            mediaProjectionResultCode = mpCode
            mediaProjectionData = mpData
        }
        val includeMediaProjection = requestedMode == ProjectionMode.SCREEN_MIRROR && mediaProjectionData != null
        goForeground("Esperando radio…", includeMediaProjection)
        // Reintentar suscripción si el usuario concedió permisos de BT o Notificaciones tras onCreate().
        bluetoothMonitor.start()
        mediaController.start()
        when (intent?.action) {
            ACTION_START_USB -> {
                val acc = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
                if (acc == null) {
                    SessionRepository.log("START_USB sin UsbAccessory")
                } else {
                    startUsb(
                        acc,
                        intent.forcedVariant(),
                        intent.projectionMode(),
                        intent.powerProfile(),
                        intent.getBooleanExtra(EXTRA_SNIFFER, false),
                    )
                }
            }
            ACTION_START_TCP -> {
                val host = intent.getStringExtra(EXTRA_HOST) ?: "127.0.0.1"
                val port = intent.getIntExtra(EXTRA_PORT, 5000)
                val sniffer = if (intent.getBooleanExtra(EXTRA_SNIFFER, false)) newSniffer() else null
                startTransport(
                    TcpSocketTransport(host, port, sniffer = sniffer),
                    intent.forcedVariant(),
                    intent.projectionMode(),
                    intent.powerProfile(),
                )
            }
            ACTION_SEND_PROBE -> {
                val activeRust = nativeSession
                val activeKt = session
                if (activeRust != null) {
                    scope.launch(Dispatchers.IO) { activeRust.sendProbe() }
                } else if (activeKt != null) {
                    scope.launch { activeKt.sendProbe() }
                } else {
                    SessionRepository.log("⚠ no hay sesión activa para enviar saludo", level = LogLevel.WARN)
                }
            }
            ACTION_STOP -> {
                stopSession("detenido por el usuario")
                SessionRepository.setConnectionHint("Sesión detenida. Pulsa Conectar USB cuando quieras reintentar.")
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startUsb(
        acc: UsbAccessory,
        forced: DialectDetector.Variant?,
        mode: ProjectionMode,
        profile: PowerProfile,
        snifferEnabled: Boolean,
    ) {
        val sessionAlive = session?.let { it.state.value !is SessionState.Closed } == true ||
            nativeSession?.let { it.state.value !is SessionState.Closed } == true
        if (acc == currentAccessory && (sessionAlive || aaBridge != null)) {
            SessionRepository.log("accesorio ya en uso, ignorando attach duplicado")
            return
        }
        val info = AccessoryInfo.from(acc)
        SessionRepository.setAccessory(info)
        SessionRepository.log("✔ accesorio detectado: $info", level = LogLevel.SUCCESS)

        // Si libqdlink_core.so (Rust) está presente y el sniffer está apagado, usar motor nativo zero-copy.
        if (mode != ProjectionMode.AA_BRIDGE && !snifferEnabled && NativeQdLinkBridge.isAvailable) {
            SessionRepository.setSnifferFile(null)
            startNativeRustUsb(acc, forced, mode, profile)
            return
        }

        val sniffer = if (snifferEnabled) newSniffer().also { it.note("ACCESSORY $info") } else {
            SessionRepository.setSnifferFile(null)
            null
        }
        startTransport(UsbAoaTransport(this, acc, sniffer), forced, mode, profile, acc)
    }

    private fun startNativeRustUsb(
        acc: UsbAccessory,
        forced: DialectDetector.Variant?,
        mode: ProjectionMode,
        profile: PowerProfile,
    ) {
        stopSession("restart")
        currentAccessory = acc
        activeMode = mode
        activeProfile = profile
        SessionRepository.setVideoStats("0 frames (Rust)")
        SessionRepository.setBridgeStatus(null)
        SessionRepository.setState(SessionState.Connecting)

        projectionJobs += scope.launch(Dispatchers.IO) {
            val usbManager = getSystemService(UsbManager::class.java)
            if (usbManager == null || !usbManager.hasPermission(acc)) {
                SessionRepository.setState(SessionState.Closed("sin permiso USB para accesorio AOA"))
                return@launch
            }
            var pfd = usbManager.openAccessory(acc)
            if (pfd == null) {
                repeat(3) { attempt ->
                    runCatching { Thread.sleep(250L * (attempt + 1)) }
                    pfd = usbManager.openAccessory(acc)
                    if (pfd != null) return@repeat
                }
            }
            val opened = pfd
            if (opened == null) {
                SessionRepository.setState(SessionState.Closed("openAccessory devolvió null tras reintentos"))
                return@launch
            }

            val ns = NativeQdLinkSession(opened, buildPhoneDeviceInfo(), forced)
            nativeSession = ns

            projectionJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
                ns.state.collect { st ->
                    SessionRepository.setState(st)
                    SessionRepository.log("estado → $st")
                    updateNotification(st.toString())
                    SessionRepository.setConnectionHint(hintForState(st))
                    when (st) {
                        is SessionState.Active -> startVideoAndTouch(
                            inboundFlow = ns.inbound,
                            caps = st.caps,
                            host = st.host,
                            onUpdateFrameSize = ns::updateEncodedFrameSize,
                            onDirectFrame = { buf, off, len, csd, _, _ ->
                                val ok = ns.sendVideoDirect(buf, off, len, csd)
                                val (sentFrames, sentBytes) = ns.videoStats()
                                if (sentFrames > 0L && sentFrames % 60L == 0L) {
                                    val mb = sentBytes / (1024.0 * 1024.0)
                                    val drop = videoPipeline?.dropped?.get() ?: 0L
                                    SessionRepository.setVideoStats(
                                        "$sentFrames frames · %.1f MB · %d drop (Rust)".format(Locale.US, mb, drop)
                                    )
                                }
                                ok
                            },
                            onSendVideoBytes = null,
                            videoStatsProvider = ns::videoStats,
                        )
                        is SessionState.Closed -> {
                            stopVideoAndPresentation()
                            currentAccessory = null
                            if (nativeSession === ns) nativeSession = null
                        }
                        else -> Unit
                    }
                }
            }
            projectionJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
                ns.events.collect { e ->
                    when (e) {
                        is SessionEvent.Info -> SessionRepository.log("ℹ ${e.message}")
                        is SessionEvent.Error -> SessionRepository.log("✖ ${e.message}", level = LogLevel.ERROR)
                        is SessionEvent.FrameIn -> SessionRepository.log("⇐ ${e.frame}", level = LogLevel.FRAME)
                        is SessionEvent.FrameOut -> SessionRepository.log("⇒ ${e.frame}", level = LogLevel.FRAME)
                    }
                }
            }
            ns.start()
        }
    }

    private fun startTransport(
        t: TransportChannel,
        forced: DialectDetector.Variant?,
        mode: ProjectionMode,
        profile: PowerProfile,
        accessory: UsbAccessory? = null,
    ) {
        stopSession("restart")
        currentAccessory = accessory
        activeMode = mode
        activeProfile = profile
        transport = t
        SessionRepository.setVideoStats("0 frames")
        SessionRepository.setBridgeStatus(null)

        if (mode == ProjectionMode.AA_BRIDGE) {
            // Fase 5 — Camino B: puente directo hacia Head Unit Server (127.0.0.1:5277)
            SessionRepository.setState(SessionState.Connecting)
            SessionRepository.setConnectionHint("Abriendo puente hacia Android Auto Head Unit Server (127.0.0.1:5277)…")
            aaBridge = AndroidAutoBridge(
                upstream = t,
                scope = scope,
                onLog = { SessionRepository.log(it) },
                onState = { connected, detail ->
                    SessionRepository.setBridgeStatus(detail)
                    if (connected) {
                        SessionRepository.setState(SessionState.Active("AA_BRIDGE", defaultCaps()))
                        SessionRepository.setConnectionHint("Puente Android Auto activo.")
                    } else if (detail.contains("error", ignoreCase = true) || detail.contains("cerrado", ignoreCase = true)) {
                        SessionRepository.setState(SessionState.Closed(detail))
                        SessionRepository.setConnectionHint(detail)
                    }
                    updateNotification(detail)
                },
            ).also { it.start() }
            t.open()
            updateNotification("Puente Android Auto (127.0.0.1:5277)")
            return
        }

        // Fase 1–6 — Camino A (Protocolo real Neusoft QDLink !BIN / 5A5A + Video H.264 + Táctil + Launcher)
        val s = NeusoftQdLinkSession(
            transport = t,
            deviceInfo = buildPhoneDeviceInfo(),
            scope = scope,
            forcedVariant = forced,
        )
        session = s

        projectionJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            s.state.collect { st ->
                SessionRepository.setState(st)
                SessionRepository.log("estado → $st")
                updateNotification(st.toString())
                SessionRepository.setConnectionHint(hintForState(st))
                when (st) {
                    is SessionState.Active -> startVideoAndTouch(
                        inboundFlow = s.inbound,
                        caps = st.caps,
                        host = st.host,
                        onUpdateFrameSize = s::updateEncodedFrameSize,
                        onDirectFrame = null,
                        onSendVideoBytes = s::sendVideo,
                        videoStatsProvider = s::videoStats,
                    )
                    is SessionState.Closed -> {
                        stopVideoAndPresentation()
                        currentAccessory = null
                        if (session === s) session = null
                    }
                    else -> Unit
                }
            }
        }
        projectionJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            s.events.collect { e ->
                when (e) {
                    is SessionEvent.Info -> SessionRepository.log("ℹ ${e.message}")
                    is SessionEvent.Error -> SessionRepository.log("✖ ${e.message}", level = LogLevel.ERROR)
                    is SessionEvent.FrameIn -> SessionRepository.log("⇐ ${e.frame}", level = LogLevel.FRAME)
                    is SessionEvent.FrameOut -> SessionRepository.log("⇒ ${e.frame}", level = LogLevel.FRAME)
                }
            }
        }
        s.start()
    }

    private fun hintForState(st: SessionState): String = when (st) {
        SessionState.Idle -> "Listo. Conecta el USB del carro o usa TCP para pruebas."
        SessionState.Connecting -> "Abriendo enlace USB AOA / TCP…"
        SessionState.Detecting -> "Enlace USB abierto. Si el carro está en la radio normal, abre QDLink en la pantalla o déjalo en segundo plano."
        is SessionState.Handshaking -> "Protocolo ${st.dialect} detectado. Negociando resolución con la radio…"
        is SessionState.Active -> if (activeMode == ProjectionMode.SCREEN_MIRROR &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !Settings.canDrawOverlays(this)
        ) {
            "Espejo activo (${st.dialect} · ${st.caps.width}×${st.caps.height}), pero falta permiso de Superposición para el dock flotante."
        } else {
            "Conectado y proyectando (${st.dialect} · ${st.caps.width}×${st.caps.height})."
        }
        is SessionState.Closed -> {
            val r = st.reason ?: "desconexión"
            when {
                r.contains("permiso", ignoreCase = true) -> "Falta permiso USB. Pulsa 'Conectar USB' y acepta el diálogo del sistema."
                r.contains("openAccessory", ignoreCase = true) -> "No se pudo abrir el puerto USB AOA. Desconecta y reconecta el cable."
                r.contains("EOF", ignoreCase = true) || r.contains("read error", ignoreCase = true) ->
                    "La radio cerró la conexión ($r). Revisa el cable o el sniffer."
                else -> "Desconectado: $r"
            }
        }
    }

    private fun startVideoAndTouch(
        inboundFlow: kotlinx.coroutines.flow.Flow<InboundMessage>,
        caps: DisplayCapabilities,
        host: InboundMessage.CapabilityRequest?,
        onUpdateFrameSize: (Int, Int) -> Unit,
        onDirectFrame: DirectFrameConsumer?,
        onSendVideoBytes: (suspend (ByteArray, Long, Boolean) -> Boolean)?,
        videoStatsProvider: () -> Pair<Long, Long>,
    ) {
        if (videoPipeline != null) return
        val baseCfg = VideoConfig.fromProfile(
            requestedWidth = caps.width,
            requestedHeight = caps.height,
            densityDpi = caps.densityDpi,
            profile = activeProfile,
        )
        onUpdateFrameSize(baseCfg.width, baseCfg.height)
        SessionRepository.setResolution("${baseCfg.width}×${baseCfg.height} · ${activeProfile.name}")
        SessionRepository.selectTab(
            if (activeMode == ProjectionMode.DIAGNOSTIC) LauncherTab.DIAGNOSTIC else LauncherTab.HOME
        )

        val pipeline = VideoPipeline(
            context = this,
            onError = { err -> SessionRepository.log("✖ encoder: ${err.message}") },
            onDirectFrame = onDirectFrame,
        )
        val mpCode = mediaProjectionResultCode
        val mpData = mediaProjectionData
        val useScreenMirror = activeMode == ProjectionMode.SCREEN_MIRROR && mpData != null
        val virtualDisplay = try {
            if (useScreenMirror) {
                // En Android 14+ el token de MediaProjection es de un solo uso: consumirlo al iniciar.
                mediaProjectionResultCode = Activity.RESULT_CANCELED
                mediaProjectionData = null
                val mpm = getSystemService(MediaProjectionManager::class.java)
                val mp = mpm?.getMediaProjection(mpCode, mpData!!)
                    ?: error("MediaProjection no disponible")
                pipeline.startScreenMirror(baseCfg, mp)
                SessionRepository.log("✔ Espejo de pantalla (MediaProjection) activo ${baseCfg.width}×${baseCfg.height}", level = LogLevel.SUCCESS)
                null
            } else {
                if (activeMode == ProjectionMode.SCREEN_MIRROR) {
                    SessionRepository.log("⚠ Sin token de MediaProjection vigente; proyectando tablero virtual", level = LogLevel.WARN)
                }
                pipeline.start(baseCfg)
            }
        } catch (t: Throwable) {
            SessionRepository.log("✖ no se pudo iniciar VideoPipeline: ${t.message}", level = LogLevel.ERROR)
            pipeline.stop()
            return
        }
        videoPipeline = pipeline

        // Fase 6: monitoreo térmico dinámico
        thermalController = ThermalVideoController(this) { _, label ->
            SessionRepository.setThermal(label)
            SessionRepository.log("térmico → $label")
        }.also { it.start(baseCfg, pipeline) }

        // Fase 2 / 5A: levantar CarPresentation sólo si no estamos en espejo completo MediaProjection
        if (virtualDisplay != null) {
            mainHandler.post {
                val pres = CarPresentation(this, virtualDisplay) {
                    val ui by SessionRepository.launcherUi.collectAsState()
                    AutomotiveLauncherScreen(
                        state = ui,
                        onSelectTab = SessionRepository::selectTab,
                        onPlayPause = mediaController::playPause,
                        onNext = mediaController::next,
                        onPrevious = mediaController::previous,
                        onVoiceClick = voiceController::startListening,
                        onSpeakDemo = { navVoice.speak("En doscientos metros, gira a la derecha.") },
                    )
                }
                runCatching { pres.show() }
                    .onSuccess {
                        presentation = pres
                        touchInjector = MotionEventInjector(pres::injectTouch, mainHandler)
                        SessionRepository.log("✔ Pantalla proyectada activa en display ${virtualDisplay.displayId}", level = LogLevel.SUCCESS)
                        mainHandler.postDelayed({ pres.nudgeRedraw() }, 250L)
                        mainHandler.postDelayed({ pres.nudgeRedraw() }, 800L)
                    }
                    .onFailure { err ->
                        SessionRepository.log("✖ error al mostrar Presentation: ${err.message}", level = LogLevel.ERROR)
                    }
            }
        } else {
            mirrorTouchSink = AccessibilityTouchSink { Display.DEFAULT_DISPLAY }
            val dock = CarDockOverlay(
                context = this,
                onPlayPause = mediaController::playPause,
                onNext = mediaController::next,
                onOpenHome = ::openCoolwalkHome,
            )
            dockOverlay = dock
            val dockShown = dock.show()
            dock.updatePlaying(mediaController.nowPlaying.value.isPlaying)
            if (dockShown) {
                SessionRepository.log("✔ Dock flotante Coolwalk activo (Maps · Waze · Spotify)", level = LogLevel.SUCCESS)
            } else {
                SessionRepository.log("⚠ Activa permiso de Superposición para ver la barra lateral flotante sobre Maps/Spotify", level = LogLevel.WARN)
            }
            if (!GestureInjectionService.isAvailable) {
                SessionRepository.log("⚠ Activa Accesibilidad para tocar Google Maps, Waze y Spotify desde la pantalla del carro", level = LogLevel.WARN)
            }
            openCoolwalkHome()
            SessionRepository.setConnectionHint("Espejo activo: usa la barra lateral o toca Maps, Waze o Spotify.")
        }

        // Fase 3: mapeo de coordenadas táctiles (hacia la resolución real del VirtualDisplay)
        val maxX = host?.touchMaxX
        val maxY = host?.touchMaxY
        touchMapper = if (maxX != null && maxY != null) {
            TouchCoordinateMapper(maxX, maxY, baseCfg.width, baseCfg.height)
        } else {
            TouchCoordinateMapper(caps.width - 1, caps.height - 1, baseCfg.width, baseCfg.height)
        }

        // Hilo de envío de video H.264 hacia la radio (solo necesario en fallback Kotlin; Rust envía directo en onDirectFrame)
        if (onSendVideoBytes != null) {
            projectionJobs += scope.launch(Dispatchers.IO) {
                for (frame in pipeline.frames) {
                    val ok = onSendVideoBytes(frame.data, frame.ptsUs, frame.keyFrame)
                    val (sentFrames, sentBytes) = videoStatsProvider()
                    if (sentFrames % 60L == 0L) {
                        val mb = sentBytes / (1024.0 * 1024.0)
                        SessionRepository.setVideoStats(
                            "$sentFrames frames · %.1f MB · %d drop".format(Locale.US, mb, pipeline.dropped.get())
                        )
                    }
                    if (!ok) break
                }
            }
        }

        // Hilo de retorno táctil y control de video desde la radio
        projectionJobs += scope.launch {
            inboundFlow.collect { msg ->
                when (msg) {
                    is InboundMessage.Touch -> {
                        val mapper = touchMapper ?: return@collect
                        val pt = mapper.map(msg.x, msg.y)
                        val injector = touchInjector
                        if (injector != null) {
                            when (msg.action) {
                                TouchAction.DOWN -> injector.down(msg.pointerId, pt.x, pt.y)
                                TouchAction.MOVE -> injector.move(msg.pointerId, pt.x, pt.y)
                                TouchAction.UP -> injector.up(msg.pointerId, pt.x, pt.y)
                                TouchAction.CANCEL -> injector.cancel()
                            }
                        } else if (activeMode == ProjectionMode.SCREEN_MIRROR) {
                            // En espejo completo, compensar letterboxing/orientación real e inyectar trazo completo vía Accesibilidad
                            val (screenW, screenH) = currentScreenSize()
                            val mapped = TouchCoordinateMapper.mapMirrorToScreen(
                                videoX = pt.x,
                                videoY = pt.y,
                                videoWidth = baseCfg.width,
                                videoHeight = baseCfg.height,
                                screenWidth = screenW,
                                screenHeight = screenH,
                            )
                            val sink = mirrorTouchSink ?: return@collect
                            when (msg.action) {
                                TouchAction.DOWN -> sink.down(msg.pointerId, mapped.x, mapped.y)
                                TouchAction.MOVE -> sink.move(msg.pointerId, mapped.x, mapped.y)
                                TouchAction.UP -> sink.up(msg.pointerId, mapped.x, mapped.y)
                                TouchAction.CANCEL -> sink.cancel()
                            }
                        }
                    }
                    InboundMessage.KeyFrameRequest -> {
                        pipeline.requestKeyFrame()
                        mainHandler.post { presentation?.nudgeRedraw() }
                    }
                    is InboundMessage.VideoControl -> if (msg.enabled) pipeline.resume() else pipeline.pause()
                    else -> Unit
                }
            }
        }
    }

    private fun stopVideoAndPresentation() {
        thermalController?.stop()
        thermalController = null
        touchInjector?.cancel()
        touchInjector = null
        mirrorTouchSink?.cancel()
        mirrorTouchSink = null
        dockOverlay?.dismiss()
        dockOverlay = null
        touchMapper = null
        val pres = presentation
        presentation = null
        if (pres != null) {
            mainHandler.post { runCatching { pres.dismiss() } }
        }
        videoPipeline?.stop()
        videoPipeline = null
        mediaProjectionResultCode = Activity.RESULT_CANCELED
        mediaProjectionData = null
    }

    private fun openCoolwalkHome() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            putExtra(MainActivity.EXTRA_OPEN_CAR_MODE, true)
        }
        runCatching { startActivity(intent) }
    }

    private fun currentScreenSize(): Pair<Int, Int> {
        val dm = getSystemService(DisplayManager::class.java)
        @Suppress("DEPRECATION")
        dm?.getDisplay(Display.DEFAULT_DISPLAY)?.let { disp ->
            val pt = android.graphics.Point()
            disp.getRealSize(pt)
            if (pt.x > 0 && pt.y > 0) return pt.x to pt.y
        }
        val m = resources.displayMetrics
        return m.widthPixels.coerceAtLeast(1) to m.heightPixels.coerceAtLeast(1)
    }

    private fun stopSession(reason: String) {
        stopVideoAndPresentation()
        projectionJobs.forEach { it.cancel() }
        projectionJobs.clear()
        aaBridge?.stop()
        aaBridge = null
        nativeSession?.stop(reason)
        nativeSession = null
        session?.stop(reason)
        session = null
        transport?.close(reason)
        transport = null
        currentAccessory = null
    }

    private fun handleWheelCommand(cmd: WheelCommand) {
        SessionRepository.log("volante → $cmd")
        when (cmd) {
            WheelCommand.PLAY_PAUSE -> mediaController.playPause()
            WheelCommand.NEXT -> mediaController.next()
            WheelCommand.PREVIOUS -> mediaController.previous()
            WheelCommand.VOICE -> voiceController.startListening()
        }
    }

    private fun handleVoiceAction(action: VoiceAction) {
        SessionRepository.log("voz → $action")
        when (action) {
            is VoiceAction.NavigateTo -> {
                SessionRepository.setDestination(action.destination)
                SessionRepository.selectTab(LauncherTab.HOME)
                navVoice.speak("Navegando hacia ${action.destination}")
            }
            is VoiceAction.Call -> {
                SessionRepository.selectTab(LauncherTab.PHONE)
                navVoice.speak("Preparando llamada a ${action.query}")
            }
            VoiceAction.MediaNext -> mediaController.next()
            VoiceAction.MediaPrevious -> mediaController.previous()
            VoiceAction.MediaPlayPause -> mediaController.playPause()
            is VoiceAction.Unknown -> navVoice.speak("No entendí el comando")
        }
    }

    private fun defaultCaps(): DisplayCapabilities =
        DisplayCapabilities(width = 1280, height = 720, densityDpi = 160, fps = 30, landscape = true)

    private fun buildPhoneDeviceInfo(): PhoneDeviceInfo {
        val dm = getSystemService(DisplayManager::class.java)
        val metrics = resources.displayMetrics
        var longSide = maxOf(metrics.widthPixels, metrics.heightPixels).coerceAtLeast(1280)
        var shortSide = minOf(metrics.widthPixels, metrics.heightPixels).coerceAtLeast(720)
        @Suppress("DEPRECATION")
        dm?.getDisplay(Display.DEFAULT_DISPLAY)?.let { disp ->
            val pt = android.graphics.Point()
            disp.getRealSize(pt)
            if (pt.x > 0 && pt.y > 0) {
                longSide = maxOf(pt.x, pt.y)
                shortSide = minOf(pt.x, pt.y)
            }
        }
        val androidId = runCatching {
            Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty().ifBlank { "qdlink-phone" }
        return PhoneDeviceInfo(
            sdkInt = Build.VERSION.SDK_INT,
            phoneLong = longSide,
            phoneShort = shortSide,
            brand = Build.BRAND ?: "Android",
            model = Build.MODEL ?: "Phone",
            uuid = androidId,
        )
    }

    private fun newSniffer(): HexSniffer {
        val dir = File(getExternalFilesDir(null), "sniffer").apply { mkdirs() }
        val name = "qdlink_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".log"
        val file = File(dir, name)
        SessionRepository.setSnifferFile(file.absolutePath)
        SessionRepository.log("sniffer → ${file.absolutePath}")
        return HexSniffer(file, onLine = { SessionRepository.log(it, timestamp = false) })
    }

    private fun goForeground(text: String, withMediaProjection: Boolean = false) {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
            )
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (withMediaProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
        } else 0
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(text), type)
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val openIntent = PendingIntent.getActivity(
            this, 1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            flags,
        )
        val stopIntent = PendingIntent.getService(
            this, 2,
            Intent(this, ProjectionForegroundService::class.java).setAction(ACTION_STOP),
            flags,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("QDLink · Segundo plano")
            .setContentText(text)
            .setContentIntent(openIntent)
            .addAction(0, "Detener", stopIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    override fun onDestroy() {
        stopSession("service destroyed")
        runCatching { unregisterReceiver(detachReceiver) }
        wheelController.stop()
        bluetoothMonitor.stop()
        mediaController.stop()
        voiceController.destroy()
        navVoice.shutdown()
        scope.cancel()
        SessionRepository.log("servicio destruido")
        super.onDestroy()
    }

    private fun Intent.forcedVariant(): DialectDetector.Variant? =
        getStringExtra(EXTRA_FORCED_VARIANT)?.let { runCatching { DialectDetector.Variant.valueOf(it) }.getOrNull() }

    private fun Intent.projectionMode(): ProjectionMode =
        getStringExtra(EXTRA_MODE)?.let { runCatching { ProjectionMode.valueOf(it) }.getOrNull() }
            ?: ProjectionMode.SCREEN_MIRROR

    private fun Intent.powerProfile(): PowerProfile =
        getStringExtra(EXTRA_POWER_PROFILE)?.let { runCatching { PowerProfile.valueOf(it) }.getOrNull() }
            ?: PowerProfile.BALANCED

    companion object {
        const val ACTION_START_USB = "com.carro.qdlink.START_USB"
        const val ACTION_START_TCP = "com.carro.qdlink.START_TCP"
        const val ACTION_SEND_PROBE = "com.carro.qdlink.SEND_PROBE"
        const val ACTION_STOP = "com.carro.qdlink.STOP"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_FORCED_VARIANT = "forced_variant"
        const val EXTRA_MODE = "mode"
        const val EXTRA_POWER_PROFILE = "power_profile"
        const val EXTRA_SNIFFER = "sniffer"
        const val EXTRA_MP_RESULT_CODE = "mp_result_code"
        const val EXTRA_MP_DATA = "mp_data"
        private const val CHANNEL_ID = "qdlink"
        private const val NOTIF_ID = 1

        fun startUsb(
            ctx: Context,
            acc: UsbAccessory,
            forced: DialectDetector.Variant? = null,
            mode: ProjectionMode = ProjectionMode.SCREEN_MIRROR,
            profile: PowerProfile = PowerProfile.BALANCED,
            snifferEnabled: Boolean = false,
            mpResultCode: Int = Activity.RESULT_CANCELED,
            mpData: Intent? = null,
        ) {
            val i = Intent(ctx, ProjectionForegroundService::class.java)
                .setAction(ACTION_START_USB)
                .putExtra(UsbManager.EXTRA_ACCESSORY, acc)
                .putExtra(EXTRA_FORCED_VARIANT, forced?.name)
                .putExtra(EXTRA_MODE, mode.name)
                .putExtra(EXTRA_POWER_PROFILE, profile.name)
                .putExtra(EXTRA_SNIFFER, snifferEnabled)
                .putExtra(EXTRA_MP_RESULT_CODE, mpResultCode)
                .putExtra(EXTRA_MP_DATA, mpData)
            ContextCompat.startForegroundService(ctx, i)
        }

        fun startTcp(
            ctx: Context,
            host: String,
            port: Int,
            forced: DialectDetector.Variant? = null,
            mode: ProjectionMode = ProjectionMode.LAUNCHER,
            profile: PowerProfile = PowerProfile.BALANCED,
            snifferEnabled: Boolean = false,
        ) {
            val i = Intent(ctx, ProjectionForegroundService::class.java)
                .setAction(ACTION_START_TCP)
                .putExtra(EXTRA_HOST, host)
                .putExtra(EXTRA_PORT, port)
                .putExtra(EXTRA_FORCED_VARIANT, forced?.name)
                .putExtra(EXTRA_MODE, mode.name)
                .putExtra(EXTRA_POWER_PROFILE, profile.name)
                .putExtra(EXTRA_SNIFFER, snifferEnabled)
            ContextCompat.startForegroundService(ctx, i)
        }

        fun stop(ctx: Context) {
            // stopService() evita recrear el servicio si ya estaba detenido (eliminaba los "servicio destruido" repetidos).
            ctx.stopService(Intent(ctx, ProjectionForegroundService::class.java))
        }

        fun sendProbe(ctx: Context, forced: DialectDetector.Variant? = null) {
            val i = Intent(ctx, ProjectionForegroundService::class.java)
                .setAction(ACTION_SEND_PROBE)
                .putExtra(EXTRA_FORCED_VARIANT, forced?.name)
            ctx.startService(i)
        }
    }
}
