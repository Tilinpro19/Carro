package com.carro.qdlink

import com.carro.qdlink.core.audio.BluetoothAudioStatus
import com.carro.qdlink.core.protocol.SessionState
import com.carro.qdlink.core.transport.AccessoryInfo
import com.carro.qdlink.ui.launcher.LauncherTab
import com.carro.qdlink.ui.launcher.LauncherUiState
import com.carro.qdlink.ui.launcher.NowPlayingState
import com.carro.qdlink.ui.launcher.VoiceState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ProjectionMode { LAUNCHER, SCREEN_MIRROR, DIAGNOSTIC, AA_BRIDGE }

enum class LogLevel { INFO, SUCCESS, WARN, ERROR, FRAME }

data class LogEntry(
    val id: Long,
    val timestamp: String,
    val level: LogLevel,
    val message: String,
) {
    val formatted: String get() = if (timestamp.isNotEmpty()) "$timestamp $message" else message
}

/** Estado observable compartido entre el servicio, la Presentation proyectada y la Activity. */
object SessionRepository {
    private const val MAX_LINES = 400
    private val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private var nextLogId = 1L

    private val _state = MutableStateFlow<SessionState>(SessionState.Idle)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _accessory = MutableStateFlow<AccessoryInfo?>(null)
    val accessory: StateFlow<AccessoryInfo?> = _accessory.asStateFlow()

    private val _logEntries = MutableStateFlow<List<LogEntry>>(emptyList())
    val logEntries: StateFlow<List<LogEntry>> = _logEntries.asStateFlow()

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    private val _snifferFile = MutableStateFlow<String?>(null)
    val snifferFile: StateFlow<String?> = _snifferFile.asStateFlow()

    private val _videoStats = MutableStateFlow("0 frames")
    val videoStats: StateFlow<String> = _videoStats.asStateFlow()

    private val _connectionHint = MutableStateFlow<String?>("Conecta el cable USB al carro o pulsa Conectar USB.")
    val connectionHint: StateFlow<String?> = _connectionHint.asStateFlow()

    private val _bridgeStatus = MutableStateFlow<String?>(null)
    val bridgeStatus: StateFlow<String?> = _bridgeStatus.asStateFlow()

    private val _launcherUi = MutableStateFlow(LauncherUiState())
    val launcherUi: StateFlow<LauncherUiState> = _launcherUi.asStateFlow()

    fun setState(s: SessionState) { _state.value = s }
    fun setAccessory(a: AccessoryInfo?) { _accessory.value = a }
    fun setSnifferFile(path: String?) { _snifferFile.value = path }
    fun setVideoStats(text: String) { _videoStats.value = text }
    fun setConnectionHint(hint: String?) { _connectionHint.value = hint }
    fun setBridgeStatus(status: String?) { _bridgeStatus.value = status }

    fun selectTab(tab: LauncherTab) { _launcherUi.update { it.copy(selectedTab = tab) } }
    fun setNowPlaying(np: NowPlayingState) { _launcherUi.update { it.copy(nowPlaying = np) } }
    fun setBluetooth(bt: BluetoothAudioStatus) { _launcherUi.update { it.copy(bluetooth = bt) } }
    fun setVoice(v: VoiceState) { _launcherUi.update { it.copy(voice = v) } }
    fun setDestination(dest: String?) { _launcherUi.update { it.copy(activeDestination = dest) } }
    fun setResolution(label: String) { _launcherUi.update { it.copy(resolutionLabel = label) } }
    fun setThermal(label: String) { _launcherUi.update { it.copy(thermalLabel = "Térmico: $label") } }

    fun log(line: String, timestamp: Boolean = true, level: LogLevel = inferLevel(line)) {
        val time = if (timestamp) ts.format(Date()) else ""
        val entry = synchronized(this) {
            LogEntry(id = nextLogId++, timestamp = time, level = level, message = line)
        }
        _logEntries.update { (it + entry).takeLast(MAX_LINES) }
        _log.update { (it + entry.formatted).takeLast(MAX_LINES) }
    }

    fun clearLog() {
        _logEntries.value = emptyList()
        _log.value = emptyList()
    }

    private fun inferLevel(line: String): LogLevel = when {
        line.startsWith("✖") || line.contains("error", ignoreCase = true) ||
            line.contains("failed", ignoreCase = true) || line.contains("denegado", ignoreCase = true) -> LogLevel.ERROR
        line.startsWith("⚠") || line.contains("sin bytes", ignoreCase = true) ||
            line.contains("no reconocido", ignoreCase = true) || line.contains("silent", ignoreCase = true) -> LogLevel.WARN
        line.startsWith("✔") || line.contains("activa", ignoreCase = true) ||
            line.contains("concedido", ignoreCase = true) || line.contains("conectado", ignoreCase = true) -> LogLevel.SUCCESS
        line.startsWith("⇐") || line.startsWith("⇒") || line.startsWith("<<") || line.startsWith(">>") -> LogLevel.FRAME
        else -> LogLevel.INFO
    }
}
