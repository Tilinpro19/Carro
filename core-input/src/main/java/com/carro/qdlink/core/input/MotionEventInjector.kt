package com.carro.qdlink.core.input

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent

/** Destino de los toques ya mapeados a píxeles del display proyectado. */
interface TouchSink {
    fun down(pointerId: Int, x: Float, y: Float)
    fun move(pointerId: Int, x: Float, y: Float)
    fun up(pointerId: Int, x: Float, y: Float)
    fun cancel()
}

/**
 * Construye secuencias MotionEvent coherentes (multitouch incluido) y las despacha a la
 * jerarquía de vistas de la Presentation mediante [dispatch] (p. ej. `decorView::dispatchTouchEvent`).
 *
 * Todo se ejecuta en el hilo principal, como exige el sistema de vistas.
 */
class MotionEventInjector(
    private val dispatch: (MotionEvent) -> Boolean,
    private val handler: Handler = Handler(Looper.getMainLooper()),
) : TouchSink {

    private data class P(val id: Int, var x: Float, var y: Float)

    private val pointers = LinkedHashMap<Int, P>()
    private var downTime = 0L

    override fun down(pointerId: Int, x: Float, y: Float) = post {
        if (pointers.containsKey(pointerId)) { pointers[pointerId]!!.apply { this.x = x; this.y = y }; return@post }
        if (pointers.isEmpty()) downTime = SystemClock.uptimeMillis()
        pointers[pointerId] = P(pointerId, x, y)
        val idx = pointers.keys.indexOf(pointerId)
        val action = if (pointers.size == 1) MotionEvent.ACTION_DOWN
        else MotionEvent.ACTION_POINTER_DOWN or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        emit(action)
    }

    override fun move(pointerId: Int, x: Float, y: Float) = post {
        val p = pointers[pointerId] ?: return@post
        if (p.x == x && p.y == y) return@post
        p.x = x; p.y = y
        emit(MotionEvent.ACTION_MOVE)
    }

    override fun up(pointerId: Int, x: Float, y: Float) = post {
        val p = pointers[pointerId] ?: return@post
        p.x = x; p.y = y
        val idx = pointers.keys.indexOf(pointerId)
        val action = if (pointers.size == 1) MotionEvent.ACTION_UP
        else MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        emit(action)
        pointers.remove(pointerId)
    }

    override fun cancel() = post {
        if (pointers.isEmpty()) return@post
        emit(MotionEvent.ACTION_CANCEL)
        pointers.clear()
    }

    private fun emit(action: Int) {
        val n = pointers.size
        val props = Array(n) { MotionEvent.PointerProperties() }
        val coords = Array(n) { MotionEvent.PointerCoords() }
        pointers.values.forEachIndexed { i, p ->
            props[i].id = p.id
            props[i].toolType = MotionEvent.TOOL_TYPE_FINGER
            coords[i].x = p.x
            coords[i].y = p.y
            coords[i].pressure = 1f
            coords[i].size = 1f
        }
        val ev = MotionEvent.obtain(
            downTime, SystemClock.uptimeMillis(), action, n, props, coords,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        try { dispatch(ev) } finally { ev.recycle() }
    }

    private inline fun post(crossinline block: () -> Unit) {
        if (Looper.myLooper() == handler.looper) block() else handler.post { block() }
    }
}
