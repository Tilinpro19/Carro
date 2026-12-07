package com.carro.qdlink.ui.launcher

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import java.io.File

/**
 * Mapa automotriz oscuro (osmdroid + OpenStreetMap) sin requerir API keys.
 * Aplica una matriz de color oscura de alto contraste para conducción nocturna/diurna.
 */
@SuppressLint("MissingPermission")
@Composable
fun MapPanel(
    activeDestination: String?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val inPreview = LocalInspectionMode.current
    var mapRef by remember { mutableStateOf<MapView?>(null) }
    var currentLocation by remember { mutableStateOf<GeoPoint?>(null) }
    var speedKmh by remember { mutableStateOf(if (inPreview) 54 else 0) }

    if (!inPreview) {
        // Configurar caché acotada de osmdroid para ahorrar RAM, disco e hilos.
        remember(context) {
            Configuration.getInstance().apply {
                userAgentValue = context.packageName
                osmdroidBasePath = File(context.cacheDir, "osmdroid")
                osmdroidTileCache = File(context.cacheDir, "osmdroid/tiles")
                tileDownloadThreads = 2
                tileFileSystemCacheMaxBytes = 40L * 1024L * 1024L
                tileFileSystemCacheTrimBytes = 30L * 1024L * 1024L
            }
            true
        }

        // Seguimiento GPS eficiente (reutiliza el marcador en lugar de recrearlo en cada actualización).
        DisposableEffect(context) {
            val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            val lm = context.getSystemService(LocationManager::class.java)
            var vehicleMarker: Marker? = null
            val listener = LocationListener { loc: Location ->
                val pt = GeoPoint(loc.latitude, loc.longitude)
                currentLocation = pt
                speedKmh = (loc.speed * 3.6f).toInt().coerceAtLeast(0)
                mapRef?.let { mv ->
                    mv.controller.animateTo(pt)
                    val marker = vehicleMarker ?: Marker(mv).apply {
                        id = "me"
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                        title = "Vehículo"
                        mv.overlays.add(this)
                        vehicleMarker = this
                    }
                    marker.position = pt
                    mv.invalidate()
                }
            }
            if (lm != null && (hasFine || hasCoarse)) {
                runCatching {
                    val last = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                        ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                    if (last != null) {
                        currentLocation = GeoPoint(last.latitude, last.longitude)
                    }
                    if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 3000L, 5f, listener)
                    } else if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                        lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000L, 10f, listener)
                    }
                }
            }
            onDispose { runCatching { lm?.removeUpdates(listener) } }
        }
    }

    Box(modifier = modifier.fillMaxSize().background(Color(0xFF0F172A))) {
        if (inPreview) {
            PreviewVectorMap(Modifier.fillMaxSize())
        } else {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    MapView(ctx).apply {
                        setTileSource(TileSourceFactory.MAPNIK)
                        setMultiTouchControls(true)
                        // Matriz de inversión + tinte azulado oscuro para modo noche automotriz.
                        val darkMatrix = ColorMatrix(
                            floatArrayOf(
                                -0.85f, 0f, 0f, 0f, 220f,
                                0f, -0.85f, 0f, 0f, 225f,
                                0f, 0f, -0.78f, 0f, 235f,
                                0f, 0f, 0f, 1f, 0f,
                            )
                        )
                        overlayManager.tilesOverlay.setColorFilter(ColorMatrixColorFilter(darkMatrix))
                        controller.setZoom(16.0)
                        controller.setCenter(currentLocation ?: GeoPoint(-12.0464, -77.0428))
                        mapRef = this
                    }
                },
                onRelease = { mv ->
                    mv.onDetach()
                    if (mapRef === mv) mapRef = null
                },
            )
        }

        // Banner superior táctico de misión / navegación (Super Tierra)
        if (!activeDestination.isNullOrBlank()) {
            Surface(
                color = Color(0xEC101216),
                shape = HudPalette.CutButton,
                border = BorderStroke(1.5.dp, HudPalette.HelldiverYellow),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(16.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.Default.Navigation, contentDescription = null, tint = HudPalette.HelldiverYellow)
                    Column {
                        Text(
                            "ZONA DE EXTRACCIÓN // ↑ ↓ → ← ↑",
                            color = HudPalette.HelldiverYellow,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFamily = FontFamily.Monospace,
                        )
                        Text(
                            activeDestination.uppercase(java.util.Locale.ROOT),
                            color = HudPalette.TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }

        // Velocímetro táctico Helldivers con barra segmentada amarillo → ámbar → rojo
        Surface(
            color = Color(0xEC101216),
            shape = HudPalette.CutButton,
            border = BorderStroke(1.5.dp, HudPalette.HelldiverYellow),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(16.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "%02d".format(speedKmh),
                    color = HudPalette.HelldiverYellow,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    "KM/H",
                    color = HudPalette.TextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = FontFamily.Monospace,
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    val lit = ((speedKmh / 14f).toInt()).coerceIn(0, 10)
                    for (i in 0 until 10) {
                        val segColor = when {
                            i >= lit -> Color(0xFF262B34)
                            i >= 8 -> HudPalette.StratagemRed
                            i >= 5 -> HudPalette.TacticalAmber
                            else -> HudPalette.HelldiverYellow
                        }
                        Box(Modifier.width(7.dp).height(6.dp).background(segColor))
                    }
                }
            }
        }

        // Controles tácticos de mapa (zoom y recentrar)
        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val btnColors = IconButtonDefaults.filledIconButtonColors(
                containerColor = Color(0xEC15181E),
                contentColor = HudPalette.HelldiverYellow,
            )
            FilledIconButton(
                onClick = { mapRef?.controller?.zoomIn() },
                shape = HudPalette.CutButton,
                colors = btnColors,
                modifier = Modifier
                    .size(52.dp)
                    .border(1.5.dp, HudPalette.HelldiverYellow.copy(alpha = 0.7f), HudPalette.CutButton),
            ) { Icon(Icons.Default.Add, contentDescription = "Acercar") }

            FilledIconButton(
                onClick = { mapRef?.controller?.zoomOut() },
                shape = HudPalette.CutButton,
                colors = btnColors,
                modifier = Modifier
                    .size(52.dp)
                    .border(1.5.dp, HudPalette.HelldiverYellow.copy(alpha = 0.7f), HudPalette.CutButton),
            ) { Icon(Icons.Default.Remove, contentDescription = "Alejar") }

            FilledIconButton(
                onClick = { currentLocation?.let { mapRef?.controller?.animateTo(it) } },
                shape = HudPalette.CutButton,
                colors = btnColors,
                modifier = Modifier
                    .size(52.dp)
                    .border(1.5.dp, HudPalette.HelldiverYellow.copy(alpha = 0.7f), HudPalette.CutButton),
            ) { Icon(Icons.Default.MyLocation, contentDescription = "Recentrar") }
        }
    }
}

@Composable
private fun PreviewVectorMap(modifier: Modifier = Modifier) {
    Canvas(modifier.background(Color(0xFF0C0F14))) {
        val w = size.width
        val h = size.height
        // Cuadrícula táctica de radar
        for (i in 1..7) {
            val x = w * i / 8f
            drawLine(Color(0xFF1D222B), Offset(x, 0f), Offset(x, h), strokeWidth = 4f)
        }
        for (j in 1..5) {
            val y = h * j / 6f
            drawLine(Color(0xFF1D222B), Offset(0f, y), Offset(w, y), strokeWidth = 4f)
        }
        // Avenidas principales
        drawLine(Color(0xFF2B3240), Offset(0f, h * 0.42f), Offset(w, h * 0.42f), strokeWidth = 16f)
        drawLine(Color(0xFF2B3240), Offset(w * 0.48f, 0f), Offset(w * 0.48f, h), strokeWidth = 16f)
        // Ruta táctica amarillo Super Tierra (halo + núcleo)
        val route = Path().apply {
            moveTo(w * 0.48f, h * 0.85f)
            lineTo(w * 0.48f, h * 0.42f)
            lineTo(w * 0.85f, h * 0.42f)
            lineTo(w * 0.85f, h * 0.18f)
        }
        drawPath(route, Color(0x44FFE81F), style = Stroke(width = 24f, cap = StrokeCap.Round))
        drawPath(route, HudPalette.HelldiverYellow, style = Stroke(width = 10f, cap = StrokeCap.Round))
        // Baliza orbital azul de extracción (destino)
        val dst = Offset(w * 0.85f, h * 0.18f)
        drawCircle(Color(0x4438BDF8), radius = 30f, center = dst)
        drawCircle(HudPalette.OrbitalBlue, radius = 12f, center = dst)
        // Marcador del vehículo
        val car = Offset(w * 0.48f, h * 0.65f)
        drawCircle(Color(0x44FFE81F), radius = 34f, center = car)
        drawCircle(HudPalette.HelldiverYellow, radius = 15f, center = car)
        drawCircle(HudPalette.VoidBg, radius = 6f, center = car)
    }
}
