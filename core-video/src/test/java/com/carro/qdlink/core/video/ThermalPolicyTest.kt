package com.carro.qdlink.core.video

import org.junit.Assert.assertEquals
import org.junit.Test

class ThermalPolicyTest {
    private val base60 = VideoConfig(1280, 720, 160, fps = 60, bitrateBps = 6_000_000)

    @Test fun keepsBaseWhenCool() {
        assertEquals(base60, ThermalPolicy.adapt(base60, ThermalPolicy.STATUS_NONE))
    }

    @Test fun throttlesGraduallyAcrossLevels() {
        val light = ThermalPolicy.adapt(base60, ThermalPolicy.STATUS_LIGHT)
        assertEquals(30, light.fps)
        assertEquals(3_500_000, light.bitrateBps)

        val mod = ThermalPolicy.adapt(base60, ThermalPolicy.STATUS_MODERATE)
        assertEquals(24, mod.fps)
        assertEquals(2_500_000, mod.bitrateBps)

        val sev = ThermalPolicy.adapt(base60, ThermalPolicy.STATUS_SEVERE)
        assertEquals(15, sev.fps)
        assertEquals(1_500_000, sev.bitrateBps)
    }

    @Test fun ecoProfileScalesDownToMultiplesOf16() {
        val cfg = VideoConfig.fromProfile(1920, 1080, 160, PowerProfile.ECO)
        assertEquals(0, cfg.width % 16)
        assertEquals(0, cfg.height % 16)
        assertEquals(24, cfg.fps)
        assertEquals(2_500_000, cfg.bitrateBps)
    }
}
