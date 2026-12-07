package com.carro.qdlink.ui.launcher

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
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
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.LocalGasStation
import androidx.compose.material.icons.filled.LocalParking
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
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

// Conservado por compatibilidad con MapPanel.kt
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

// Paleta Android Auto Coolwalk (oscuro moderno, tarjetas redondeadas, acentos Maps + Spotify)
private object Coolwalk {
    val Bg = Color(0xFF0B0E14)
    val DockBg = Color(0xFF12161F)
    val CardBg = Color(0xFF181E2A)
    val CardBorder = Color(0xFF283244)
    val MapsBlue = Color(0xFF4285F4)
    val MapsGreen = Color(0xFF34A853)
    val WazeCyan = Color(0xFF33CCFF)
    val SpotifyGreen = Color(0xFF1DB954)
    val AssistantBlue = Color(0xFF8AB4F8)
    val DangerRed = Color(0xFFEF4444)
    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFF94A3B8)
    val CardShape = RoundedCornerShape(22.dp)
    val PillShape = RoundedCornerShape(999.dp)
}

/**
 * Clon estilo **Android Auto (Coolwalk)** en Jetpack Compose:
 * - Barra lateral izquierda con reloj, batería/BT, accesos rápidos (Maps, Spotify, Waze, Teléfono),
 *   cajón de apps y micrófono de voz.
 * - Pantalla principal dividida tipo Coolwalk:
 *   • Tarjeta principal de navegación **Google Maps / Waze** con velocímetro GPS real y accesos
 *     directos para abrir Google Maps real (sin reemplazarlo por un mapa propio).
 *   • Tarjeta de **Spotify / Multimedia** con carátula real, controles grandes y acceso directo.
 *   • Tarjeta inferior de **Asistente / Accesos rápidos**.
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
    val speedKmh = rememberGpsSpeedKmh(context)

    LaunchedEffect(Unit) {
        while (true) {
            clock = formatTime()
            batteryPct = readBatteryPct(context)
            delay(30_000)
        }
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            background = Coolwalk.Bg,
            surface = Coolwalk.CardBg,
            primary = Coolwalk.MapsBlue,
        )
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(Coolwalk.Bg),
        ) {
            val compact = maxHeight < 500.dp
            Row(modifier = Modifier.fillMaxSize()) {
                CoolwalkDock(
                    clock = clock,
                    batteryPct = batteryPct,
                    bluetoothConnected = state.bluetooth.a2dpConnected,
                    selectedTab = state.selectedTab,
                    listening = state.voice.listening,
                    compact = compact,
                    onSelectTab = onSelectTab,
                    onOpenMaps = { openGoogleMaps(context, state.activeDestination) },
                    onOpenSpotify = { launchCarApp(context, "Spotify", "com.spotify.music") },
                    onOpenWaze = { launchCarApp(context, "Waze", "com.waze") },
                    onVoiceClick = onVoiceClick,
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(if (compact) 10.dp else 16.dp),
                ) {
                    when (state.selectedTab) {
                        LauncherTab.HOME, LauncherTab.MAP -> CoolwalkDashboard(
                            state = state,
                            speedKmh = speedKmh,
                            compact = compact,
                            onPlayPause = onPlayPause,
                            onNext = onNext,
                            onPrevious = onPrevious,
                            onVoiceClick = onVoiceClick,
                            onOpenApps = { onSelectTab(LauncherTab.APPS) },
                            onOpenPhone = { onSelectTab(LauncherTab.PHONE) },
                            onOpenMedia = { onSelectTab(LauncherTab.MEDIA) },
                        )
                        LauncherTab.APPS -> CoolwalkAppsGrid(context = context, compact = compact, onSelectTab = onSelectTab)
                        LauncherTab.MEDIA -> CoolwalkMediaFullView(
                            nowPlaying = state.nowPlaying,
                            compact = compact,
                            onPlayPause = onPlayPause,
                            onNext = onNext,
                            onPrevious = onPrevious,
                            onOpenSpotify = { launchCarApp(context, "Spotify", "com.spotify.music") },
                            onOpenYtMusic = { launchCarApp(context, "YouTube Music", "com.google.android.apps.youtube.music") },
                        )
                        LauncherTab.PHONE -> CoolwalkPhoneView(
                            bluetooth = state.bluetooth,
                            compact = compact,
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
                                .clip(Coolwalk.CardShape)
                                .border(1.dp, Coolwalk.CardBorder, Coolwalk.CardShape),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CoolwalkDock(
    clock: String,
    batteryPct: Int,
    bluetoothConnected: Boolean,
    selectedTab: LauncherTab,
    listening: Boolean,
    compact: Boolean,
    onSelectTab: (LauncherTab) -> Unit,
    onOpenMaps: () -> Unit,
    onOpenSpotify: () -> Unit,
    onOpenWaze: () -> Unit,
    onVoiceClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(if (compact) 74.dp else 88.dp)
            .fillMaxHeight()
            .background(Coolwalk.DockBg)
            .padding(vertical = if (compact) 8.dp else 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // Reloj y estado (estilo Android Auto)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = clock,
                color = Coolwalk.TextPrimary,
                fontSize = if (compact) 16.sp else 20.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(
                    Icons.Default.Bluetooth,
                    contentDescription = "BT",
                    tint = if (bluetoothConnected) Coolwalk.AssistantBlue else Color(0xFF475569),
                    modifier = Modifier.size(if (compact) 12.dp else 14.dp),
                )
                Icon(
                    Icons.Default.BatteryStd,
                    contentDescription = "Batería",
                    tint = Coolwalk.TextSecondary,
                    modifier = Modifier.size(if (compact) 12.dp else 14.dp),
                )
                Text("$batteryPct%", color = Coolwalk.TextSecondary, fontSize = 10.sp)
            }
        }

        // Accesos directos circulares (Maps, Spotify, Waze, Teléfono)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = if (compact) 4.dp else 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DockAppCircle(Icons.Default.Map, "Maps", Coolwalk.MapsBlue, false, compact, onOpenMaps)
            DockAppCircle(Icons.Default.MusicNote, "Spotify", Coolwalk.SpotifyGreen, selectedTab == LauncherTab.MEDIA, compact, onOpenSpotify)
            DockAppCircle(Icons.Default.Navigation, "Waze", Coolwalk.WazeCyan, false, compact, onOpenWaze)
            DockAppCircle(Icons.Default.Call, "Llamadas", Coolwalk.MapsGreen, selectedTab == LauncherTab.PHONE, compact) {
                onSelectTab(LauncherTab.PHONE)
            }
        }

        // Parte inferior: Botón Dashboard/Apps + Micrófono Asistente
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp)) {
            FilledIconButton(
                onClick = onVoiceClick,
                shape = CircleShape,
                modifier = Modifier.size(if (compact) 40.dp else 48.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = if (listening) Coolwalk.DangerRed else Color(0xFF232B3B),
                    contentColor = if (listening) Color.White else Coolwalk.AssistantBlue,
                ),
            ) {
                Icon(Icons.Default.Mic, contentDescription = "Voz", modifier = Modifier.size(if (compact) 20.dp else 24.dp))
            }

            val showingApps = selectedTab == LauncherTab.APPS
            FilledIconButton(
                onClick = { onSelectTab(if (showingApps) LauncherTab.HOME else LauncherTab.APPS) },
                shape = CircleShape,
                modifier = Modifier.size(if (compact) 40.dp else 48.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = if (showingApps) Coolwalk.MapsBlue else Color(0xFF1F2634),
                    contentColor = Color.White,
                ),
            ) {
                Icon(
                    imageVector = if (showingApps) Icons.Default.Dashboard else Icons.Default.Apps,
                    contentDescription = "Apps",
                    modifier = Modifier.size(if (compact) 20.dp else 24.dp),
                )
            }
        }
    }
}

@Composable
private fun DockAppCircle(
    icon: ImageVector,
    label: String,
    accent: Color,
    selected: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
) {
    val size = if (compact) 42.dp else 52.dp
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(if (selected) accent else accent.copy(alpha = 0.18f))
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) Color.White else accent.copy(alpha = 0.65f),
                shape = CircleShape,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) Color.White else accent,
            modifier = Modifier.size(if (compact) 20.dp else 26.dp),
        )
    }
}

@Composable
private fun CoolwalkDashboard(
    state: LauncherUiState,
    speedKmh: Int,
    compact: Boolean,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onVoiceClick: () -> Unit,
    onOpenApps: () -> Unit,
    onOpenPhone: () -> Unit,
    onOpenMedia: () -> Unit,
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 16.dp),
    ) {
        // Tarjeta Principal Izquierda (58%): Navegación Google Maps / Waze (SIN reemplazo OSM)
        CoolwalkNavigationCard(
            activeDestination = state.activeDestination,
            speedKmh = speedKmh,
            compact = compact,
            onOpenMaps = { openGoogleMaps(context, state.activeDestination) },
            onOpenWaze = { launchCarApp(context, "Waze", "com.waze") },
            onNavigateQuery = { query -> openGoogleMapsNavigation(context, query) },
            modifier = Modifier.weight(0.58f).fillMaxHeight(),
        )

        // Columna Derecha (42%): Spotify + Asistente / Accesos
        Column(
            modifier = Modifier.weight(0.42f).fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 14.dp),
        ) {
            CoolwalkSpotifyCard(
                nowPlaying = state.nowPlaying,
                compact = compact,
                onPlayPause = onPlayPause,
                onNext = onNext,
                onPrevious = onPrevious,
                onOpenSpotify = { launchCarApp(context, "Spotify", "com.spotify.music") },
                onCardClick = onOpenMedia,
                modifier = Modifier.weight(0.60f).fillMaxWidth(),
            )

            CoolwalkQuickAssistantCard(
                voice = state.voice,
                compact = compact,
                onVoiceClick = onVoiceClick,
                onOpenWhatsapp = { launchCarApp(context, "WhatsApp", "com.whatsapp") },
                onOpenPhone = onOpenPhone,
                onOpenApps = onOpenApps,
                modifier = Modifier.weight(0.40f).fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun CoolwalkNavigationCard(
    activeDestination: String?,
    speedKmh: Int,
    compact: Boolean,
    onOpenMaps: () -> Unit,
    onOpenWaze: () -> Unit,
    onNavigateQuery: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = Coolwalk.CardBg,
        shape = Coolwalk.CardShape,
        border = BorderStroke(1.dp, Coolwalk.CardBorder),
        modifier = modifier,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Fondo estético nocturno de autopista/navegación (no es un mapa sustituto)
            Canvas(Modifier.fillMaxSize()) {
                drawRect(
                    brush = Brush.verticalGradient(
                        listOf(Color(0xFF141D2E), Color(0xFF101622), Color(0xFF0E131D))
                    )
                )
                val w = size.width
                val h = size.height
                drawLine(Color(0xFF1F2B42), Offset(0f, h * 0.62f), Offset(w, h * 0.42f), strokeWidth = 10f)
                drawLine(Color(0xFF1F2B42), Offset(w * 0.25f, h), Offset(w * 0.72f, 0f), strokeWidth = 12f)
                val route = Path().apply {
                    moveTo(w * 0.28f, h * 0.92f)
                    lineTo(w * 0.56f, h * 0.48f)
                    lineTo(w * 0.78f, h * 0.16f)
                }
                drawPath(route, Coolwalk.MapsBlue.copy(alpha = 0.28f), style = Stroke(width = 22f, cap = StrokeCap.Round))
                drawPath(route, Coolwalk.MapsBlue, style = Stroke(width = 7f, cap = StrokeCap.Round))
            }

            Column(
                modifier = Modifier.fillMaxSize().padding(if (compact) 12.dp else 20.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                // Cabecera estilo Google Maps + Velocímetro GPS
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Surface(
                            color = Coolwalk.MapsBlue.copy(alpha = 0.20f),
                            shape = Coolwalk.PillShape,
                            border = BorderStroke(1.dp, Coolwalk.MapsBlue.copy(alpha = 0.6f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(Icons.Default.Navigation, contentDescription = null, tint = Coolwalk.MapsBlue, modifier = Modifier.size(14.dp))
                                Text("Google Maps", color = Coolwalk.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        Spacer(Modifier.height(if (compact) 6.dp else 10.dp))
                        Text(
                            text = activeDestination ?: "Navegación en vivo",
                            color = Coolwalk.TextPrimary,
                            fontSize = if (compact) 17.sp else 24.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Abre Google Maps o Waze con un toque",
                            color = Coolwalk.TextSecondary,
                            fontSize = if (compact) 11.sp else 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    // Velocímetro GPS real (km/h)
                    Surface(
                        color = Color(0xCC0D121C),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, Coolwalk.CardBorder),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = if (compact) 10.dp else 14.dp, vertical = if (compact) 6.dp else 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = "$speedKmh",
                                color = Coolwalk.TextPrimary,
                                fontSize = if (compact) 22.sp else 30.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                            Text("km/h", color = Coolwalk.TextSecondary, fontSize = 10.sp)
                        }
                    }
                }

                // Destinos rápidos en Google Maps real
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NavQuickChip(Icons.Default.Search, "Buscar", compact) { onOpenMaps() }
                    NavQuickChip(Icons.Default.LocalGasStation, "Gasolinera", compact) { onNavigateQuery("gasolinera") }
                    NavQuickChip(Icons.Default.LocalParking, "Estacionamiento", compact) { onNavigateQuery("estacionamiento") }
                }

                // Botones principales: Google Maps real + Waze real
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onOpenMaps,
                        shape = Coolwalk.PillShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Coolwalk.MapsBlue, contentColor = Color.White),
                        modifier = Modifier.weight(1.3f).height(if (compact) 40.dp else 48.dp),
                    ) {
                        Icon(Icons.Default.Map, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Abrir Maps", fontWeight = FontWeight.Bold, fontSize = if (compact) 12.sp else 14.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onOpenWaze,
                        shape = Coolwalk.PillShape,
                        border = BorderStroke(1.5.dp, Coolwalk.WazeCyan.copy(alpha = 0.8f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Coolwalk.WazeCyan),
                        modifier = Modifier.weight(0.9f).height(if (compact) 40.dp else 48.dp),
                    ) {
                        Icon(Icons.Default.Navigation, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Waze", fontWeight = FontWeight.Bold, fontSize = if (compact) 12.sp else 14.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun NavQuickChip(icon: ImageVector, label: String, compact: Boolean, onClick: () -> Unit) {
    Surface(
        color = Color(0xCC1E2636),
        shape = Coolwalk.PillShape,
        border = BorderStroke(1.dp, Coolwalk.CardBorder),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (compact) 10.dp else 12.dp, vertical = if (compact) 6.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(icon, contentDescription = null, tint = Coolwalk.AssistantBlue, modifier = Modifier.size(14.dp))
            Text(label, color = Coolwalk.TextPrimary, fontSize = if (compact) 11.sp else 12.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun CoolwalkSpotifyCard(
    nowPlaying: NowPlayingState,
    compact: Boolean,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onOpenSpotify: () -> Unit,
    onCardClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = Color(0xFF14201B),
        shape = Coolwalk.CardShape,
        border = BorderStroke(1.dp, Coolwalk.SpotifyGreen.copy(alpha = 0.45f)),
        modifier = modifier.clickable(onClick = onCardClick),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(if (compact) 11.dp else 16.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Cabecera Spotify + botón abrir Spotify
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.MusicNote, contentDescription = null, tint = Coolwalk.SpotifyGreen, modifier = Modifier.size(15.dp))
                    Text(
                        text = if (nowPlaying.isPlaying) "Reproduciendo" else "Spotify / Audio",
                        color = Coolwalk.SpotifyGreen,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Surface(
                    color = Coolwalk.SpotifyGreen.copy(alpha = 0.22f),
                    shape = Coolwalk.PillShape,
                    modifier = Modifier.clickable(onClick = onOpenSpotify),
                ) {
                    Text(
                        "Abrir Spotify",
                        color = Coolwalk.SpotifyGreen,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                    )
                }
            }

            // Carátula + Título y Artista
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(if (compact) 46.dp else 64.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF1F2D27)),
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
                        Icon(Icons.Default.MusicNote, contentDescription = null, tint = Coolwalk.SpotifyGreen, modifier = Modifier.size(26.dp))
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = nowPlaying.title,
                        color = Coolwalk.TextPrimary,
                        fontSize = if (compact) 14.sp else 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = nowPlaying.artist,
                        color = Coolwalk.TextSecondary,
                        fontSize = if (compact) 11.sp else 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Controles grandes tipo Coolwalk
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledIconButton(
                    onClick = onPrevious,
                    shape = CircleShape,
                    modifier = Modifier.size(if (compact) 38.dp else 48.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xFF22322B), contentColor = Color.White),
                ) {
                    Icon(Icons.Default.SkipPrevious, contentDescription = "Anterior", modifier = Modifier.size(if (compact) 20.dp else 26.dp))
                }
                FilledIconButton(
                    onClick = onPlayPause,
                    shape = CircleShape,
                    modifier = Modifier.size(if (compact) 46.dp else 56.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Coolwalk.SpotifyGreen, contentColor = Color.Black),
                ) {
                    Icon(
                        imageVector = if (nowPlaying.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = "Play/Pausa",
                        modifier = Modifier.size(if (compact) 24.dp else 30.dp),
                    )
                }
                FilledIconButton(
                    onClick = onNext,
                    shape = CircleShape,
                    modifier = Modifier.size(if (compact) 38.dp else 48.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xFF22322B), contentColor = Color.White),
                ) {
                    Icon(Icons.Default.SkipNext, contentDescription = "Siguiente", modifier = Modifier.size(if (compact) 20.dp else 26.dp))
                }
            }
        }
    }
}

@Composable
private fun CoolwalkQuickAssistantCard(
    voice: VoiceState,
    compact: Boolean,
    onVoiceClick: () -> Unit,
    onOpenWhatsapp: () -> Unit,
    onOpenPhone: () -> Unit,
    onOpenApps: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = Coolwalk.CardBg,
        shape = Coolwalk.CardShape,
        border = BorderStroke(1.dp, Coolwalk.CardBorder),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(if (compact) 10.dp else 14.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Mic, contentDescription = null, tint = Coolwalk.AssistantBlue, modifier = Modifier.size(16.dp))
                Text(
                    text = voice.statusText,
                    color = Coolwalk.TextPrimary,
                    fontSize = if (compact) 11.sp else 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Button(
                    onClick = onVoiceClick,
                    shape = Coolwalk.PillShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF23304A), contentColor = Coolwalk.AssistantBlue),
                    modifier = Modifier.weight(1f).height(if (compact) 34.dp else 40.dp),
                ) {
                    Text("Voz", fontSize = if (compact) 11.sp else 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
                Button(
                    onClick = onOpenWhatsapp,
                    shape = Coolwalk.PillShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF163024), contentColor = Color(0xFF4ADE80)),
                    modifier = Modifier.weight(1.1f).height(if (compact) 34.dp else 40.dp),
                ) {
                    Text("WhatsApp", fontSize = if (compact) 10.sp else 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
                Button(
                    onClick = onOpenApps,
                    shape = Coolwalk.PillShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF242B3A), contentColor = Coolwalk.TextPrimary),
                    modifier = Modifier.weight(0.9f).height(if (compact) 34.dp else 40.dp),
                ) {
                    Text("Apps", fontSize = if (compact) 11.sp else 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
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
    val internalTab: LauncherTab? = null,
)

@Composable
private fun CoolwalkAppsGrid(context: Context, compact: Boolean, onSelectTab: (LauncherTab) -> Unit) {
    val shortcuts = remember {
        listOf(
            CarAppShortcut(
                name = "Google Maps",
                subtitle = "Navegación",
                icon = Icons.Default.Map,
                accent = Coolwalk.MapsBlue,
                packageName = "com.google.android.apps.maps",
                fallbackIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=")),
            ),
            CarAppShortcut(
                name = "Waze",
                subtitle = "Tráfico",
                icon = Icons.Default.Navigation,
                accent = Coolwalk.WazeCyan,
                packageName = "com.waze",
            ),
            CarAppShortcut(
                name = "Spotify",
                subtitle = "Música",
                icon = Icons.Default.MusicNote,
                accent = Coolwalk.SpotifyGreen,
                packageName = "com.spotify.music",
            ),
            CarAppShortcut(
                name = "YT Music",
                subtitle = "Música",
                icon = Icons.Default.PlayCircle,
                accent = Color(0xFFFF0033),
                packageName = "com.google.android.apps.youtube.music",
            ),
            CarAppShortcut(
                name = "Teléfono",
                subtitle = "Llamadas",
                icon = Icons.Default.Call,
                accent = Coolwalk.MapsGreen,
                internalTab = LauncherTab.PHONE,
            ),
            CarAppShortcut(
                name = "WhatsApp",
                subtitle = "Mensajes",
                icon = Icons.Default.Sms,
                accent = Color(0xFF25D366),
                packageName = "com.whatsapp",
            ),
            CarAppShortcut(
                name = "YouTube",
                subtitle = "Videos",
                icon = Icons.Default.PlayArrow,
                accent = Color(0xFFEF4444),
                packageName = "com.google.android.youtube",
            ),
            CarAppShortcut(
                name = "Bluetooth",
                subtitle = "Audio carro",
                icon = Icons.Default.Bluetooth,
                accent = Coolwalk.AssistantBlue,
                fallbackIntent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
            ),
        )
    }

    Surface(
        color = Coolwalk.CardBg,
        shape = Coolwalk.CardShape,
        border = BorderStroke(1.dp, Coolwalk.CardBorder),
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(if (compact) 12.dp else 22.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 16.dp),
        ) {
            Text(
                "Aplicaciones",
                color = Coolwalk.TextPrimary,
                fontSize = if (compact) 15.sp else 20.sp,
                fontWeight = FontWeight.Bold,
            )
            shortcuts.chunked(4).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 16.dp),
                ) {
                    rowItems.forEach { app ->
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color(0xFF1F2736))
                                .clickable {
                                    if (app.internalTab != null) {
                                        onSelectTab(app.internalTab)
                                    } else {
                                        launchCarApp(context, app.name, app.packageName, app.fallbackIntent)
                                    }
                                }
                                .padding(if (compact) 6.dp else 12.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(if (compact) 44.dp else 60.dp)
                                    .clip(CircleShape)
                                    .background(app.accent.copy(alpha = 0.22f))
                                    .border(1.5.dp, app.accent.copy(alpha = 0.75f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = app.icon,
                                    contentDescription = app.name,
                                    tint = app.accent,
                                    modifier = Modifier.size(if (compact) 24.dp else 32.dp),
                                )
                            }
                            Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
                            Text(
                                text = app.name,
                                color = Coolwalk.TextPrimary,
                                fontSize = if (compact) 11.sp else 14.sp,
                                fontWeight = FontWeight.SemiBold,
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

@Composable
private fun CoolwalkMediaFullView(
    nowPlaying: NowPlayingState,
    compact: Boolean,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onOpenSpotify: () -> Unit,
    onOpenYtMusic: () -> Unit,
) {
    Surface(
        color = Color(0xFF14201B),
        shape = Coolwalk.CardShape,
        border = BorderStroke(1.dp, Coolwalk.SpotifyGreen.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(if (compact) 14.dp else 28.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onOpenSpotify,
                    shape = Coolwalk.PillShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Coolwalk.SpotifyGreen, contentColor = Color.Black),
                ) { Text("Abrir Spotify", fontWeight = FontWeight.Bold) }
                OutlinedButton(
                    onClick = onOpenYtMusic,
                    shape = Coolwalk.PillShape,
                    border = BorderStroke(1.dp, Color(0xFFFF4D6D)),
                ) { Text("YouTube Music", color = Color(0xFFFF8FA3)) }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Box(
                    modifier = Modifier
                        .size(if (compact) 84.dp else 130.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF1F2D27)),
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = nowPlaying.albumArt
                    if (bmp != null) {
                        Image(bitmap = bmp.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    } else {
                        Icon(Icons.Default.MusicNote, contentDescription = null, tint = Coolwalk.SpotifyGreen, modifier = Modifier.size(48.dp))
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(nowPlaying.title, color = Coolwalk.TextPrimary, fontSize = if (compact) 20.sp else 28.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    Text(nowPlaying.artist, color = Coolwalk.TextSecondary, fontSize = if (compact) 14.sp else 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledIconButton(
                    onClick = onPrevious,
                    shape = CircleShape,
                    modifier = Modifier.size(if (compact) 52.dp else 64.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xFF22322B), contentColor = Color.White),
                ) { Icon(Icons.Default.SkipPrevious, contentDescription = "Anterior", modifier = Modifier.size(32.dp)) }
                Spacer(Modifier.width(24.dp))
                FilledIconButton(
                    onClick = onPlayPause,
                    shape = CircleShape,
                    modifier = Modifier.size(if (compact) 64.dp else 80.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Coolwalk.SpotifyGreen, contentColor = Color.Black),
                ) {
                    Icon(
                        if (nowPlaying.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = "Play/Pausa",
                        modifier = Modifier.size(40.dp),
                    )
                }
                Spacer(Modifier.width(24.dp))
                FilledIconButton(
                    onClick = onNext,
                    shape = CircleShape,
                    modifier = Modifier.size(if (compact) 52.dp else 64.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xFF22322B), contentColor = Color.White),
                ) { Icon(Icons.Default.SkipNext, contentDescription = "Siguiente", modifier = Modifier.size(32.dp)) }
            }
        }
    }
}

@Composable
private fun CoolwalkPhoneView(
    bluetooth: BluetoothAudioStatus,
    compact: Boolean,
    onDial: (String) -> Unit,
) {
    var digits by remember { mutableStateOf("") }
    Surface(
        color = Coolwalk.CardBg,
        shape = Coolwalk.CardShape,
        border = BorderStroke(1.dp, Coolwalk.CardBorder),
        modifier = Modifier.fillMaxSize(),
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(if (compact) 14.dp else 24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 16.dp),
            ) {
                Text("Teléfono · Bluetooth", color = Coolwalk.AssistantBlue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(bluetooth.summary(), color = Coolwalk.TextSecondary, fontSize = 12.sp)
                Text(
                    text = digits.ifEmpty { "Marca un número" },
                    color = Coolwalk.TextPrimary,
                    fontSize = if (compact) 24.sp else 34.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { if (digits.isNotEmpty()) onDial(digits) },
                        shape = Coolwalk.PillShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Coolwalk.MapsGreen, contentColor = Color.White),
                    ) { Text("Llamar", fontWeight = FontWeight.Bold) }
                    OutlinedButton(
                        onClick = { if (digits.isNotEmpty()) digits = digits.dropLast(1) },
                        shape = Coolwalk.PillShape,
                        border = BorderStroke(1.dp, Coolwalk.DangerRed),
                    ) { Text("Borrar", color = Color(0xFFFCA5A5)) }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp)) {
                val btnW = if (compact) 64.dp else 86.dp
                val btnH = if (compact) 46.dp else 62.dp
                listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("*", "0", "#")).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp)) {
                        row.forEach { d ->
                            Button(
                                onClick = { if (digits.length < 16) digits += d },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF232B3A), contentColor = Coolwalk.TextPrimary),
                                modifier = Modifier.size(width = btnW, height = btnH),
                            ) { Text(d, fontSize = if (compact) 18.sp else 24.sp, fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun rememberGpsSpeedKmh(context: Context): Int {
    val inPreview = LocalInspectionMode.current
    var speedKmh by remember { mutableIntStateOf(if (inPreview) 52 else 0) }
    if (!inPreview) {
        DisposableEffect(context) {
            val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val lm = context.getSystemService(LocationManager::class.java)
            val listener = LocationListener { loc: Location ->
                speedKmh = (loc.speed * 3.6f).toInt().coerceAtLeast(0)
            }
            if (lm != null && (hasFine || hasCoarse)) {
                runCatching { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2_000L, 5f, listener) }
            }
            onDispose { runCatching { lm?.removeUpdates(listener) } }
        }
    }
    return speedKmh
}

private fun openGoogleMaps(context: Context, destination: String?) {
    if (!destination.isNullOrBlank()) {
        openGoogleMapsNavigation(context, destination)
    } else {
        launchCarApp(context, "Google Maps", "com.google.android.apps.maps", Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=")))
    }
}

private fun openGoogleMapsNavigation(context: Context, query: String) {
    val nav = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${Uri.encode(query)}")).apply {
        setPackage("com.google.android.apps.maps")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(nav) }.onFailure {
        launchCarApp(context, "Google Maps", "com.google.android.apps.maps", Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(query)}")))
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

private fun readBatteryPct(context: Context): Int {
    val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return 0
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    return if (level >= 0 && scale > 0) (level * 100) / scale else 0
}
