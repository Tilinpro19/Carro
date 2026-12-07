package com.carro.qdlink.core.video

/** Perfiles de consumo energético para equilibrar fluidez y batería/temperatura. */
enum class PowerProfile(
    val label: String,
    val maxWidth: Int,
    val maxHeight: Int,
    val targetFps: Int,
    val targetBitrateBps: Int,
    val iFrameIntervalSec: Int,
    val repeatFrameAfterUs: Long,
) {
    /** Consumo mínimo: ideal para viajes largos cargando por USB. */
    ECO(
        label = "Eco (bajo consumo)",
        maxWidth = 1024,
        maxHeight = 600,
        targetFps = 24,
        targetBitrateBps = 2_500_000,
        iFrameIntervalSec = 2,
        repeatFrameAfterUs = 500_000, // 2 fps cuando la pantalla está quieta
    ),
    /** Equilibrio recomendado entre nitidez (720p) y consumo moderado. */
    BALANCED(
        label = "Balanceado (30 FPS)",
        maxWidth = 1280,
        maxHeight = 720,
        targetFps = 30,
        targetBitrateBps = 3_800_000,
        iFrameIntervalSec = 2,
        repeatFrameAfterUs = 500_000,
    ),
    /** Máxima fluidez (mayor uso de batería y calor). */
    PERFORMANCE(
        label = "Alto (60 FPS)",
        maxWidth = 1920,
        maxHeight = 720,
        targetFps = 60,
        targetBitrateBps = 6_000_000,
        iFrameIntervalSec = 1,
        repeatFrameAfterUs = 200_000,
    ),
}

/** Parámetros del stream H.264 hacia la radio. */
data class VideoConfig(
    val width: Int,
    val height: Int,
    val densityDpi: Int,
    val fps: Int = 30,
    val bitrateBps: Int = 3_800_000,
    val iFrameIntervalSec: Int = 2,
    /** Si la pantalla no cambia, repetir el último frame tras este tiempo (ahorra CPU/USB). */
    val repeatFrameAfterUs: Long = 500_000,
) {
    init {
        require(width > 0 && height > 0 && densityDpi > 0 && fps > 0 && bitrateBps > 0)
    }

    companion object {
        const val MIN_BITRATE = 2_000_000
        const val MAX_BITRATE = 6_000_000

        /** Construye una configuración respetando los límites del [PowerProfile] (múltiplos de 16). */
        fun fromProfile(
            requestedWidth: Int,
            requestedHeight: Int,
            densityDpi: Int,
            profile: PowerProfile,
        ): VideoConfig {
            val scale = minOf(
                1f,
                profile.maxWidth.toFloat() / requestedWidth,
                profile.maxHeight.toFloat() / requestedHeight,
            )
            val w = ((requestedWidth * scale).toInt() / 16).coerceAtLeast(1) * 16
            val h = ((requestedHeight * scale).toInt() / 16).coerceAtLeast(1) * 16
            return VideoConfig(
                width = w,
                height = h,
                densityDpi = densityDpi,
                fps = profile.targetFps,
                bitrateBps = profile.targetBitrateBps,
                iFrameIntervalSec = profile.iFrameIntervalSec,
                repeatFrameAfterUs = profile.repeatFrameAfterUs,
            )
        }
    }
}

/** Unidad de acceso codificada (Annex-B, con start codes). Los keyframes llevan SPS/PPS delante. */
class EncodedFrame(val data: ByteArray, val ptsUs: Long, val keyFrame: Boolean) {
    override fun toString() = "EncodedFrame(${data.size} B, pts=$ptsUs, key=$keyFrame)"
}
