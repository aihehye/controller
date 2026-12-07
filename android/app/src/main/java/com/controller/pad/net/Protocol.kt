package com.controller.pad.net

import org.json.JSONObject

data class DiscoveredHost(
    val name: String,
    val ip: String,
    val port: Int,
    val lastSeenMs: Long,
)

object Protocol {
    const val INPUT_PORT = 29870
    const val DISCOVERY_PORT = 29871

    const val STATE_PACKET_SIZE = 16
    const val PING_PACKET_SIZE = 10
    const val RUMBLE_PACKET_SIZE = 4
    const val DISCONNECT_PACKET_SIZE = 2

    val DISCOVERY_PROBE: ByteArray = byteArrayOf(
        'P'.code.toByte(),
        'A'.code.toByte(),
        'D'.code.toByte(),
        '?'.code.toByte(),
    )

    val DISCONNECT_PACKET: ByteArray = byteArrayOf(
        'B'.code.toByte(),
        'Y'.code.toByte(),
    )

    // Xbox 360 / XInput button bitmask (little-endian u16)
    const val BTN_DPAD_UP = 1 shl 0
    const val BTN_DPAD_DOWN = 1 shl 1
    const val BTN_DPAD_LEFT = 1 shl 2
    const val BTN_DPAD_RIGHT = 1 shl 3
    const val BTN_START = 1 shl 4
    const val BTN_BACK = 1 shl 5
    const val BTN_L3 = 1 shl 6
    const val BTN_R3 = 1 shl 7
    const val BTN_LB = 1 shl 8
    const val BTN_RB = 1 shl 9
    const val BTN_GUIDE = 1 shl 10
    const val BTN_A = 1 shl 12
    const val BTN_B = 1 shl 13
    const val BTN_X = 1 shl 14
    const val BTN_Y = 1 shl 15

    fun packState(
        out: ByteArray,
        seq: Int,
        buttons: Int,
        lt: Int,
        rt: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
    ) {
        out[0] = 0x50 // 'P'
        out[1] = 0x31 // '1'
        out[2] = (seq and 0xFF).toByte()
        out[3] = ((seq ushr 8) and 0xFF).toByte()
        out[4] = (buttons and 0xFF).toByte()
        out[5] = ((buttons ushr 8) and 0xFF).toByte()
        out[6] = (lt.coerceIn(0, 255) and 0xFF).toByte()
        out[7] = (rt.coerceIn(0, 255) and 0xFF).toByte()
        val clx = lx.coerceIn(-32768, 32767)
        val cly = ly.coerceIn(-32768, 32767)
        val crx = rx.coerceIn(-32768, 32767)
        val cry = ry.coerceIn(-32768, 32767)
        out[8] = (clx and 0xFF).toByte()
        out[9] = ((clx shr 8) and 0xFF).toByte()
        out[10] = (cly and 0xFF).toByte()
        out[11] = ((cly shr 8) and 0xFF).toByte()
        out[12] = (crx and 0xFF).toByte()
        out[13] = ((crx shr 8) and 0xFF).toByte()
        out[14] = (cry and 0xFF).toByte()
        out[15] = ((cry shr 8) and 0xFF).toByte()
    }

    fun packPing(out: ByteArray, nanoTime: Long) {
        out[0] = 0x50 // 'P'
        out[1] = 0x47 // 'G'
        var v = nanoTime
        for (i in 2 until 10) {
            out[i] = (v and 0xFFL).toByte()
            v = v ushr 8
        }
    }

    fun isPongPacket(data: ByteArray, length: Int): Boolean {
        return length >= PING_PACKET_SIZE &&
            data[0] == 0x50.toByte() && // 'P'
            data[1] == 0x4F.toByte()    // 'O'
    }

    fun unpackPongTimestamp(data: ByteArray): Long {
        var result = 0L
        for (i in 9 downTo 2) {
            result = (result shl 8) or (data[i].toLong() and 0xFFL)
        }
        return result
    }

    fun isRumblePacket(data: ByteArray, length: Int): Boolean {
        return length >= RUMBLE_PACKET_SIZE &&
            data[0] == 0x52.toByte() && // 'R'
            data[1] == 0x42.toByte()    // 'B'
    }

    fun unpackRumbleLarge(data: ByteArray): Int = data[2].toInt() and 0xFF

    fun unpackRumbleSmall(data: ByteArray): Int = data[3].toInt() and 0xFF

    fun parseBeacon(payload: String, senderIp: String, nowMs: Long): DiscoveredHost? {
        return try {
            val json = JSONObject(payload.trim())
            if (json.optString("magic") != "PAD0") return null
            val name = json.optString("name").ifBlank { senderIp }
            val port = json.optInt("port", INPUT_PORT).let { if (it in 1..65535) it else INPUT_PORT }
            DiscoveredHost(
                name = name,
                ip = senderIp,
                port = port,
                lastSeenMs = nowMs,
            )
        } catch (_: Exception) {
            null
        }
    }
}
