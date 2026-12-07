package com.carro.qdlink.core.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NalUnitsTest {
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun splitsMixedStartCodes() {
        // SPS(4-byte SC) PPS(3-byte SC) IDR(4-byte SC)
        val buf = b(0, 0, 0, 1, 0x67, 1, 2, 0, 0, 1, 0x68, 3, 0, 0, 0, 1, 0x65, 9, 9, 9)
        val nals = NalUnits.split(buf)
        assertEquals(listOf(7, 8, 5), nals.map { it.type })
        assertEquals(3, nals[0].length)
        assertEquals(2, nals[1].length)
        assertEquals(4, nals[2].length)
        assertTrue(NalUnits.isKeyFrame(buf))
    }

    @Test fun pFrameIsNotKey() {
        assertFalse(NalUnits.isKeyFrame(b(0, 0, 0, 1, 0x41, 7, 7)))
        assertEquals(listOf(1), NalUnits.split(b(0, 0, 0, 1, 0x41, 7, 7)).map { it.type })
    }
}
