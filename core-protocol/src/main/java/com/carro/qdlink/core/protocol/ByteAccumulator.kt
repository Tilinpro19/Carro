package com.carro.qdlink.core.protocol

/** Buffer de bytes creciente para reensamblar tramas. No es thread-safe (un solo lector). */
internal class ByteAccumulator(initialCapacity: Int = 64 * 1024) {
    private var buf = ByteArray(initialCapacity)
    var size = 0
        private set

    fun append(data: ByteArray) {
        ensure(size + data.size)
        System.arraycopy(data, 0, buf, size, data.size)
        size += data.size
    }

    operator fun get(i: Int): Byte = buf[i]

    fun copy(from: Int, len: Int): ByteArray = buf.copyOfRange(from, from + len)

    /** Descarta los primeros [n] bytes. */
    fun consume(n: Int) {
        require(n in 0..size)
        System.arraycopy(buf, n, buf, 0, size - n)
        size -= n
    }

    fun clear() { size = 0 }

    /** Índice de la primera aparición de [pattern] a partir de [from], o -1. */
    fun indexOf(pattern: ByteArray, from: Int = 0): Int {
        if (pattern.isEmpty()) return from
        var i = from
        val last = size - pattern.size
        while (i <= last) {
            var match = true
            for (j in pattern.indices) {
                if (buf[i + j] != pattern[j]) { match = false; break }
            }
            if (match) return i
            i++
        }
        return -1
    }

    fun readUInt(offset: Int, width: Int, bigEndian: Boolean): Long {
        var v = 0L
        for (k in 0 until width) {
            val b = buf[offset + (if (bigEndian) k else width - 1 - k)].toLong() and 0xFF
            v = (v shl 8) or b
        }
        return v
    }

    private fun ensure(cap: Int) {
        if (cap <= buf.size) return
        var n = buf.size * 2
        while (n < cap) n *= 2
        buf = buf.copyOf(n)
    }
}

internal fun ByteArray.writeUInt(offset: Int, width: Int, value: Long, bigEndian: Boolean) {
    for (k in 0 until width) {
        val shift = 8 * (if (bigEndian) width - 1 - k else k)
        this[offset + k] = ((value ushr shift) and 0xFF).toByte()
    }
}
