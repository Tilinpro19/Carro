package com.carro.qdlink.ui.launcher

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Escena de prueba (Fase 2 + Fase 3):
 * - Reloj con milisegundos para medir latencia vidrio-a-vidrio con una foto simultánea.
 * - Contador real de FPS de Compose.
 * - Cuadrícula de relación de aspecto y marcas en esquinas + indicador del último toque/arrastre.
 */
@Composable
fun DiagnosticScene(
    resolutionLabel: String,
    thermalLabel: String,
    modifier: Modifier = Modifier,
) {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var fps by remember { mutableStateOf(0) }
    var lastTouch by remember { mutableStateOf<Offset?>(null) }
    val fmt = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }

    LaunchedEffect(Unit) {
        var frames = 0
        var windowStart = 0L
        while (true) {
            withFrameNanos { frameTime ->
                nowMs = System.currentTimeMillis()
                if (windowStart == 0L) windowStart = frameTime
                frames++
                if (frameTime - windowStart >= 1_000_000_000L) {
                    fps = frames
                    frames = 0
                    windowStart = frameTime
                }
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF0A0D12))
            .pointerInput(Unit) {
                detectTapGestures { offset -> lastTouch = offset }
            }
            .pointerInput(Unit) {
                detectDragGestures { change, _ -> lastTouch = change.position }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val cols = 16
            val rows = 9
            val stepX = size.width / cols
            val stepY = size.height / rows
            for (i in 0..cols) {
                val x = i * stepX
                drawLine(Color(0xFF1E293B), Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.5f)
            }
            for (j in 0..rows) {
                val y = j * stepY
                drawLine(Color(0xFF1E293B), Offset(0f, y), Offset(size.width, y), strokeWidth = 1.5f)
            }
            // Borde exterior y cruz central
            drawRect(Color(0xFF38BDF8), style = Stroke(width = 4f))
            drawLine(Color(0xFF38BDF8), Offset(size.width / 2f, 0f), Offset(size.width / 2f, size.height), 2f)
            drawLine(Color(0xFF38BDF8), Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), 2f)

            // Dianas en las 4 esquinas para calibración táctil
            val corners = listOf(
                Offset(48f, 48f),
                Offset(size.width - 48f, 48f),
                Offset(48f, size.height - 48f),
                Offset(size.width - 48f, size.height - 48f),
            )
            corners.forEach { c ->
                drawCircle(Color(0xFFF59E0B), radius = 24f, center = c, style = Stroke(width = 3f))
                drawCircle(Color(0xFFF59E0B), radius = 4f, center = c)
            }

            // Marca del último toque recibido
            lastTouch?.let { t ->
                drawCircle(Color(0xFF22C55E), radius = 36f, center = t, style = Stroke(width = 4f))
                drawCircle(Color(0xFF22C55E), radius = 8f, center = t)
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .background(Color(0xCC0F172A))
                .padding(horizontal = 32.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = fmt.format(Date(nowMs)),
                color = Color(0xFF38BDF8),
                fontSize = 54.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "$resolutionLabel  ·  $fps FPS  ·  $thermalLabel",
                color = Color(0xFFE2E8F0),
                fontSize = 20.sp,
                fontFamily = FontFamily.Monospace,
            )
            lastTouch?.let { t ->
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Toque: (${t.x.toInt()}, ${t.y.toInt()})",
                    color = Color(0xFF4ADE80),
                    fontSize = 18.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}
