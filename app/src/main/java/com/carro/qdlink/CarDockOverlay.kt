package com.carro.qdlink

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Barra lateral flotante ultra ligera estilo Android Auto Coolwalk.
 *
 * Usa Views nativas de Android (sin Compose) para consumir prácticamente 0% de CPU/RAM
 * mientras corren Google Maps, Waze o Spotify en primer plano. Permite saltar entre apps
 * y controlar la música con un toque directamente desde la pantalla del carro.
 */
class CarDockOverlay(
    private val context: Context,
    private val onPlayPause: () -> Unit,
    private val onNext: () -> Unit,
    private val onOpenHome: () -> Unit,
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootView: View? = null
    private var expandedPanel: LinearLayout? = null
    private var collapsedTab: TextView? = null
    private var clockView: TextView? = null
    private var playPauseView: TextView? = null
    private var collapsed = false
    private var showing = false

    private val clockTicker = object : Runnable {
        override fun run() {
            clockView?.text = currentTime()
            if (showing) mainHandler.postDelayed(this, 30_000L)
        }
    }

    fun show(): Boolean {
        if (showing) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !Settings.canDrawOverlays(context)) {
            return false
        }
        val wm = windowManager ?: return false

        mainHandler.post {
            if (showing) return@post
            val container = buildDockView()
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                x = dp(6)
                y = 0
            }
            runCatching {
                wm.addView(container, params)
                rootView = container
                showing = true
                mainHandler.post(clockTicker)
            }.onFailure { err ->
                SessionRepository.log("⚠ no se pudo mostrar el Dock flotante: ${err.message}", level = LogLevel.WARN)
            }
        }
        return true
    }

    fun updatePlaying(isPlaying: Boolean) {
        mainHandler.post {
            playPauseView?.text = if (isPlaying) "❚❚" else "▶"
        }
    }

    fun dismiss() {
        mainHandler.post {
            mainHandler.removeCallbacks(clockTicker)
            val v = rootView
            rootView = null
            expandedPanel = null
            collapsedTab = null
            clockView = null
            playPauseView = null
            showing = false
            collapsed = false
            if (v != null) {
                runCatching { windowManager?.removeViewImmediate(v) }
            }
        }
    }

    private fun buildDockView(): View {
        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(6), dp(8), dp(6), dp(8))
            background = GradientDrawable().apply {
                setColor(0xE810141D.toInt())
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), 0xFF283244.toInt())
            }
        }

        val clock = TextView(context).apply {
            text = currentTime()
            setTextColor(0xFFF8FAFC.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(6))
        }
        clockView = clock
        panel.addView(clock)

        panel.addView(
            dockButton("MAP", 0xFF4285F4.toInt(), Color.WHITE) {
                openMaps()
            }
        )
        panel.addView(
            dockButton("WAZE", 0xFF33CCFF.toInt(), 0xFF06131A.toInt()) {
                launchPackage("Waze", "com.waze")
            }
        )
        panel.addView(
            dockButton("SPOT", 0xFF1DB954.toInt(), 0xFF041309.toInt()) {
                launchPackage("Spotify", "com.spotify.music", fallbackPkg = "com.google.android.apps.youtube.music")
            }
        )

        val playBtn = dockButton("▶", 0xFF1F2937.toInt(), 0xFFF8FAFC.toInt(), textSp = 14f) {
            onPlayPause()
        }
        playPauseView = playBtn
        panel.addView(playBtn)

        panel.addView(
            dockButton("⏭", 0xFF1F2937.toInt(), 0xFFCBD5E1.toInt(), textSp = 13f) {
                onNext()
            }
        )

        panel.addView(
            dockButton("HOME", 0xFF2563EB.toInt(), Color.WHITE) {
                onOpenHome()
            }
        )

        panel.addView(
            dockButton("‹", 0xFF181E2A.toInt(), 0xFF94A3B8.toInt(), heightDp = 28, textSp = 16f) {
                toggleCollapsed(true)
            }
        )

        val tab = TextView(context).apply {
            text = "›"
            setTextColor(0xFFF8FAFC.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(0xCC10141D.toInt())
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), 0xFF4285F4.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(56))
            visibility = View.GONE
            setOnClickListener { toggleCollapsed(false) }
        }

        expandedPanel = panel
        collapsedTab = tab
        wrapper.addView(panel)
        wrapper.addView(tab)
        return wrapper
    }

    private fun toggleCollapsed(collapse: Boolean) {
        collapsed = collapse
        expandedPanel?.visibility = if (collapse) View.GONE else View.VISIBLE
        collapsedTab?.visibility = if (collapse) View.VISIBLE else View.GONE
    }

    private fun dockButton(
        label: String,
        bgColor: Int,
        fgColor: Int,
        heightDp: Int = 38,
        textSp: Float = 10f,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        text = label
        setTextColor(fgColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = dp(12).toFloat()
        }
        layoutParams = LinearLayout.LayoutParams(dp(46), dp(heightDp)).apply {
            topMargin = dp(4)
        }
        setOnClickListener { onClick() }
    }

    private fun openMaps() {
        val pm = context.packageManager
        val intent = pm.getLaunchIntentForPackage("com.google.android.apps.maps")
            ?: Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q="))
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        runCatching { context.startActivity(intent) }.onFailure {
            Toast.makeText(context, "Google Maps no está instalado", Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchPackage(name: String, pkg: String, fallbackPkg: String? = null) {
        val pm = context.packageManager
        val intent = pm.getLaunchIntentForPackage(pkg)
            ?: fallbackPkg?.let { pm.getLaunchIntentForPackage(it) }
        if (intent == null) {
            Toast.makeText(context, "$name no está instalado", Toast.LENGTH_SHORT).show()
            return
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        runCatching { context.startActivity(intent) }.onFailure {
            Toast.makeText(context, "No se pudo abrir $name", Toast.LENGTH_SHORT).show()
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()

    private fun currentTime(): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
}
