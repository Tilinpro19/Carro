package com.carro.qdlink.ui.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceCommandControllerTest {
    @Test fun parsesNavigationAndCalls() {
        assertEquals(VoiceAction.NavigateTo("Aeropuerto"), VoiceCommandController.parseCommand("Ir a Aeropuerto"))
        assertEquals(VoiceAction.NavigateTo("Casa"), VoiceCommandController.parseCommand("llévame a Casa"))
        assertEquals(VoiceAction.Call("Mamá"), VoiceCommandController.parseCommand("Llamar a Mamá"))
    }

    @Test fun parsesMediaCommands() {
        assertEquals(VoiceAction.MediaNext, VoiceCommandController.parseCommand("siguiente canción"))
        assertEquals(VoiceAction.MediaPrevious, VoiceCommandController.parseCommand("anterior"))
        assertEquals(VoiceAction.MediaPlayPause, VoiceCommandController.parseCommand("pausa"))
    }
}
