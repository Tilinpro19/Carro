package com.carro.qdlink.ui.launcher

import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.Display
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * Ventana [Presentation] sobre el [Display] virtual privado capaz de hospedar Jetpack Compose
 * directamente desde un Service (sin requerir permiso de Superposición).
 *
 * Incluye [nudgeRedraw] para forzar un frame al encoder cuando la radio solicita keyframe
 * y la pantalla estaba estática (evita pantalla negra en la radio).
 */
class CarPresentation(
    outerContext: Context,
    display: Display,
    private val content: @Composable () -> Unit,
) : Presentation(outerContext.applicationContext, display), LifecycleOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private var nudgePixel: View? = null
    private var nudgeFlip = false

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedStateController.performAttach()
        savedStateController.performRestore(savedInstanceState)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)

        window?.apply {
            addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
            decorView.setViewTreeLifecycleOwner(this@CarPresentation)
            decorView.setViewTreeSavedStateRegistryOwner(this@CarPresentation)
        }

        val root = FrameLayout(context)
        val composeView = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(this@CarPresentation)
            setViewTreeSavedStateRegistryOwner(this@CarPresentation)
            setContent(content)
        }
        val pixel = View(context).apply { setBackgroundColor(Color.BLACK) }
        nudgePixel = pixel
        root.addView(composeView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(pixel, FrameLayout.LayoutParams(1, 1))
        setContentView(root)
    }

    /** Fuerza una pequeña invalidación visual para que MediaCodec emita un frame inmediatamente. */
    fun nudgeRedraw() {
        val p = nudgePixel ?: return
        nudgeFlip = !nudgeFlip
        p.setBackgroundColor(if (nudgeFlip) 0xFF010101.toInt() else Color.BLACK)
    }

    override fun onStart() {
        super.onStart()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    override fun onStop() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onStop()
    }

    override fun dismiss() {
        if (lifecycleRegistry.currentState != Lifecycle.State.DESTROYED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
        super.dismiss()
    }

    /** Inyecta un [MotionEvent] construido por `:core-input` en el árbol de vistas. */
    fun injectTouch(event: MotionEvent): Boolean =
        window?.decorView?.dispatchTouchEvent(event) ?: false
}
