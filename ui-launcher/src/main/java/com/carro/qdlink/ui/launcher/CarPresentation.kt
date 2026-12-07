package com.carro.qdlink.ui.launcher

import android.app.Presentation
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Display
import android.view.MotionEvent
import android.view.WindowManager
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
 * Ventana [Presentation] sobre el [Display] virtual capaz de hospedar Jetpack Compose
 * directamente desde un Service (sin Activity).
 *
 * Expone [injectTouch] para que `:core-input` despache [MotionEvent]s a la jerarquía de vistas.
 */
class CarPresentation(
    outerContext: Context,
    display: Display,
    private val content: @Composable () -> Unit,
) : Presentation(outerContext, display), LifecycleOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedStateController.performAttach()
        savedStateController.performRestore(savedInstanceState)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)

        window?.apply {
            // Sin FLAG_KEEP_SCREEN_ON para permitir que la pantalla física del teléfono se apague y ahorre batería.
            addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
            // Desde un Service en Android 8+, usar TYPE_APPLICATION_OVERLAY si el permiso está concedido.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && Settings.canDrawOverlays(context)) {
                setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            }
            decorView.setViewTreeLifecycleOwner(this@CarPresentation)
            decorView.setViewTreeSavedStateRegistryOwner(this@CarPresentation)
        }

        val composeView = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(this@CarPresentation)
            setViewTreeSavedStateRegistryOwner(this@CarPresentation)
            setContent(content)
        }
        setContentView(composeView)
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
