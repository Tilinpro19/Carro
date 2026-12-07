package com.carro.qdlink.ui.launcher

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.carro.qdlink.core.audio.BluetoothAudioStatus

@Preview(name = "1. Split-Screen (Mapa + Spotify)", widthDp = 1280, heightDp = 720, showBackground = true)
@Composable
fun SplitHomePreview() {
    AutomotiveLauncherScreen(
        state = LauncherUiState(
            selectedTab = LauncherTab.HOME,
            nowPlaying = NowPlayingState(
                permissionGranted = true,
                appPackage = "com.spotify.music",
                title = "Blinding Lights",
                artist = "The Weeknd · Spotify",
                isPlaying = true,
            ),
            bluetooth = BluetoothAudioStatus(
                supported = true,
                enabled = true,
                permissionGranted = true,
                a2dpDevices = listOf("Geely Emgrand"),
                hfpDevices = listOf("Geely Emgrand"),
            ),
            voice = VoiceState(statusText = "Di “Ir a…” o “Siguiente”"),
            activeDestination = "Av. Javier Prado Este 4200",
            resolutionLabel = "1280×720",
            thermalLabel = "Térmico: Normal",
        ),
        onSelectTab = {},
        onPlayPause = {},
        onNext = {},
        onPrevious = {},
        onVoiceClick = {},
    )
}

@Preview(name = "2. Teléfono (HFP)", widthDp = 1280, heightDp = 720, showBackground = true)
@Composable
fun PhoneTabPreview() {
    AutomotiveLauncherScreen(
        state = LauncherUiState(
            selectedTab = LauncherTab.PHONE,
            bluetooth = BluetoothAudioStatus(
                supported = true,
                enabled = true,
                permissionGranted = true,
                a2dpDevices = listOf("Geely Emgrand"),
                hfpDevices = listOf("Geely Emgrand"),
            ),
        ),
        onSelectTab = {},
        onPlayPause = {},
        onNext = {},
        onPrevious = {},
        onVoiceClick = {},
    )
}

@Preview(name = "3. Test Video y Táctil", widthDp = 1280, heightDp = 720, showBackground = true)
@Composable
fun DiagnosticTabPreview() {
    AutomotiveLauncherScreen(
        state = LauncherUiState(
            selectedTab = LauncherTab.DIAGNOSTIC,
            resolutionLabel = "1280×720",
            thermalLabel = "Térmico: Normal",
        ),
        onSelectTab = {},
        onPlayPause = {},
        onNext = {},
        onPrevious = {},
        onVoiceClick = {},
    )
}
