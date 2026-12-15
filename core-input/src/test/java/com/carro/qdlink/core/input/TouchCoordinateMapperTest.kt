package com.carro.qdlink.core.input

import org.junit.Assert.assertEquals
import org.junit.Test

class TouchCoordinateMapperTest {
    private val eps = 0.01f

    @Test fun scales4095To1280x720() {
        val m = TouchCoordinateMapper(4095, 4095, 1280, 720)
        assertEquals(0f, m.map(0, 0).x, eps)
        assertEquals(1279f, m.map(4095, 4095).x, eps)
        assertEquals(719f, m.map(4095, 4095).y, eps)
        val c = m.map(2048, 2048)
        assertEquals(639.6f, c.x, 0.5f)
        assertEquals(359.6f, c.y, 0.5f)
    }

    @Test fun clampsOutOfRange() {
        val m = TouchCoordinateMapper(1000, 1000, 100, 100)
        assertEquals(99f, m.map(5000, -3).x, eps)
        assertEquals(0f, m.map(5000, -3).y, eps)
    }

    @Test fun invertAndSwap() {
        val m = TouchCoordinateMapper(100, 200, 1000, 500, swapXY = true, invertX = true)
        // swap: sx=raw y (0..200), sy=raw x (0..100)
        val p = m.map(0, 200)
        assertEquals(0f, p.x, eps)   // ny... x = 1 - 200/200 = 0
        assertEquals(0f, p.y, eps)
    }

    @Test fun identity() {
        val m = TouchCoordinateMapper.identity(1920, 720)
        assertEquals(100f, m.map(100, 50).x, eps)
        assertEquals(50f, m.map(100, 50).y, eps)
    }

    @Test fun mirrorLandscapeLetterboxMapsCenterAndEdges() {
        // Teléfono 2400x1080 (20:9) proyectado en radio 800x480 (5:3):
        // scale = 800/2400 = 1/3, content = 800x360, offsetY = 60
        val center = TouchCoordinateMapper.mapMirrorToScreen(400f, 240f, 800, 480, 2400, 1080)
        assertEquals(1200f, center.x, 0.5f)
        assertEquals(540f, center.y, 0.5f)

        val topContent = TouchCoordinateMapper.mapMirrorToScreen(0f, 60f, 800, 480, 2400, 1080)
        assertEquals(0f, topContent.x, 0.5f)
        assertEquals(0f, topContent.y, 0.5f)

        val bottomContent = TouchCoordinateMapper.mapMirrorToScreen(799f, 420f, 800, 480, 2400, 1080)
        assertEquals(2397f, bottomContent.x, 1f)
        assertEquals(1079f, bottomContent.y, 0.5f)
    }

    @Test fun mirrorPortraitPillarboxMapsCenter() {
        // Teléfono en vertical 1080x2400 proyectado en radio 800x480:
        // scale = 480/2400 = 0.2, content = 216x480, offsetX = 292
        val center = TouchCoordinateMapper.mapMirrorToScreen(400f, 240f, 800, 480, 1080, 2400)
        assertEquals(540f, center.x, 0.5f)
        assertEquals(1200f, center.y, 0.5f)
    }
}
