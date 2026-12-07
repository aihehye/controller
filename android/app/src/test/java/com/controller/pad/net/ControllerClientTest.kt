package com.controller.pad.net

import java.net.DatagramSocket
import org.junit.Assert.assertEquals
import org.junit.Test

class ControllerClientTest {

    @Test
    fun lowLatencyTransportConstants_matchExpectedValues() {
        assertEquals(33_333_333L, ControllerClient.HEARTBEAT_NS)
        assertEquals(250L, ControllerClient.PING_INTERVAL_MS)
        assertEquals(4000L, ControllerClient.PONG_TIMEOUT_MS)
        assertEquals(0.35, ControllerClient.RTT_SMOOTHING_ALPHA, 1e-9)
        DatagramSocket().use { socket ->
            assertEquals(0x00, socket.trafficClass)
        }
    }

    @Test
    fun smoothRtt_usesInitialSampleAndFastAlpha() {
        val first = ControllerClient.smoothRtt(-1.0, 4.0)
        assertEquals(4.0, first, 1e-9)

        val second = ControllerClient.smoothRtt(first, 2.0)
        // 4.0 * 0.65 + 2.0 * 0.35 = 2.6 + 0.7 = 3.3
        assertEquals(3.3, second, 1e-9)
    }
}
