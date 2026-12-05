package computer.bruce.remote.protocol

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class TftProtocolTest {
    private fun packet(fn: Int, vararg values: Int): ByteArray =
        byteArrayOf(0xAA.toByte(), (3 + values.size * 2).toByte(), fn.toByte()) +
            values.flatMap { listOf((it shr 8).toByte(), it.toByte()) }.toByteArray()

    @Test fun `packet survives every possible BLE split`() {
        val source = packet(2, 10, 20, 120, 40, 0xF81F)
        for (split in 0..source.size) {
            val parser = TftDemuxer()
            val first = parser.consume(source.copyOfRange(0, split))
            val second = parser.consume(source.copyOfRange(split, source.size))
            val output = first.packets + second.packets
            assertEquals(1, output.size)
            assertEquals(listOf(10, 20, 120, 40, 0xF81F), output.single().values)
            assertTrue(first.text.isEmpty() && second.text.isEmpty())
        }
    }

    @Test fun `one-byte notifications work`() {
        val parser = TftDemuxer()
        val output = packet(0, 0xFFFF).flatMap { parser.consume(byteArrayOf(it)).packets }
        assertEquals(0xFFFF, output.single().raw(0))
    }

    @Test fun `interleaved binary and UTF8 do not corrupt terminal`() {
        val parser = TftDemuxer()
        val source = "Привет\r\n".toByteArray() + packet(0, 0) +
            "1ª posição\r\n".toByteArray() + packet(19, 3, 5, 0x07E0)
        val bytes = ByteArrayOutputStream()
        val packets = mutableListOf<TftPacket>()
        source.forEach {
            val result = parser.consume(byteArrayOf(it))
            bytes.write(result.text)
            packets += result.packets
        }
        assertEquals("Привет\r\n1ª posição\r\n", bytes.toByteArray().toString(Charsets.UTF_8))
        assertEquals(listOf(0, 19), packets.map { it.function })
    }

    @Test fun `negative coordinates remain signed`() {
        val decoded = TftPacket.decode(packet(11, -10, -1, 100, 25, 65535))!!
        assertEquals(-10f, decoded.coord(0))
        assertEquals(-1f, decoded.coord(1))
        assertEquals(65535, decoded.raw(4))
    }

    @Test fun `screen info includes rotation byte`() {
        val bytes = byteArrayOf(0xAA.toByte(), 8, 99, 1, 64, 0, 170.toByte(), 1)
        assertEquals(listOf(320, 170, 1), TftPacket.decode(bytes)!!.values)
    }

    @Test fun `text fields decode after numeric words`() {
        val base = packet(14, 160, 20, 2, 0xFFFF, 0)
        val text = "Bruce".toByteArray()
        val full = (base + text).apply { this[1] = size.toByte() }
        assertEquals("Bruce", TftPacket.decode(full)!!.text)
    }

    @Test fun `image fields include byte filesystem and path`() {
        val bytes = packet(18, 12, 34, 1, 0) + byteArrayOf(1) + "/logo.jpg".toByteArray()
        bytes[1] = bytes.size.toByte()
        val result = TftPacket.decode(bytes)!!
        assertEquals(listOf(12, 34, 1, 0, 1), result.values)
        assertEquals("/logo.jpg", result.text)
    }

    @Test fun `invalid header candidates pass through as text`() {
        val parser = TftDemuxer()
        val bytes = byteArrayOf(0xAA.toByte(), 2, 0, 0xAA.toByte(), 10, 88)
        val result = parser.consume(bytes)
        assertArrayEquals(bytes, result.text)
        assertTrue(result.packets.isEmpty())
    }

    @Test fun `truncated argument body is discarded then parser recovers`() {
        val bad = byteArrayOf(0xAA.toByte(), 4, 2, 1)
        assertNull(TftPacket.decode(bad))
        val result = TftDemuxer().consume(bad + packet(0, 123))
        assertEquals(123, result.packets.single().raw(0))
    }

    @Test fun `reset drops incomplete packet from previous connection`() {
        val parser = TftDemuxer()
        parser.consume(byteArrayOf(0xAA.toByte(), 15, 2))
        parser.reset()
        assertEquals("ready\r\n", parser.consume("ready\r\n".toByteArray()).text.toString(Charsets.UTF_8))
    }

    @Test fun `packet length and opcode are validated`() {
        assertNull(TftPacket.decode(byteArrayOf(0xAA.toByte(), 3, 88)))
        assertNull(TftPacket.decode(byteArrayOf(0xAA.toByte(), 7, 0, 0, 0)))
        assertNull(TftPacket.decode(byteArrayOf(0, 5, 0, 0, 0)))
    }

    @Test fun `all primitive layouts decode`() {
        val counts = listOf(1, 5, 5, 6, 6, 4, 4, 7, 7, 5, 5, 5, 8, 7, 5, 5, 5, 5, 4, 3, 4, 4)
        counts.forEachIndexed { fn, count ->
            val raw = packet(fn, *IntArray(count) { it })
            val bytes = if (fn == 18) (raw + byteArrayOf(1)).apply { this[1] = size.toByte() } else raw
            assertNotNull("opcode $fn", TftPacket.decode(bytes))
        }
    }

    @Test fun `typed navigation matches firmware`() {
        assertEquals("nav prev", Nav.PREVIOUS.line)
        assertEquals("nav sel 600", Nav.SELECT.held().line)
        assertEquals("nav esc", Nav.ESCAPE.line)
        assertEquals("display start", Display.START.line)
        assertEquals("display stop", Display.STOP.line)
    }

    @Test fun `power commands use firmware power namespace`() {
        assertEquals("power reboot", Power.REBOOT.line)
        assertEquals("power sleep", Power.SLEEP.line)
        assertEquals("power off", Power.OFF.line)
    }
}
