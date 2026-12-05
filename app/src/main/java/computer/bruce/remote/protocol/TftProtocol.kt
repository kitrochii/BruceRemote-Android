// SPDX-License-Identifier: AGPL-3.0-only
// Protocol ported from BruceDevices/App-IOS, TFTFrame.swift (see NOTICE).
package computer.bruce.remote.protocol

data class TftPacket(val function: Int, val values: List<Int>, val text: String = "") {
    fun raw(i: Int) = values[i]
    fun coord(i: Int) = values[i].toShort().toFloat()

    companion object {
        // Numeric word count; opcodes 18 and 99 additionally have a byte field.
        private val words = mapOf(
            0 to 1, 1 to 5, 2 to 5, 3 to 6, 4 to 6, 5 to 4, 6 to 4,
            7 to 7, 8 to 7, 9 to 5, 10 to 5, 11 to 5, 12 to 8, 13 to 7,
            14 to 5, 15 to 5, 16 to 5, 17 to 5, 18 to 4, 19 to 3,
            20 to 4, 21 to 4, 99 to 2
        )
        fun known(function: Int) = function in words
        fun decode(bytes: ByteArray): TftPacket? {
            if (bytes.size < 3 || bytes[0].toInt() and 255 != 0xAA ||
                bytes[1].toInt() and 255 != bytes.size) return null
            val fn = bytes[2].toInt() and 255
            val count = words[fn] ?: return null
            val extra = if (fn == 18 || fn == 99) 1 else 0
            if (bytes.size < 3 + count * 2 + extra) return null
            var index = 3
            val values = ArrayList<Int>()
            repeat(count) {
                values += ((bytes[index].toInt() and 255) shl 8) or
                    (bytes[index + 1].toInt() and 255)
                index += 2
            }
            if (extra != 0) values += bytes[index++].toInt() and 255
            val text = if (fn in 14..18) bytes.copyOfRange(index, bytes.size)
                .toString(Charsets.UTF_8).trimEnd('\u0000') else ""
            return TftPacket(fn, values, text)
        }
    }
}

/** Byte-level framing: UTF-8 must never be decoded before binary packets are removed. */
class TftDemuxer {
    private var pending = byteArrayOf()
    data class Result(val text: ByteArray, val packets: List<TftPacket>)

    fun reset() { pending = byteArrayOf() }

    fun consume(data: ByteArray): Result {
        val bytes = pending + data
        val text = java.io.ByteArrayOutputStream()
        val packets = ArrayList<TftPacket>()
        var index = 0
        while (index < bytes.size) {
            if (bytes[index].toInt() and 255 != 0xAA) {
                text.write(bytes[index++].toInt())
                continue
            }
            if (bytes.size - index < 3) break
            val size = bytes[index + 1].toInt() and 255
            val fn = bytes[index + 2].toInt() and 255
            if (size < 3 || !TftPacket.known(fn)) {
                text.write(bytes[index++].toInt())
                continue
            }
            if (bytes.size - index < size) break
            TftPacket.decode(bytes.copyOfRange(index, index + size))?.let(packets::add)
            index += size
        }
        pending = bytes.copyOfRange(index, bytes.size)
        return Result(text.toByteArray(), packets)
    }
}
