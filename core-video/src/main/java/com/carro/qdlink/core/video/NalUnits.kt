package com.carro.qdlink.core.video

import java.nio.ByteBuffer

/** Utilidades puras (sin Android) para trabajar con flujos H.264 Annex-B. */
object NalUnits {
    const val TYPE_NON_IDR = 1
    const val TYPE_IDR = 5
    const val TYPE_SEI = 6
    const val TYPE_SPS = 7
    const val TYPE_PPS = 8
    const val TYPE_AUD = 9

    /** Unidad NAL: offset/longitud del payload (sin start code) dentro del buffer original. */
    data class Nal(val type: Int, val offset: Int, val length: Int)

    /** Separa un buffer Annex-B en unidades NAL (acepta start codes de 3 y 4 bytes). */
    fun split(buf: ByteArray, start: Int = 0, end: Int = buf.size): List<Nal> {
        val starts = ArrayList<Pair<Int, Int>>() // (posición del start code, longitud del start code)
        var i = start
        while (i + 3 <= end) {
            if (buf[i].toInt() == 0 && buf[i + 1].toInt() == 0) {
                if (buf[i + 2].toInt() == 1) { starts += i to 3; i += 3; continue }
                if (i + 4 <= end && buf[i + 2].toInt() == 0 && buf[i + 3].toInt() == 1) {
                    starts += i to 4; i += 4; continue
                }
            }
            i++
        }
        val out = ArrayList<Nal>(starts.size)
        for (k in starts.indices) {
            val (pos, scLen) = starts[k]
            val payloadStart = pos + scLen
            var payloadEnd = if (k + 1 < starts.size) starts[k + 1].first else end
            // Un start code de 4 bytes deja un 0x00 "trailing" que pertenece al siguiente.
            while (payloadEnd > payloadStart && buf[payloadEnd - 1].toInt() == 0 && k + 1 < starts.size) payloadEnd--
            if (payloadEnd > payloadStart) {
                out += Nal(buf[payloadStart].toInt() and 0x1F, payloadStart, payloadEnd - payloadStart)
            }
        }
        return out
    }

    fun containsType(buf: ByteArray, type: Int): Boolean = split(buf).any { it.type == type }

    /** Verifica sin copiar si un [ByteBuffer] Annex-B contiene una unidad NAL del [type] dado. */
    fun containsType(buf: ByteBuffer, offset: Int, length: Int, type: Int): Boolean {
        val end = offset + length
        var i = offset
        while (i + 3 < end) {
            if (buf.get(i).toInt() == 0 && buf.get(i + 1).toInt() == 0) {
                if (buf.get(i + 2).toInt() == 1) {
                    val nalIdx = i + 3
                    if (nalIdx < end && (buf.get(nalIdx).toInt() and 0x1F) == type) return true
                    i += 3
                    continue
                }
                if (i + 4 < end && buf.get(i + 2).toInt() == 0 && buf.get(i + 3).toInt() == 1) {
                    val nalIdx = i + 4
                    if (nalIdx < end && (buf.get(nalIdx).toInt() and 0x1F) == type) return true
                    i += 4
                    continue
                }
            }
            i++
        }
        return false
    }

    fun isKeyFrame(buf: ByteArray): Boolean = containsType(buf, TYPE_IDR)
}
