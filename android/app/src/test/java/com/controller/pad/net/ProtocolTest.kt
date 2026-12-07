package com.controller.pad.net

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ProtocolTest {

    @Test
    fun packState_matchesWireFormatLittleEndian() {
        val buf = ByteArray(Protocol.STATE_PACKET_SIZE)
        val buttons = Protocol.BTN_DPAD_UP or Protocol.BTN_START or Protocol.BTN_LB or Protocol.BTN_A or Protocol.BTN_Y
        // Expected bitmask: bit0 (1) | bit4 (16) | bit8 (256) | bit12 (4096) | bit15 (32768) = 0x9111
        Protocol.packState(
            out = buf,
            seq = 0x1234,
            buttons = buttons,
            lt = 200,
            rt = 255,
            lx = -32768,
            ly = 32767,
            rx = -1234,
            ry = 4321,
        )

        val expected = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply {
            put('P'.code.toByte())
            put('1'.code.toByte())
            putShort(0x1234.toShort())
            putShort(0x9111.toShort())
            put(200.toByte())
            put(255.toByte())
            putShort((-32768).toShort())
            putShort(32767.toShort())
            putShort((-1234).toShort())
            putShort(4321.toShort())
        }.array()

        assertArrayEquals(expected, buf)
    }

    @Test
    fun packPing_and_unpackPong_roundTrip() {
        val ts = 0x0123456789ABCDEFL
        val buf = ByteArray(Protocol.PING_PACKET_SIZE)
        Protocol.packPing(buf, ts)

        assertEquals('P'.code.toByte(), buf[0])
        assertEquals('G'.code.toByte(), buf[1])

        // Simulate host changing 'G' -> 'O'
        buf[1] = 'O'.code.toByte()
        assertTrue(Protocol.isPongPacket(buf, buf.size))
        assertEquals(ts, Protocol.unpackPongTimestamp(buf))
    }

    @Test
    fun rumblePacket_unpacksUnsignedBytes() {
        val buf = byteArrayOf('R'.code.toByte(), 'B'.code.toByte(), 255.toByte(), 128.toByte())
        assertTrue(Protocol.isRumblePacket(buf, buf.size))
        assertEquals(255, Protocol.unpackRumbleLarge(buf))
        assertEquals(128, Protocol.unpackRumbleSmall(buf))
    }

    @Test
    fun parseBeacon_validAndInvalid() {
        val valid = Protocol.parseBeacon("""{"magic":"PAD0","name":"RIG-PC","port":29870,"v":1}""", "192.168.1.44", 1000L)
        assertEquals("RIG-PC", valid?.name)
        assertEquals("192.168.1.44", valid?.ip)
        assertEquals(29870, valid?.port)

        assertNull(Protocol.parseBeacon("""{"magic":"NOPE","name":"X"}""", "192.168.1.44", 1000L))
    }
}
