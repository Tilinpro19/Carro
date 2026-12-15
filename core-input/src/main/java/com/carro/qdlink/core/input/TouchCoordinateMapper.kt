package com.carro.qdlink.core.input

/**
 * Transformación lineal de coordenadas crudas de la radio a píxeles del VirtualDisplay.
 *
 * Ejemplo: digitalizador 0..4095 × 0..4095 → video 1280×720.
 * Soporta intercambio e inversión de ejes para paneles montados rotados.
 */
data class TouchCoordinateMapper(
    val sourceMaxX: Int,
    val sourceMaxY: Int,
    val targetWidth: Int,
    val targetHeight: Int,
    val swapXY: Boolean = false,
    val invertX: Boolean = false,
    val invertY: Boolean = false,
    /** Desplazamiento en píxeles destino (calibración fina). */
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
) {
    init {
        require(sourceMaxX > 0 && sourceMaxY > 0 && targetWidth > 0 && targetHeight > 0)
    }

    data class Point(val x: Float, val y: Float)

    fun map(rawX: Int, rawY: Int): Point {
        var sx = rawX.toFloat()
        var sy = rawY.toFloat()
        var maxX = sourceMaxX.toFloat()
        var maxY = sourceMaxY.toFloat()
        if (swapXY) { sx = sy.also { sy = sx }; maxX = maxY.also { maxY = maxX } }
        var nx = (sx / maxX).coerceIn(0f, 1f)
        var ny = (sy / maxY).coerceIn(0f, 1f)
        if (invertX) nx = 1f - nx
        if (invertY) ny = 1f - ny
        val x = (nx * (targetWidth - 1) + offsetX).coerceIn(0f, (targetWidth - 1).toFloat())
        val y = (ny * (targetHeight - 1) + offsetY).coerceIn(0f, (targetHeight - 1).toFloat())
        return Point(x, y)
    }

    companion object {
        /** Mapeo 1:1 (la radio ya reporta coordenadas en píxeles de video). */
        fun identity(width: Int, height: Int) = TouchCoordinateMapper(width - 1, height - 1, width, height)

        /**
         * Mapea un punto en el frame de video proyectado ([videoWidth]×[videoHeight]) a coordenadas
         * reales de la pantalla física del teléfono ([screenWidth]×[screenHeight]), compensando
         * el letterboxing/pillarboxing que aplica `MediaProjection` cuando las relaciones de
         * aspecto difieren (p. ej. teléfono 20:9 en radio 16:9 o 5:3, o en vertical).
         */
        fun mapMirrorToScreen(
            videoX: Float,
            videoY: Float,
            videoWidth: Int,
            videoHeight: Int,
            screenWidth: Int,
            screenHeight: Int,
        ): Point {
            val vw = videoWidth.coerceAtLeast(1).toFloat()
            val vh = videoHeight.coerceAtLeast(1).toFloat()
            val sw = screenWidth.coerceAtLeast(1).toFloat()
            val sh = screenHeight.coerceAtLeast(1).toFloat()

            val scale = minOf(vw / sw, vh / sh)
            val contentW = sw * scale
            val contentH = sh * scale
            val offsetX = (vw - contentW) * 0.5f
            val offsetY = (vh - contentH) * 0.5f

            val sx = ((videoX - offsetX) / scale).coerceIn(0f, sw - 1f)
            val sy = ((videoY - offsetY) / scale).coerceIn(0f, sh - 1f)
            return Point(sx, sy)
        }
    }
}
