package com.carro.qdlink.ui.launcher

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.carro.qdlink.core.audio.BluetoothAudioStatus
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LauncherTab { HOME, APPS, MAP, MEDIA, PHONE, DIAGNOSTIC }

data class LauncherUiState(
    val selectedTab: LauncherTab = LauncherTab.HOME,
    val nowPlaying: NowPlayingState = NowPlayingState(),
    val bluetooth: BluetoothAudioStatus = BluetoothAudioStatus(),
    val voice: VoiceState = VoiceState(),
    val activeDestination: String? = null,
    val resolutionLabel: String = "1280×720",
    val thermalLabel: String = "Térmico: Normal",
)

// Paleta táctica Helldivers 2 (Super Tierra: amarillo táctico, negro blindaje y azul orbital).
internal object HudPalette {
    val VoidBg = Color(0xFF0A0B0D)
    val RailBg = Color(0xFF101216)
    val PanelBg = Color(0xFF15181E)
    val PanelBorder = Color(0xFF333942)
    val HelldiverYellow = Color(0xFFFFE81F)
    val OrbitalBlue = Color(0xFF38BDF8)
    val StratagemRed = Color(0xFFE53935)
    val TacticalAmber = Color(0xFFF59E0B)
    val TextPrimary = Color(0xFFF5F5F0)
    val TextMuted = Color(0xFF9CA3AF)
    val CutPanel = CutCornerShape(topStart = 14.dp, bottomEnd = 14.dp, topEnd = 2.dp, bottomStart = 2.dp)
    val CutButton = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp, topEnd = 2.dp, bottomStart = 2.dp)
}

/** Franja diagonal de advertencia estilo Super Tierra (amarillo / negro). */
@Composable
internal fun HazardStripeBar(modifier: Modifier = Modifier) {
    Canvas(modifier.height(5.dp).fillMaxWidth().background(HudPalette.VoidBg)) {
        val stripeW = 14f
        var x = -size.height
        while (x < size.width + size.height) {
            drawLine(
                color = HudPalette.HelldiverYellow,
                start = Offset(x, size.height),
                end = Offset(x + size.height * 1.6f, 0f),
                strokeWidth = stripeW * 0.55f,
            )
            x += stripeW
        }
    }
}

/** Emblema vectorial minimalista estilo alas tácticas de Helldivers. */
@Composable
private fun HelldiverWingEmblem(modifier: Modifier = Modifier) {
    Canvas(modifier.size(width = 58.dp, height = 14.dp)) {
        val mid = size.width / 2f
        val y1 = 3f
        val y2 = 9f
        // Alas izquierda y derecha
        drawLine(HudPalette.HelldiverYellow, Offset(2f, y1), Offset(mid - 8f, y1), strokeWidth = 3f)
        drawLine(HudPalette.HelldiverYellow, Offset(8f, y2), Offset(mid - 8f, y2), strokeWidth = 2.5f)
        drawLine(HudPalette.HelldiverYellow, Offset(mid + 8f, y1), Offset(size.width - 2f, y1), strokeWidth = 3f)
        drawLine(HudPalette.HelldiverYellow, Offset(mid + 8f, y2), Offset(size.width - 8f, y2), strokeWidth = 2.5f)
        // Núcleo central
        drawCircle(HudPalette.TextPrimary, radius = 4.5f, center = Offset(mid, size.height / 2f))
    }
}

/**
 * Interfaz automotriz con estética táctica **Helldivers 2** (Fase 5 — Camino A) en Jetpack Compose.
 */
@Composable
fun AutomotiveLauncherScreen(
    state: LauncherUiState,
    onSelectTab: (LauncherTab) -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onVoiceClick: () -> Unit,
    onSpeakDemo: () -> Unit = {},
) {
    val context = LocalContext.current
    var clock by remember { mutableStateOf(formatTime()) }
    var batteryPct by remember { mutableIntStateOf(readBatteryPct(context)) }

    LaunchedEffect(Unit) {
        while (true) {
            clock = formatTime()
            batteryPct = readBatteryPct(context)
            delay(60_000)
        }
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            background = HudPalette.VoidBg,
            surface = HudPalette.PanelBg,
            primary = HudPalette.HelldiverYellow,
        )
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(HudPalette.VoidBg),
        ) {
            val compact = maxHeight < 500.dp
            Row(modifier = Modifier.fillMaxSize()) {
                SidebarRail(
                    clock = clock,
                    batteryPct = batteryPct,
                    bluetoothConnected = state.bluetooth.a2dpConnected,
                    selectedTab = state.selectedTab,
                    listening = state.voice.listening,
                    compact = compact,
                    onSelectTab = onSelectTab,
                    onVoiceClick = onVoiceClick,
                )

                // Divisoria vertical amarilla táctica
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(HudPalette.HelldiverYellow.copy(alpha = 0.65f)),
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(if (compact) 8.dp else 14.dp),
                ) {
                    when (state.selectedTab) {
                        LauncherTab.HOME -> SplitHomeView(
                            state = state,
                            compact = compact,
                            onPlayPause = onPlayPause,
                            onNext = onNext,
                            onPrevious = onPrevious,
                            onVoiceClick = onVoiceClick,
                            onSpeakDemo = onSpeakDemo,
                            onOpenApps = { onSelectTab(LauncherTab.APPS) },
                        )
                        LauncherTab.APPS -> CarAppsGridView(context = context, compact = compact)
                        LauncherTab.MAP -> MapPanel(
                            activeDestination = state.activeDestination,
                            modifier = Modifier
                                .clip(HudPalette.CutPanel)
                                .border(1.5.dp, HudPalette.HelldiverYellow.copy(alpha = 0.7f), HudPalette.CutPanel),
                        )
                        LauncherTab.MEDIA -> MediaFullView(
                            nowPlaying = state.nowPlaying,
                            onPlayPause = onPlayPause,
                            onNext = onNext,
                            onPrevious = onPrevious,
                        )
                        LauncherTab.PHONE -> PhoneQuickDialView(
                            bluetooth = state.bluetooth,
                            onDial = { number ->
                                val i = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                runCatching { context.startActivity(i) }
                            },
                        )
                        LauncherTab.DIAGNOSTIC -> DiagnosticScene(
                            resolutionLabel = state.resolutionLabel,
                            thermalLabel = state.thermalLabel,
                            modifier = Modifier
                                .clip(HudPalette.CutPanel)
                                .border(1.5.dp, HudPalette.HelldiverYellow.copy(alpha = 0.7f), HudPalette.CutPanel),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SidebarRail(
    clock: String,
    batteryPct: Int,
    bluetoothConnected: Boolean,
    selectedTab: LauncherTab,
    listening: Boolean,
    compact: Boolean,
    onSelectTab: (LauncherTab) -> Unit,
    onVoiceClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(if (compact) 76.dp else 96.dp)
            .fillMaxHeight()
            .background(HudPalette.RailBg)
            .padding(vertical = if (compact) 6.dp else 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // Bloque reloj + insignia Super Tierra
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (!compact) {
                HelldiverWingEmblem()
                Spacer(Modifier.height(4.dp))
            }
            Text(
                text = clock,
                color = HudPalette.HelldiverYellow,
                fontSize = if (compact) 16.sp else 23.sp,
                fontWeight = FontWeight.ExtraBold,
                fontFamily = FontFamily.Monospace,
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(
                    Icons.Default.Bluetooth,
                    contentDescription = "Bluetooth",
                    tint = if (bluetoothConnected) HudPalette.OrbitalBlue else Color(0xFF4B5563),
                    modifier = Modifier.size(if (compact) 12.dp else 15.dp),
                )
                Icon(
                    Icons.Default.BatteryStd,
                    contentDescription = "Batería",
                    tint = HudPalette.HelldiverYellow,
                    modifier = Modifier.size(if (compact) 12.dp else 15.dp),
                )
                Text(
                    "$batteryPct%",
                    color = HudPalette.TextMuted,
                    fontSize = if (compact) 10.sp else 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }

        // Botones tácticos de navegación (con scroll vertical si la pantalla es muy baja)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = if (compact) 4.dp else 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 8.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            RailButton(Icons.Default.Dashboard, "HUD", selectedTab == LauncherTab.HOME, compact) {
                onSelectTab(LauncherTab.HOME)
            }
            RailButton(Icons.Default.Apps, "APPS", selectedTab == LauncherTab.APPS, compact) {
                onSelectTab(LauncherTab.APPS)
            }
            RailButton(Icons.Default.Map, "MAPA", selectedTab == LauncherTab.MAP, compact) {
                onSelectTab(LauncherTab.MAP)
            }
            RailButton(Icons.Default.MusicNote, "AUDIO", selectedTab == LauncherTab.MEDIA, compact) {
                onSelectTab(LauncherTab.MEDIA)
            }
            RailButton(Icons.Default.Call, "COMMS", selectedTab == LauncherTab.PHONE, compact) {
                onSelectTab(LauncherTab.PHONE)
            }
            RailButton(Icons.Default.GridOn, "SYS", selectedTab == LauncherTab.DIAGNOSTIC, compact) {
                onSelectTab(LauncherTab.DIAGNOSTIC)
            }
        }

        // Botón Estratagema de Voz
        FilledIconButton(
            onClick = onVoiceClick,
            shape = HudPalette.CutButton,
            modifier = Modifier
                .size(if (compact) 42.dp else 58.dp)
                .border(
                    width = 1.5.dp,
                    color = if (listening) HudPalette.StratagemRed else HudPalette.HelldiverYellow,
                    shape = HudPalette.CutButton,
                ),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = if (listening) HudPalette.StratagemRed else HudPalette.HelldiverYellow,
                contentColor = if (listening) Color.White else HudPalette.VoidBg,
            ),
        ) {
            Icon(Icons.Default.Mic, contentDescription = "Voz", modifier = Modifier.size(if (compact) 20.dp else 28.dp))
        }
    }
}

@Composable
private fun RailButton(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(width = if (compact) 58.dp else 64.dp, height = if (compact) 40.dp else 64.dp)
            .clip(HudPalette.CutButton)
            .background(if (selected) HudPalette.HelldiverYellow else Color(0xFF181C23))
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) HudPalette.HelldiverYellow else HudPalette.PanelBorder,
                shape = HudPalette.CutButton,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (selected) HudPalette.VoidBg else HudPalette.TextPrimary,
                modifier = Modifier.size(if (compact) 17.dp else 24.dp),
            )
            Text(
                text = label,
                color = if (selected) HudPalette.VoidBg else HudPalette.TextMuted,
                fontSize = if (compact) 9.sp else 10.sp,
                fontWeight = FontWeight.ExtraBold,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

@Composable
private fun SplitHomeView(
    state: LauncherUiState,
    compact: Boolean,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onVoiceClick: () -> Unit,
    onSpeakDemo: () -> Unit,
    onOpenApps: () -> Unit,
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 14.dp),
    ) {
        // 60% / 65% Mapa Táctico Orbital
        MapPanel(
            activeDestination = state.activeDestination,
            modifier = Modifier
                .weight(if (compact) 0.56f else 0.65f)
                .fillMaxHeight()
                .clip(HudPalette.CutPanel)
                .border(1.5.dp, HudPalette.HelldiverYellow.copy(alpha = 0.75f), HudPalette.CutPanel),
        )

        // 44% / 35% Paneles tácticos de Estratagema (Audio + Accesos rápidos)
        Column(
            modifier = Modifier
                .weight(if (compact) 0.44f else 0.35f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 14.dp),
        ) {
            MediaCard(
                nowPlaying = state.nowPlaying,
                onPlayPause = onPlayPause,
                onNext = onNext,
                onPrevious = onPrevious,
                modifier = Modifier.weight(0.56f).fillMaxWidth(),
            )

            Surface(
                color = HudPalette.PanelBg,
                shape = HudPalette.CutPanel,
                border = BorderStroke(1.5.dp, HudPalette.PanelBorder),
                modifier = Modifier.weight(0.44f).fillMaxWidth(),
            ) {
                Column(Modifier.fillMaxSize()) {
                    HazardStripeBar()
                    Column(
                        modifier = Modifier.fillMaxSize().padding(if (compact) 10.dp else 16.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "ACCESOS // COMMS",
                                    color = HudPalette.HelldiverYellow,
                                    fontSize = if (compact) 10.sp else 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontFamily = FontFamily.Monospace,
                                )
                                Text(
                                    state.thermalLabel.uppercase(Locale.ROOT),
                                    color = HudPalette.OrbitalBlue,
                                    fontSize = if (compact) 10.sp else 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                            Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
                            Text(
                                text = state.voice.statusText,
                                color = HudPalette.TextPrimary,
                                fontSize = if (compact) 12.sp else 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(
                                onClick = { launchCarApp(context, "Google Maps", "com.google.android.apps.maps", Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q="))) },
                                shape = HudPalette.CutButton,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = HudPalette.HelldiverYellow,
                                    contentColor = HudPalette.VoidBg,
                                ),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("MAPS", fontSize = if (compact) 10.sp else 12.sp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace, maxLines = 1)
                            }
                            Button(
                                onClick = { launchCarApp(context, "Spotify", "com.spotify.music") },
                                shape = HudPalette.CutButton,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF1DB954),
                                    contentColor = Color.Black,
                                ),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("SPOTIFY", fontSize = if (compact) 10.sp else 12.sp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace, maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = onOpenApps,
                                shape = HudPalette.CutButton,
                                border = BorderStroke(1.dp, HudPalette.HelldiverYellow.copy(alpha = 0.7f)),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = HudPalette.HelldiverYellow),
                                modifier = Modifier.weight(0.85f),
                            ) {
                                Text("APPS", fontSize = if (compact) 10.sp else 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaCard(
    nowPlaying: NowPlayingState,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = HudPalette.PanelBg,
        shape = HudPalette.CutPanel,
        border = BorderStroke(1.5.dp, HudPalette.HelldiverYellow.copy(alpha = 0.75f)),
        modifier = modifier,
    ) {
        Column(Modifier.fillMaxSize()) {
            // Cabecera estilo estratagema
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(HudPalette.HelldiverYellow)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (nowPlaying.isPlaying) "ESTRATAGEMA // AUDIO ACTIVO" else "ESTRATAGEMA // EN PAUSA",
                    color = HudPalette.VoidBg,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    text = "↑ ↓ → ←",
                    color = HudPalette.VoidBg,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = FontFamily.Monospace,
                )
            }

            Column(
                modifier = Modifier.fillMaxSize().padding(18.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(
                        modifier = Modifier
                            .size(76.dp)
                            .clip(HudPalette.CutButton)
                            .background(Color(0xFF1F242D))
                            .border(1.5.dp, HudPalette.HelldiverYellow, HudPalette.CutButton),
                        contentAlignment = Alignment.Center,
                    ) {
                        val bmp = nowPlaying.albumArt
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "Carátula",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Icon(
                                Icons.Default.MusicNote,
                                contentDescription = null,
                                tint = HudPalette.HelldiverYellow,
                                modifier = Modifier.size(36.dp),
                            )
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = nowPlaying.title.uppercase(Locale.ROOT),
                            color = HudPalette.TextPrimary,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = if (nowPlaying.permissionGranted) nowPlaying.artist else "Activa acceso a notificaciones",
                            color = HudPalette.TextMuted,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledIconButton(
                        onClick = onPrevious,
                        shape = HudPalette.CutButton,
                        modifier = Modifier
                            .size(54.dp)
                            .border(1.dp, HudPalette.PanelBorder, HudPalette.CutButton),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = Color(0xFF1D222B),
                            contentColor = HudPalette.TextPrimary,
                        ),
                    ) { Icon(Icons.Default.SkipPrevious, contentDescription = "Anterior", modifier = Modifier.size(28.dp)) }

                    FilledIconButton(
                        onClick = onPlayPause,
                        shape = HudPalette.CutButton,
                        modifier = Modifier.size(66.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = HudPalette.HelldiverYellow,
                            contentColor = HudPalette.VoidBg,
                        ),
                    ) {
                        Icon(
                            if (nowPlaying.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Reproducir / Pausar",
                            modifier = Modifier.size(34.dp),
                        )
                    }

                    FilledIconButton(
                        onClick = onNext,
                        shape = HudPalette.CutButton,
                        modifier = Modifier
                            .size(54.dp)
                            .border(1.dp, HudPalette.PanelBorder, HudPalette.CutButton),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = Color(0xFF1D222B),
                            contentColor = HudPalette.TextPrimary,
                        ),
                    ) { Icon(Icons.Default.SkipNext, contentDescription = "Siguiente", modifier = Modifier.size(28.dp)) }
                }
            }
        }
    }
}

@Composable
private fun MediaFullView(
    nowPlaying: NowPlayingState,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        MediaCard(
            nowPlaying = nowPlaying,
            onPlayPause = onPlayPause,
            onNext = onNext,
            onPrevious = onPrevious,
            modifier = Modifier.fillMaxWidth(0.65f).height(340.dp),
        )
    }
}

@Composable
private fun PhoneQuickDialView(
    bluetooth: BluetoothAudioStatus,
    onDial: (String) -> Unit,
) {
    var digits by remember { mutableStateOf("") }
    Surface(
        color = HudPalette.PanelBg,
        shape = HudPalette.CutPanel,
        border = BorderStroke(1.5.dp, HudPalette.HelldiverYellow.copy(alpha = 0.7f)),
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(Modifier.fillMaxSize()) {
            HazardStripeBar()
            Row(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "SUPER TIERRA // COMMS HFP",
                        color = HudPalette.HelldiverYellow,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(bluetooth.summary(), color = HudPalette.OrbitalBlue, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = digits.ifEmpty { "MARCA UN NÚMERO" },
                        color = HudPalette.TextPrimary,
                        fontSize = 32.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFamily = FontFamily.Monospace,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = { if (digits.isNotEmpty()) onDial(digits) },
                            shape = HudPalette.CutButton,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HudPalette.HelldiverYellow,
                                contentColor = HudPalette.VoidBg,
                            ),
                        ) { Text("TRANSMITIR", fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace) }
                        OutlinedButton(
                            onClick = { if (digits.isNotEmpty()) digits = digits.dropLast(1) },
                            shape = HudPalette.CutButton,
                            border = BorderStroke(1.dp, HudPalette.StratagemRed),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = HudPalette.StratagemRed),
                        ) { Text("BORRAR", fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace) }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("*", "0", "#")).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { d ->
                                Button(
                                    onClick = { if (digits.length < 16) digits += d },
                                    shape = HudPalette.CutButton,
                                    border = BorderStroke(1.dp, HudPalette.PanelBorder),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color(0xFF1D222B),
                                        contentColor = HudPalette.HelldiverYellow,
                                    ),
                                    modifier = Modifier.size(width = 88.dp, height = 64.dp),
                                ) {
                                    Text(d, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class CarAppShortcut(
    val name: String,
    val subtitle: String,
    val icon: ImageVector,
    val accent: Color,
    val packageName: String? = null,
    val fallbackIntent: Intent? = null,
)

@Composable
private fun CarAppsGridView(context: Context, compact: Boolean) {
    val shortcuts = remember {
        listOf(
            CarAppShortcut(
                name = "GOOGLE MAPS",
                subtitle = "Navegación GPS",
                icon = Icons.Default.Map,
                accent = Color(0xFF4285F4),
                packageName = "com.google.android.apps.maps",
                fallbackIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=")),
            ),
            CarAppShortcut(
                name = "WAZE",
                subtitle = "Tráfico y rutas",
                icon = Icons.Default.Navigation,
                accent = Color(0xFF33CCFF),
                packageName = "com.waze",
            ),
            CarAppShortcut(
                name = "SPOTIFY",
                subtitle = "Música y podcasts",
                icon = Icons.Default.MusicNote,
                accent = Color(0xFF1DB954),
                packageName = "com.spotify.music",
            ),
            CarAppShortcut(
                name = "YT MUSIC",
                subtitle = "YouTube Music",
                icon = Icons.Default.PlayCircle,
                accent = Color(0xFFFF0033),
                packageName = "com.google.android.apps.youtube.music",
            ),
            CarAppShortcut(
                name = "YOUTUBE",
                subtitle = "Videos",
                icon = Icons.Default.PlayArrow,
                accent = Color(0xFFEF4444),
                packageName = "com.google.android.youtube",
            ),
            CarAppShortcut(
                name = "WHATSAPP",
                subtitle = "Mensajes",
                icon = Icons.Default.Sms,
                accent = Color(0xFF25D366),
                packageName = "com.whatsapp",
            ),
            CarAppShortcut(
                name = "TELÉFONO",
                subtitle = "Llamadas",
                icon = Icons.Default.Call,
                accent = HudPalette.HelldiverYellow,
                fallbackIntent = Intent(Intent.ACTION_DIAL),
            ),
            CarAppShortcut(
                name = "BLUETOOTH",
                subtitle = "Audio del carro",
                icon = Icons.Default.Bluetooth,
                accent = HudPalette.OrbitalBlue,
                fallbackIntent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
            ),
        )
    }

    Surface(
        color = HudPalette.PanelBg,
        shape = HudPalette.CutPanel,
        border = BorderStroke(1.5.dp, HudPalette.HelldiverYellow.copy(alpha = 0.75f)),
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(Modifier.fillMaxSize()) {
            HazardStripeBar()
            Column(
                modifier = Modifier.fillMaxSize().padding(if (compact) 10.dp else 18.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
            ) {
                Text(
                    "ACCESOS RÁPIDOS // APPS DEL CARRO",
                    color = HudPalette.HelldiverYellow,
                    fontSize = if (compact) 11.sp else 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = FontFamily.Monospace,
                )
                shortcuts.chunked(4).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
                    ) {
                        rowItems.forEach { app ->
                            Surface(
                                color = Color(0xFF1A1F29),
                                shape = HudPalette.CutButton,
                                border = BorderStroke(1.5.dp, app.accent.copy(alpha = 0.7f)),
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .clickable { launchCarApp(context, app.name, app.packageName, app.fallbackIntent) },
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxSize().padding(if (compact) 6.dp else 12.dp),
                                    verticalArrangement = Arrangement.Center,
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Icon(
                                        imageVector = app.icon,
                                        contentDescription = app.name,
                                        tint = app.accent,
                                        modifier = Modifier.size(if (compact) 26.dp else 38.dp),
                                    )
                                    Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
                                    Text(
                                        text = app.name,
                                        color = HudPalette.TextPrimary,
                                        fontSize = if (compact) 11.sp else 13.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (!compact) {
                                        Text(
                                            text = app.subtitle,
                                            color = HudPalette.TextMuted,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun launchCarApp(context: Context, label: String, packageName: String?, fallback: Intent? = null) {
    val intent = packageName?.let { context.packageManager.getLaunchIntentForPackage(it) } ?: fallback
    if (intent == null) {
        Toast.makeText(context, "$label no está instalada en este teléfono", Toast.LENGTH_SHORT).show()
        return
    }
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }.onFailure {
        Toast.makeText(context, "No se pudo abrir $label", Toast.LENGTH_SHORT).show()
    }
}

private fun formatTime(): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

private fun readBatteryPct(context: android.content.Context): Int {
    val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return 0
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    return if (level >= 0 && scale > 0) (level * 100) / scale else 0
}
