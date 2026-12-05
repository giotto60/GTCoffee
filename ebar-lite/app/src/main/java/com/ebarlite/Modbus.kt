package com.ebarlite

/** Minimal Modbus RTU frame building/parsing. */
object Modbus {

    fun readCoils(slave: Int, addr: Int, count: Int) = frame(slave, 0x01, u16(addr), u16(count))

    fun readRegisters(slave: Int, addr: Int, count: Int) = frame(slave, 0x03, u16(addr), u16(count))

    fun writeCoil(slave: Int, addr: Int, on: Boolean) = frame(slave, 0x05, u16(addr), u16(if (on) 0xFF00 else 0))

    fun writeRegister(slave: Int, addr: Int, value: Int) = frame(slave, 0x06, u16(addr), u16(value))

    fun writeRegisters(slave: Int, addr: Int, values: IntArray): ByteArray {
        val data = values.fold(byteArrayOf()) { acc, v -> acc + u16(v) }
        return frame(slave, 0x10, u16(addr), u16(values.size), byteArrayOf(data.size.toByte()), data)
    }

    /**
     * Length of the reply frame at the start of [buf], null if more bytes are needed to tell,
     * or -1 if it isn't a frame we understand.
     */
    fun expectedLength(buf: ByteArray, len: Int): Int? {
        if (len < 3) return null
        val fn = buf[1].toInt() and 0xFF
        return when {
            fn and 0x80 != 0 -> 5
            fn == 0x01 || fn == 0x03 -> 5 + (buf[2].toInt() and 0xFF)
            fn == 0x05 || fn == 0x06 || fn == 0x10 -> 8
            else -> -1
        }
    }

    /** True if [reply] has the shape of an answer to [request] (same function, and for reads the same amount of data). */
    fun answers(request: ByteArray, reply: ByteArray): Boolean {
        if (reply[1] != request[1]) return false
        val count = ((request[4].toInt() and 0xFF) shl 8) or (request[5].toInt() and 0xFF)
        return when (request[1].toInt()) {
            0x03 -> (reply[2].toInt() and 0xFF) == count * 2
            0x01 -> (reply[2].toInt() and 0xFF) == (count + 7) / 8
            else -> true
        }
    }

    fun crcOk(f: ByteArray): Boolean {
        if (f.size < 4) return false
        val crc = crc16(f, f.size - 2)
        return (f[f.size - 2].toInt() and 0xFF) == (crc and 0xFF) && (f[f.size - 1].toInt() and 0xFF) == (crc shr 8)
    }

    private fun frame(slave: Int, fn: Int, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(byteArrayOf(slave.toByte(), fn.toByte())) { acc, p -> acc + p }
        val crc = crc16(body, body.size)
        return body + byteArrayOf((crc and 0xFF).toByte(), (crc shr 8).toByte())
    }

    private fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())

    private fun crc16(data: ByteArray, len: Int): Int {
        var crc = 0xFFFF
        for (i in 0 until len) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1 }
        }
        return crc
    }
}
