package com.carro.qdlink

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.carro.qdlink.core.input.GestureInjectionService
import com.carro.qdlink.core.protocol.DialectDetector
import com.carro.qdlink.core.protocol.SessionState
import com.carro.qdlink.core.transport.AccessoryInfo
import com.carro.qdlink.core.video.PowerProfile
import com.carro.qdlink.ui.launcher.ActiveMediaController
import com.carro.qdlink.ui.launcher.AutomotiveLauncherScreen
import com.carro.qdlink.ui.launcher.VoiceCommandController

private enum class LogFilter(val label: String) {
    ALL("Todo"),
    ERRORS("Errores"),
    FRAMES("Tramas"),
}

private data class PermissionStatus(
    val overlay: Boolean = false,
    val accessibility: Boolean = false,
    val notificationListener: Boolean = false,
)

/**
 * Pantalla principal simplificada en el teléfono:
 *  - Estado claro de conexión al carro + pasos sencillos.
 *  - Guía integrada de qué hace cada botón y permiso.
 *  - Opciones avanzadas (protocolo, sniffer, TCP) plegadas por defecto.
 *  - Consola de logs en vivo siempre visible.
 */
class MainActivity : ComponentActivity() {

    private val usbManager by lazy { getSystemService(UsbManager::class.java) }
    private val mediaProjectionManager by lazy { getSystemService(MediaProjectionManager::class.java) }
    private var forcedVariant by mutableStateOf<DialectDetector.Variant?>(null)
    private var mode by mutableStateOf(ProjectionMode.SCREEN_MIRROR)
    private var powerProfile by mutableStateOf(PowerProfile.BALANCED)
    private var snifferEnabled by mutableStateOf(false)
    private var localPreview by mutableStateOf(false)
    private var permStatus by mutableStateOf(PermissionStatus())
    private var pendingMirrorAccessory: UsbAccessory? = null

    private var previewMedia: ActiveMediaController? = null
    private var previewVoice: VoiceCommandController? = null

    private val screenCaptureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            val acc = pendingMirrorAccessory
            pendingMirrorAccessory = null
            if (res.resultCode == Activity.RESULT_OK && res.data != null && acc != null) {
                SessionRepository.log("✔ permiso de espejo de pantalla concedido", level = LogLevel.SUCCESS)
                ProjectionForegroundService.startUsb(
                    ctx = this,
                    acc = acc,
                    forced = forcedVariant,
                    mode = ProjectionMode.SCREEN_MIRROR,
                    profile = powerProfile,
                    snifferEnabled = snifferEnabled,
                    mpResultCode = res.resultCode,
                    mpData = res.data,
                )
            } else {
                SessionRepository.log("⚠ captura de pantalla cancelada", level = LogLevel.WARN)
            }
        }

    private val runtimePermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val denied = result.filterValues { !it }.keys
            if (denied.isNotEmpty()) {
                SessionRepository.log("⚠ permisos denegados: ${denied.joinToString()}", level = LogLevel.WARN)
            }
        }

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_USB_PERMISSION) return
            val acc = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            SessionRepository.log(
                if (granted) "✔ permiso USB concedido" else "✖ permiso USB denegado",
                level = if (granted) LogLevel.SUCCESS else LogLevel.ERROR,
            )
            if (granted && acc != null) {
                launchUsbWithMode(acc, mode)
            } else if (!granted) {
                SessionRepository.setConnectionHint("Permiso USB denegado. Toca 'Conectar al carro' y acepta el permiso.")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ContextCompat.registerReceiver(
            this, permissionReceiver, IntentFilter(ACTION_USB_PERMISSION), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        requestAllRuntimePermissions()
        refreshPermissionStatus()
        handleIntent(intent)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize(), color = Color(0xFF0D1015)) {
                    if (localPreview) {
                        LocalPreviewOverlay(onClose = { stopLocalPreview() })
                    } else {
                        ControlPanelScreen(
                            forced = forcedVariant,
                            mode = mode,
                            powerProfile = powerProfile,
                            snifferEnabled = snifferEnabled,
                            permStatus = permStatus,
                            onForcedChange = { forcedVariant = it },
                            onModeChange = { mode = it },
                            onPowerProfileChange = { powerProfile = it },
                            onSnifferToggle = { snifferEnabled = !snifferEnabled },
                            onScanUsb = { scanUsb(ProjectionMode.LAUNCHER) },
                            onScanUsbMirror = { scanUsb(ProjectionMode.SCREEN_MIRROR) },
                            onSendProbe = { ProjectionForegroundService.sendProbe(this, forcedVariant) },
                            onStartTcp = { h, p ->
                                ProjectionForegroundService.startTcp(this, h, p, forcedVariant, mode, powerProfile, snifferEnabled)
                            },
                            onStop = { ProjectionForegroundService.stop(this) },
                            onSendToBackground = {
                                SessionRepository.log("ℹ app minimizada — el servicio sigue activo en segundo plano")
                                moveTaskToBack(true)
                            },
                            onPreviewLocal = ::startLocalPreview,
                            onCopyLogs = ::copyLogsToClipboard,
                            onOpenOverlaySettings = {
                                startActivity(
                                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                                )
                            },
                            onOpenNotifListenerSettings = {
                                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            },
                            onOpenAccessibilitySettings = {
                                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionStatus()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun refreshPermissionStatus() {
        permStatus = PermissionStatus(
            overlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || Settings.canDrawOverlays(this),
            accessibility = isAccessibilityEnabled(),
            notificationListener = isNotificationListenerEnabled(),
        )
    }

    private fun isAccessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val expected = ComponentName(this, GestureInjectionService::class.java).flattenToString()
        return TextUtils.SimpleStringSplitter(':').apply { setString(enabled) }
            .any { it.equals(expected, ignoreCase = true) }
    }

    private fun isNotificationListenerEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return enabled.contains(packageName, ignoreCase = true)
    }

    private fun requestAllRuntimePermissions() {
        val perms = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        runtimePermissions.launch(perms.toTypedArray())
    }

    private fun startLocalPreview() {
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        previewMedia = ActiveMediaController(this).also { it.start() }
        previewVoice = VoiceCommandController(this, onAction = { action ->
            SessionRepository.log("modo carro voz → $action")
        })
        localPreview = true
    }

    private fun stopLocalPreview() {
        previewMedia?.stop(); previewMedia = null
        previewVoice?.destroy(); previewVoice = null
        localPreview = false
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun copyLogsToClipboard() {
        val text = SessionRepository.log.value.joinToString("\n")
        if (text.isEmpty()) return
        val cm = getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText("QDLink Logs", text))
        SessionRepository.log("✔ logs copiados al portapapeles (${SessionRepository.log.value.size} líneas)", level = LogLevel.SUCCESS)
    }

    @Composable
    private fun LocalPreviewOverlay(onClose: () -> Unit) {
        val ui by SessionRepository.launcherUi.collectAsState()
        val media = previewMedia
        val voice = previewVoice
        val np = media?.nowPlaying?.collectAsState()?.value ?: ui.nowPlaying
        val vs = voice?.state?.collectAsState()?.value ?: ui.voice
        Box(Modifier.fillMaxSize()) {
            AutomotiveLauncherScreen(
                state = ui.copy(nowPlaying = np, voice = vs),
                onSelectTab = SessionRepository::selectTab,
                onPlayPause = { media?.playPause() },
                onNext = { media?.next() },
                onPrevious = { media?.previous() },
                onVoiceClick = { voice?.startListening() },
            )
            OutlinedButton(
                onClick = onClose,
                modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
            ) { Text("USB / Logs") }
        }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(EXTRA_OPEN_CAR_MODE, false)) {
            if (!localPreview) startLocalPreview()
            return
        }
        if (intent.action != UsbManager.ACTION_USB_ACCESSORY_ATTACHED) return
        val acc = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
        SessionRepository.log("USB_ACCESSORY_ATTACHED: ${acc?.manufacturer}/${acc?.model}")
        if (acc == null) return
        SessionRepository.setAccessory(AccessoryInfo.from(acc))
        if (usbManager.hasPermission(acc)) {
            launchUsbWithMode(acc, mode)
        } else {
            requestUsbPermission(acc)
        }
    }

    private fun scanUsb(requestedMode: ProjectionMode = mode) {
        mode = requestedMode
        val list = usbManager.accessoryList
        if (list.isNullOrEmpty()) {
            val hostDevices = usbManager.deviceList
            if (hostDevices.isNotEmpty()) {
                val names = hostDevices.values.joinToString { "${it.manufacturerName ?: "USB"}/${it.productName ?: it.deviceName}" }
                SessionRepository.log(
                    "⚠ No hay accesorio AOA, pero hay ${hostDevices.size} dispositivo(s) en modo Host: $names",
                    level = LogLevel.WARN,
                )
                SessionRepository.setConnectionHint(
                    "El teléfono detecta el USB en modo Host en lugar de Accesorio. " +
                        "Prueba otro cable de datos o abre QDLink en la pantalla del carro."
                )
            } else {
                SessionRepository.log("⚠ no hay accesorio USB conectado", level = LogLevel.WARN)
                SessionRepository.setConnectionHint(
                    "No se detecta el carro por USB. Conecta un cable de datos y abre la app QDLink en la pantalla del carro."
                )
            }
            return
        }
        val acc = list.first()
        SessionRepository.setAccessory(AccessoryInfo.from(acc))
        if (usbManager.hasPermission(acc)) {
            launchUsbWithMode(acc, requestedMode)
        } else {
            requestUsbPermission(acc)
        }
    }

    private fun launchUsbWithMode(acc: UsbAccessory, targetMode: ProjectionMode) {
        if (targetMode == ProjectionMode.SCREEN_MIRROR) {
            val mpm = mediaProjectionManager
            if (mpm == null) {
                SessionRepository.log("✖ MediaProjection no soportado en este dispositivo", level = LogLevel.ERROR)
                return
            }
            pendingMirrorAccessory = acc
            SessionRepository.log("solicitando permiso de captura de pantalla para Espejo real…")
            screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
        } else {
            ProjectionForegroundService.startUsb(this, acc, forcedVariant, targetMode, powerProfile, snifferEnabled)
        }
    }

    private fun requestUsbPermission(acc: UsbAccessory) {
        val pi = PendingIntent.getBroadcast(
            this, 0,
            Intent(ACTION_USB_PERMISSION).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0),
        )
        SessionRepository.log("solicitando permiso USB para ${acc.model ?: acc.manufacturer ?: "AOA"}")
        SessionRepository.setConnectionHint("Acepta el permiso USB que aparece en pantalla para conectar.")
        usbManager.requestPermission(acc, pi)
    }

    override fun onDestroy() {
        stopLocalPreview()
        runCatching { unregisterReceiver(permissionReceiver) }
        super.onDestroy()
    }

    companion object {
        private const val ACTION_USB_PERMISSION = "com.carro.qdlink.USB_PERMISSION"
        const val EXTRA_OPEN_CAR_MODE = "open_car_mode"
    }
}

@Composable
private fun ControlPanelScreen(
    forced: DialectDetector.Variant?,
    mode: ProjectionMode,
    powerProfile: PowerProfile,
    snifferEnabled: Boolean,
    permStatus: PermissionStatus,
    onForcedChange: (DialectDetector.Variant?) -> Unit,
    onModeChange: (ProjectionMode) -> Unit,
    onPowerProfileChange: (PowerProfile) -> Unit,
    onSnifferToggle: () -> Unit,
    onScanUsb: () -> Unit,
    onScanUsbMirror: () -> Unit,
    onSendProbe: () -> Unit,
    onStartTcp: (String, Int) -> Unit,
    onStop: () -> Unit,
    onSendToBackground: () -> Unit,
    onPreviewLocal: () -> Unit,
    onCopyLogs: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenNotifListenerSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
) {
    val state by SessionRepository.state.collectAsState()
    val accessory by SessionRepository.accessory.collectAsState()
    val logEntries by SessionRepository.logEntries.collectAsState()
    val sniffer by SessionRepository.snifferFile.collectAsState()
    val videoStats by SessionRepository.videoStats.collectAsState()
    val hint by SessionRepository.connectionHint.collectAsState()
    val bridgeStatus by SessionRepository.bridgeStatus.collectAsState()
    val ui by SessionRepository.launcherUi.collectAsState()

    var host by remember { mutableStateOf("127.0.0.1") }
    var port by remember { mutableStateOf("5000") }
    var showAdvanced by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    var logFilter by remember { mutableStateOf(LogFilter.ALL) }
    var autoScroll by remember { mutableStateOf(true) }
    val listState = rememberLazyListState()

    val isRunning = state !is SessionState.Idle && state !is SessionState.Closed
    val filteredLogs = remember(logEntries, logFilter) {
        when (logFilter) {
            LogFilter.ALL -> logEntries
            LogFilter.ERRORS -> logEntries.filter { it.level == LogLevel.ERROR || it.level == LogLevel.WARN }
            LogFilter.FRAMES -> logEntries.filter { it.level == LogLevel.FRAME }
        }
    }

    LaunchedEffect(filteredLogs.size, autoScroll) {
        if (autoScroll && filteredLogs.isNotEmpty()) {
            listState.scrollToItem(filteredLogs.size - 1)
        }
    }

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // 1. Tarjeta principal de estado (clara y sin texto amontonado)
        ConnectionStatusCard(
            state = state,
            hint = hint,
            bridgeStatus = bridgeStatus,
            accessory = accessory,
            videoStats = videoStats,
            thermalLabel = ui.thermalLabel,
            btSummary = ui.bluetooth.summary(),
            snifferPath = sniffer,
        )

        // 2. Acciones principales: Modo Android Auto directo sin radio O proyectar por USB
        Button(
            onClick = onPreviewLocal,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4285F4), contentColor = Color.White),
        ) {
            Text("Abrir Modo Android Auto (Maps · Spotify)", fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }

        if (!isRunning) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onScanUsbMirror,
                    modifier = Modifier.weight(1.3f).height(44.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A), contentColor = Color.White),
                ) {
                    Text("Conectar USB (Maps · Spotify)", fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1)
                }
                OutlinedButton(
                    onClick = onScanUsb,
                    modifier = Modifier.weight(0.7f).height(44.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Color(0xFF3B82F6)),
                ) {
                    Text("Solo tablero", color = Color(0xFF93C5FD), fontWeight = FontWeight.SemiBold, fontSize = 11.sp, maxLines = 1)
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onSendToBackground,
                    modifier = Modifier.weight(1f).height(42.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB)),
                ) {
                    Text("Segundo plano", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = onStop,
                    modifier = Modifier.height(42.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.7f)),
                ) {
                    Text("Detener USB", color = Color(0xFFFCA5A5), fontSize = 13.sp)
                }
            }
        }

        // 3. Acciones secundarias simples
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state is SessionState.Detecting || state is SessionState.Handshaking) {
                OutlinedButton(onClick = onSendProbe) { Text("Reintentar saludo", fontSize = 12.sp) }
            }
            TextButton(onClick = { showHelp = !showHelp }) {
                Text(if (showHelp) "Ocultar guía" else "¿Qué hace cada botón?", fontSize = 12.sp)
            }
            TextButton(onClick = { showAdvanced = !showAdvanced }) {
                Text(if (showAdvanced) "Ocultar avanzadas ▲" else "Avanzadas ▼", fontSize = 12.sp)
            }
        }

        // 4. Permisos del teléfono (solo lo esencial, con estado visual claro)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PermissionBadgeButton("Superposición", permStatus.overlay, onOpenOverlaySettings)
            PermissionBadgeButton("Táctil (Accesib.)", permStatus.accessibility, onOpenAccessibilitySettings)
            PermissionBadgeButton("Música (Notif.)", permStatus.notificationListener, onOpenNotifListenerSettings)
        }

        // 5. Guía rápida desplegable (explica cada botón en español sencillo)
        if (showHelp) {
            Surface(
                color = Color(0xFF141B29),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, Color(0xFF2B3A55)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Guía rápida de botones", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF93C5FD))
                    HelpLine("Abrir Modo Android Auto", "Abre la interfaz estilo Android Auto (Coolwalk) en tu teléfono con accesos directos a Google Maps, Waze y Spotify, sin necesitar la radio.")
                    HelpLine("Conectar USB (Maps · Spotify)", "Proyecta la pantalla real de tu teléfono al carro (MediaProjection) con dock flotante para usar Google Maps, Waze y Spotify reales.")
                    HelpLine("Solo tablero", "Proyecta únicamente el tablero Coolwalk en un display virtual independiente por QDLink.")
                    HelpLine("Segundo plano", "Minimiza la app y deja la conexión USB esperando en la notificación.")
                    HelpLine("Táctil (Accesib.) / Música", "Permisos para controlar toques desde el carro y ver la canción actual.")
                }
            }
        }

        // 6. Opciones avanzadas desplegables (ocultas por defecto para mantener la pantalla simple)
        if (showAdvanced) {
            Surface(
                color = Color(0xFF161B24),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, Color(0xFF2A3242)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Modo, energía y sniffer", fontSize = 11.sp, color = Color(0xFF9CA3AF))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FilterChip(mode == ProjectionMode.LAUNCHER, { onModeChange(ProjectionMode.LAUNCHER) }, { Text("Tablero") })
                        FilterChip(mode == ProjectionMode.SCREEN_MIRROR, { onModeChange(ProjectionMode.SCREEN_MIRROR) }, { Text("Espejo real") })
                        FilterChip(mode == ProjectionMode.DIAGNOSTIC, { onModeChange(ProjectionMode.DIAGNOSTIC) }, { Text("Test Video") })
                        FilterChip(mode == ProjectionMode.AA_BRIDGE, { onModeChange(ProjectionMode.AA_BRIDGE) }, { Text("Puente AA") })
                        FilterChip(snifferEnabled, onSnifferToggle, { Text(if (snifferEnabled) "Sniffer: ON" else "Sniffer: OFF") })
                    }

                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PowerProfile.entries.forEach { p ->
                            FilterChip(powerProfile == p, { onPowerProfileChange(p) }, { Text(p.label) })
                        }
                        FilterChip(forced == null, { onForcedChange(null) }, { Text("Proto: Auto") })
                        DialectDetector.Variant.entries.forEach { v ->
                            FilterChip(forced == v, { onForcedChange(v) }, { Text(v.name) })
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(host, { host = it }, Modifier.width(140.dp), label = { Text("Host TCP") }, singleLine = true)
                        OutlinedTextField(port, { port = it.filter(Char::isDigit) }, Modifier.width(86.dp), label = { Text("Puerto") }, singleLine = true)
                        OutlinedButton(onClick = { onStartTcp(host, port.toIntOrNull() ?: 5000) }) {
                            Text("TCP")
                        }
                    }
                }
            }
        }

        // 7. Barra de filtros y acciones del registro (logs)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Logs:", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF9CA3AF))
            LogFilter.entries.forEach { f ->
                val count = when (f) {
                    LogFilter.ALL -> logEntries.size
                    LogFilter.ERRORS -> logEntries.count { it.level == LogLevel.ERROR || it.level == LogLevel.WARN }
                    LogFilter.FRAMES -> logEntries.count { it.level == LogLevel.FRAME }
                }
                FilterChip(
                    selected = logFilter == f,
                    onClick = { logFilter = f },
                    label = { Text("${f.label} ($count)", fontSize = 11.sp) },
                )
            }
            FilterChip(
                selected = autoScroll,
                onClick = { autoScroll = !autoScroll },
                label = { Text("Auto", fontSize = 11.sp) },
            )
            OutlinedButton(onClick = onCopyLogs) { Text("Copiar", fontSize = 11.sp) }
            OutlinedButton(onClick = { SessionRepository.clearLog() }) { Text("Limpiar", fontSize = 11.sp) }
        }

        // 8. Consola de logs en vivo siempre visible
        Surface(
            color = Color(0xFF090B0E),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, Color(0xFF222834)),
            modifier = Modifier.fillMaxWidth().weight(1f),
        ) {
            if (filteredLogs.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "Sin eventos aún. Conecta el cable USB y pulsa 'Conectar USB (Maps · Spotify)'.",
                        color = Color(0xFF6B7280),
                        fontSize = 12.sp,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(filteredLogs, key = { it.id }) { entry ->
                        val color = when (entry.level) {
                            LogLevel.ERROR -> Color(0xFFFF6B6B)
                            LogLevel.WARN -> Color(0xFFFFD166)
                            LogLevel.SUCCESS -> Color(0xFF6BCB77)
                            LogLevel.FRAME -> Color(0xFF4CC9F0)
                            LogLevel.INFO -> Color(0xFFD1D5DB)
                        }
                        Text(
                            text = entry.formatted,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            color = color,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HelpLine(title: String, desc: String) {
    Text(
        text = "• $title: $desc",
        fontSize = 11.sp,
        lineHeight = 14.sp,
        color = Color(0xFFD1D5DB),
    )
}

@Composable
private fun ConnectionStatusCard(
    state: SessionState,
    hint: String?,
    bridgeStatus: String?,
    accessory: AccessoryInfo?,
    videoStats: String,
    thermalLabel: String,
    btSummary: String,
    snifferPath: String?,
) {
    val (title, badgeColor) = when (state) {
        SessionState.Idle -> "DESCONECTADO" to Color(0xFF6B7280)
        SessionState.Connecting -> "CONECTANDO…" to Color(0xFF38BDF8)
        SessionState.Detecting -> "ESPERANDO RADIO…" to Color(0xFFF59E0B)
        is SessionState.Handshaking -> "HANDSHAKE · ${state.dialect}" to Color(0xFFA78BFA)
        is SessionState.Active -> "CONECTADO · ${state.dialect}" to Color(0xFF22C55E)
        is SessionState.Closed -> "DESCONECTADO" to Color(0xFFEF4444)
    }

    Surface(
        color = Color(0xFF151922),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(badgeColor))
                Text(
                    "QDLink · Geely Emgrand",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    color = badgeColor.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.55f)),
                ) {
                    Text(
                        title,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 10.sp,
                        color = badgeColor,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            val detailText = bridgeStatus ?: hint
            if (!detailText.isNullOrBlank()) {
                Text(detailText, fontSize = 12.sp, color = Color(0xFFE5E7EB))
            }

            Text(
                "USB: ${accessory?.let { "${it.manufacturer ?: "?"} / ${it.model ?: "?"}" } ?: "Sin cable"} · BT: $btSummary",
                fontSize = 11.sp,
                color = Color(0xFF9CA3AF),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "Video: $videoStats · $thermalLabel",
                fontSize = 11.sp,
                color = Color(0xFF9CA3AF),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (snifferPath != null) {
                Text(
                    "Sniffer: $snifferPath",
                    fontSize = 10.sp,
                    color = Color(0xFF60A5FA),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun PermissionBadgeButton(label: String, granted: Boolean, onClick: () -> Unit) {
    val dotColor = if (granted) Color(0xFF22C55E) else Color(0xFFF59E0B)
    OutlinedButton(
        onClick = onClick,
        border = BorderStroke(1.dp, dotColor.copy(alpha = 0.6f)),
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor))
        Spacer(Modifier.width(6.dp))
        Text(if (granted) "$label ✓" else "$label !", fontSize = 11.sp)
    }
}
