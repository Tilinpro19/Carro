package com.carro.qdlink.core.video

import android.content.Context
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Política pura de degradación térmica (Fase 6), testeable en JVM. */
object ThermalPolicy {
    // Valores idénticos a PowerManager.THERMAL_STATUS_* para pruebas sin Android.
    const val STATUS_NONE = 0
    const val STATUS_LIGHT = 1
    const val STATUS_MODERATE = 2
    const val STATUS_SEVERE = 3
    const val STATUS_CRITICAL = 4

    fun adapt(base: VideoConfig, thermalStatus: Int): VideoConfig = when {
        thermalStatus >= STATUS_SEVERE -> base.copy(
            fps = minOf(base.fps, 15),
            bitrateBps = minOf(base.bitrateBps, 1_500_000),
        )
        thermalStatus >= STATUS_MODERATE -> base.copy(
            fps = minOf(base.fps, 24),
            bitrateBps = minOf(base.bitrateBps, 2_500_000),
        )
        thermalStatus >= STATUS_LIGHT -> base.copy(
            fps = minOf(base.fps, 30),
            bitrateBps = minOf(base.bitrateBps, 3_500_000),
        )
        else -> base
    }

    fun label(thermalStatus: Int): String = when (thermalStatus) {
        STATUS_NONE -> "Normal"
        STATUS_LIGHT -> "Tibio (máx 30 FPS / 3.5 Mbps)"
        STATUS_MODERATE -> "Moderado (24 FPS / 2.5 Mbps)"
        STATUS_SEVERE -> "Alto (15 FPS / 1.5 Mbps)"
        else -> "Crítico (reducción máxima)"
    }
}

/**
 * Monitorea [PowerManager.getCurrentThermalStatus] (Android 10+) y reconfigura
 * el [VideoPipeline] automáticamente cuando el teléfono se calienta cargando por USB.
 */
class ThermalVideoController(
    context: Context,
    private val onStatusChanged: (status: Int, label: String) -> Unit = { _, _ -> },
) {
    private val pm = context.getSystemService(PowerManager::class.java)
    private val _status = MutableStateFlow(ThermalPolicy.STATUS_NONE)
    val status: StateFlow<Int> = _status.asStateFlow()

    private var listener: PowerManager.OnThermalStatusChangedListener? = null
    private var baseConfig: VideoConfig? = null
    private var pipeline: VideoPipeline? = null

    fun start(base: VideoConfig, target: VideoPipeline) {
        baseConfig = base
        pipeline = target
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val current = pm.currentThermalStatus
            applyStatus(current)
            val l = PowerManager.OnThermalStatusChangedListener { s -> applyStatus(s) }
            listener = l
            pm.addThermalStatusListener(l)
        } else {
            applyStatus(ThermalPolicy.STATUS_NONE)
        }
    }

    fun stop() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            listener?.let { runCatching { pm.removeThermalStatusListener(it) } }
        }
        listener = null
        pipeline = null
        baseConfig = null
    }

    private fun applyStatus(s: Int) {
        _status.value = s
        val label = ThermalPolicy.label(s)
        onStatusChanged(s, label)
        val base = baseConfig ?: return
        val adapted = ThermalPolicy.adapt(base, s)
        pipeline?.reconfigure(adapted)
    }
}
