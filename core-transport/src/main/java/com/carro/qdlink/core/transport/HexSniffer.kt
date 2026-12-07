package com.carro.qdlink.core.transport

import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Registra todo el tráfico en un archivo de texto con volcado hexadecimal + ASCII.
 * Es la herramienta principal de la Fase 0 para descubrir el framing real de la radio.
 *
 * Para no saturar el disco cuando arranque el video, cada bloque se trunca a [maxBytesPerChunk]
 * y el registro se detiene tras [maxChunks] bloques (las notas siempre se escriben).
 */
class HexSniffer(
    file: File,
    private val maxBytesPerChunk: Int = 256,
    private val maxChunks: Int = 500,
    private val onLine: ((String) -> Unit)? = null,
) {
    enum class Direction { IN, OUT }

    private val writer = BufferedWriter(FileWriter(file, true))
    private val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private var chunks = 0
    private var closed = false

    @Synchronized
    fun note(text: String) {
        if (closed) return
        val line = "${ts.format(Date())} ## $text"
        writer.write(line); writer.newLine(); writer.flush()
        onLine?.invoke(line)
    }

    @Synchronized
    fun log(dir: Direction, data: ByteArray) {
        if (closed || chunks >= maxChunks) return
        chunks++
        val arrow = if (dir == Direction.IN) "<<" else ">>"
        val header = "${ts.format(Date())} $arrow $dir ${data.size} bytes"
        writer.write(header); writer.newLine()
        writer.write(hexDump(data, maxBytesPerChunk)); writer.flush()
        onLine?.invoke("$header  ${hexPreview(data, 24)}")
        if (chunks == maxChunks) note("sniffer limit reached ($maxChunks chunks)")
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        runCatching { writer.close() }
    }

    companion object {
        fun hexPreview(data: ByteArray, max: Int): String =
            data.take(max).joinToString(" ") { "%02X".format(it) } + if (data.size > max) " …" else ""

        fun hexDump(data: ByteArray, limit: Int = data.size): String {
            val n = minOf(limit, data.size)
            val sb = StringBuilder()
            var off = 0
            while (off < n) {
                val end = minOf(off + 16, n)
                sb.append("  %08X  ".format(off))
                for (i in off until off + 16) {
                    if (i < end) sb.append("%02X ".format(data[i])) else sb.append("   ")
                    if (i == off + 7) sb.append(' ')
                }
                sb.append(" |")
                for (i in off until end) {
                    val c = data[i].toInt() and 0xFF
                    sb.append(if (c in 0x20..0x7E) c.toChar() else '.')
                }
                sb.append("|\n")
                off = end
            }
            if (n < data.size) sb.append("  … (${data.size - n} bytes truncated)\n")
            return sb.toString()
        }
    }
}
