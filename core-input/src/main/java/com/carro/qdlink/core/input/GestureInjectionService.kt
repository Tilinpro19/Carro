package com.carro.qdlink.core.input

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/**
 * (Opcional) Servicio de accesibilidad para inyectar gestos en apps de TERCEROS mostradas en el
 * display proyectado. Debe activarlo el usuario en Ajustes → Accesibilidad.
 * `setDisplayId` requiere Android 11+ (API 30).
 */
class GestureInjectionService : AccessibilityService() {

    override fun onServiceConnected() {
        instance = this
        Log.i(TAG, "connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun dispatchStroke(displayId: Int, path: Path, durationMs: Long): Boolean {
        val safeDuration = durationMs.coerceIn(35L, 2_500L)
        val builder = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, safeDuration))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) builder.setDisplayId(displayId)
        return dispatchGesture(builder.build(), null, null)
    }

    companion object {
        private const val TAG = "GestureInjection"
        @Volatile var instance: GestureInjectionService? = null
            private set
        val isAvailable: Boolean get() = instance != null
    }
}

/**
 * [TouchSink] que acumula el trazo de un dedo y lo despacha como gesto al levantarlo.
 * Suficiente para tap, swipe y drag; no reproduce multitouch.
 */
class AccessibilityTouchSink(private val displayId: () -> Int) : TouchSink {
    private var path: Path? = null
    private var startedAt = 0L
    private var activeId = -1

    @Synchronized
    override fun down(pointerId: Int, x: Float, y: Float) {
        if (activeId != -1) return
        activeId = pointerId
        startedAt = SystemClock.uptimeMillis()
        path = Path().apply { moveTo(x, y) }
    }

    @Synchronized
    override fun move(pointerId: Int, x: Float, y: Float) {
        if (pointerId == activeId) path?.lineTo(x, y)
    }

    @Synchronized
    override fun up(pointerId: Int, x: Float, y: Float) {
        if (pointerId != activeId) return
        val p = path ?: return
        p.lineTo(x, y)
        GestureInjectionService.instance?.dispatchStroke(displayId(), p, SystemClock.uptimeMillis() - startedAt)
        cancel()
    }

    @Synchronized
    override fun cancel() { path = null; activeId = -1 }
}
