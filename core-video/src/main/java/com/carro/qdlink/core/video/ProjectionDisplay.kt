package com.carro.qdlink.core.video

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.util.Log
import android.view.Display
import android.view.Surface

/**
 * Display virtual privado (sólo visible para esta app) cuyo contenido se dibuja sobre la
 * Surface de entrada del encoder. Sobre él se muestra una `Presentation` con la UI del auto.
 */
class ProjectionDisplay(
    context: Context,
    width: Int,
    height: Int,
    densityDpi: Int,
    surface: Surface?,
    name: String = "QDLink",
) {
    private val dm = context.getSystemService(DisplayManager::class.java)
    private val virtualDisplay: VirtualDisplay = create(name, width, height, densityDpi, surface)

    val display: Display get() = virtualDisplay.display
    val displayId: Int get() = virtualDisplay.display.displayId

    private fun create(name: String, w: Int, h: Int, dpi: Int, s: Surface?): VirtualDisplay {
        val preferred = DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        return try {
            dm.createVirtualDisplay(name, w, h, dpi, s, preferred)
        } catch (e: SecurityException) {
            Log.w("ProjectionDisplay", "PRESENTATION flag rejected, using private display", e)
            dm.createVirtualDisplay(name, w, h, dpi, s, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY)
        }
    }

    /** Cambia la Surface destino (p. ej. tras reiniciar el encoder) o la desconecta con null. */
    fun setSurface(surface: Surface?) { virtualDisplay.surface = surface }

    fun resize(width: Int, height: Int, densityDpi: Int) = virtualDisplay.resize(width, height, densityDpi)

    fun release() = virtualDisplay.release()
}
