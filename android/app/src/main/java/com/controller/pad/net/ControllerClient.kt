package com.controller.pad.net

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.controller.pad.ui.GamepadState
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport

enum class LinkStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
}

data class ConnectionSnapshot(
    val status: LinkStatus,
    val hostName: String?,
    val hostIp: String?,
    val hostPort: Int,
    val rttMs: Double?,
)

class ControllerClient(
    private val context: Context,
    private val gamepadState: GamepadState,
    private val onRumble: (largeMotor: Int, smallMotor: Int) -> Unit,
    private val onStatusChanged: (ConnectionSnapshot) -> Unit,
    private val onHostsUpdated: (List<DiscoveredHost>) -> Unit,
) {
    companion object {
        internal const val HEARTBEAT_NS = 33_333_333L // 30 Hz idle keepalive (touch events send immediately)
        internal const val PING_INTERVAL_MS = 250L
        internal const val PONG_TIMEOUT_MS = 4000L
        internal const val RTT_SMOOTHING_ALPHA = 0.35
        private const val HOST_STALE_MS = 12_000L
        private const val QR_PROBE_TIMEOUT_MS = 350

        internal fun findReachableHost(link: ConnectionLink): String? {
            val ping = ByteArray(Protocol.PING_PACKET_SIZE)
            val pong = ByteArray(Protocol.PING_PACKET_SIZE)
            for (ip in link.candidates) {
                if (Thread.currentThread().isInterrupted) return null
                try {
                    // A connected UDP socket only accepts replies from this candidate.
                    DatagramSocket().use { socket ->
                        socket.soTimeout = QR_PROBE_TIMEOUT_MS
                        socket.connect(InetAddress.getByName(ip), link.port)
                        val timestamp = System.nanoTime()
                        Protocol.packPing(ping, timestamp)
                        socket.send(DatagramPacket(ping, ping.size))
                        val reply = DatagramPacket(pong, pong.size)
                        socket.receive(reply)
                        if (Protocol.isPongPacket(pong, reply.length) &&
                            Protocol.unpackPongTimestamp(pong) == timestamp
                        ) return ip
                    }
                } catch (_: java.io.IOException) {
                    // Try the next address on a different interface.
                }
            }
            return null
        }

        internal fun smoothRtt(previousRttMs: Double, sampleRttMs: Double): Double {
            return if (previousRttMs < 0.0) {
                sampleRttMs
            } else {
                previousRttMs * (1.0 - RTT_SMOOTHING_ALPHA) + sampleRttMs * RTT_SMOOTHING_ALPHA
            }
        }
    }

    private val running = AtomicBoolean(false)
    private val inputDirty = AtomicBoolean(false)
    private val statusLock = Any()
    private val wifiLockGuard = Any()

    @Volatile private var forcePing = false
    @Volatile private var senderThread: Thread? = null
    @Volatile private var receiverThread: Thread? = null
    @Volatile private var activeSocket: DatagramSocket? = null
    @Volatile private var targetIp: String? = null
    @Volatile private var targetName: String? = null
    @Volatile private var targetPort: Int = Protocol.INPUT_PORT

    @Volatile private var smoothedRttMs: Double = -1.0
    @Volatile private var lastPongElapsedMs: Long = 0L
    @Volatile private var currentStatus: LinkStatus = LinkStatus.DISCONNECTED

    // Discovery
    private val discoveryRunning = AtomicBoolean(false)
    @Volatile private var discoveryThread: Thread? = null
    @Volatile private var discoverySocket: DatagramSocket? = null
    private val discoveredHosts = ConcurrentHashMap<String, DiscoveredHost>()
    private var multicastLock: WifiManager.MulticastLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    fun connect(ip: String, port: Int = Protocol.INPUT_PORT, name: String? = null) {
        val cleanIp = ip.trim()
        if (cleanIp.isEmpty()) return

        disconnect()

        synchronized(statusLock) {
            targetIp = cleanIp
            targetPort = port
            targetName = name ?: cleanIp
            smoothedRttMs = -1.0
            lastPongElapsedMs = 0L
            currentStatus = LinkStatus.CONNECTING
            emitStatus()
        }

        forcePing = true
        running.set(true)
        acquireWifiLock()

        val txThread = Thread({
            runSenderLoop(cleanIp, port)
        }, "PadUdpSender").apply {
            priority = Thread.MAX_PRIORITY
            isDaemon = true
        }
        senderThread = txThread
        txThread.start()
    }

    fun disconnect() {
        val wasRunning = running.getAndSet(false)
        val sock = synchronized(statusLock) {
            val previousSocket = activeSocket
            activeSocket = null
            senderThread?.let { LockSupport.unpark(it) }
            senderThread = null
            previousSocket
        }
        val ip = targetIp
        val port = targetPort

        if (wasRunning && sock != null && !sock.isClosed && ip != null) {
            // Send zeroed state + BY packet off the UI thread cleanly
            Thread({
                try {
                    val addr = InetAddress.getByName(ip)
                    val zeroBuf = ByteArray(Protocol.STATE_PACKET_SIZE)
                    Protocol.packState(zeroBuf, 0, 0, 0, 0, 0, 0, 0, 0)
                    sock.send(DatagramPacket(zeroBuf, zeroBuf.size, addr, port))
                    val bye = Protocol.DISCONNECT_PACKET
                    sock.send(DatagramPacket(bye, bye.size, addr, port))
                    sock.send(DatagramPacket(bye, bye.size, addr, port))
                } catch (_: Exception) {
                } finally {
                    try {
                        sock.close()
                    } catch (_: Exception) {
                    }
                }
            }, "PadUdpBye").start()
        } else {
            try {
                sock?.close()
            } catch (_: Exception) {
            }
        }

        receiverThread = null
        releaseWifiLock()
        synchronized(statusLock) {
            smoothedRttMs = -1.0
            lastPongElapsedMs = 0L
            currentStatus = LinkStatus.DISCONNECTED
            emitStatus()
        }
    }

    fun requestImmediatePing() {
        if (!running.get()) return
        forcePing = true
        val tx = senderThread ?: return
        LockSupport.unpark(tx)
    }

    fun notifyInputChanged() {
        inputDirty.set(true)
        val tx = senderThread ?: return
        LockSupport.unpark(tx)
    }

    fun isConnectedOrConnecting(): Boolean = running.get()

    fun currentSnapshot(): ConnectionSnapshot {
        return ConnectionSnapshot(
            status = currentStatus,
            hostName = targetName,
            hostIp = targetIp,
            hostPort = targetPort,
            rttMs = if (smoothedRttMs >= 0.0) smoothedRttMs else null,
        )
    }

    private fun runSenderLoop(ip: String, port: Int) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        } catch (_: Throwable) {
        }

        val addr = try {
            InetAddress.getByName(ip)
        } catch (_: Exception) {
            if (senderThread === Thread.currentThread()) {
                running.set(false)
                releaseWifiLock()
                synchronized(statusLock) {
                    currentStatus = LinkStatus.DISCONNECTED
                    emitStatus()
                }
            }
            return
        }

        val socket = try {
            DatagramSocket().apply {
                soTimeout = 500
            }
        } catch (_: Exception) {
            if (senderThread === Thread.currentThread()) {
                running.set(false)
                releaseWifiLock()
                synchronized(statusLock) {
                    currentStatus = LinkStatus.DISCONNECTED
                    emitStatus()
                }
            }
            return
        }

        val sender = Thread.currentThread()
        synchronized(statusLock) {
            if (senderThread !== sender || !running.get()) {
                socket.close()
                return
            }
            activeSocket = socket
        }

        val rxThread = Thread({
            runReceiverLoop(socket)
        }, "PadUdpReceiver").apply {
            priority = Thread.MAX_PRIORITY
            isDaemon = true
        }
        receiverThread = rxThread
        rxThread.start()

        val stateBuf = ByteArray(Protocol.STATE_PACKET_SIZE)
        val statePacket = DatagramPacket(stateBuf, stateBuf.size, addr, port)
        val pingBuf = ByteArray(Protocol.PING_PACKET_SIZE)
        val pingPacket = DatagramPacket(pingBuf, pingBuf.size, addr, port)
        val snapshot = GamepadState.Snapshot()

        var seq = 0
        var lastPingMs = 0L
        var lastStatusCheckMs = 0L

        while (senderThread === sender && running.get()) {
            val nowMs = SystemClock.elapsedRealtime()

            // Send Ping every 250ms (or immediately when requested)
            if (forcePing || nowMs - lastPingMs >= PING_INTERVAL_MS) {
                forcePing = false
                lastPingMs = nowMs
                Protocol.packPing(pingBuf, System.nanoTime())
                try {
                    socket.send(pingPacket)
                } catch (_: Exception) {
                }
            }

            // Read latest lock-free gamepad state and send P1 packet
            inputDirty.set(false)
            gamepadState.readInto(snapshot)
            Protocol.packState(
                out = stateBuf,
                seq = seq,
                buttons = snapshot.buttons,
                lt = snapshot.lt,
                rt = snapshot.rt,
                lx = snapshot.lx,
                ly = snapshot.ly,
                rx = snapshot.rx,
                ry = snapshot.ry,
            )
            seq = (seq + 1) and 0xFFFF

            try {
                socket.send(statePacket)
            } catch (_: Exception) {
            }

            // Periodically verify pong freshness (transition CONNECTED <-> CONNECTING)
            if (nowMs - lastStatusCheckMs >= 250L) {
                lastStatusCheckMs = nowMs
                synchronized(statusLock) {
                    if (senderThread === sender && running.get()) {
                        val isAlive = lastPongElapsedMs > 0L && (nowMs - lastPongElapsedMs) <= PONG_TIMEOUT_MS
                        val nextStatus = if (isAlive) LinkStatus.CONNECTED else LinkStatus.CONNECTING
                        if (nextStatus != currentStatus) {
                            currentStatus = nextStatus
                            emitStatus()
                        }
                    }
                }
            }

            if (!inputDirty.get() && !forcePing) {
                LockSupport.parkNanos(HEARTBEAT_NS)
            }
        }
    }

    private fun runReceiverLoop(socket: DatagramSocket) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        } catch (_: Throwable) {
        }

        val buf = ByteArray(64)
        val packet = DatagramPacket(buf, buf.size)
        while (activeSocket === socket && running.get() && !socket.isClosed) {
            try {
                socket.receive(packet)
                val recvNs = System.nanoTime()
                val len = packet.length
                if (Protocol.isPongPacket(buf, len)) {
                    val sentNs = Protocol.unpackPongTimestamp(buf)
                    val rttNs = recvNs - sentNs
                    val rttMs = rttNs / 1_000_000.0
                    if (rttMs in 0.0..5000.0) {
                        synchronized(statusLock) {
                            if (activeSocket === socket && running.get()) {
                                smoothedRttMs = smoothRtt(smoothedRttMs, rttMs)
                                lastPongElapsedMs = SystemClock.elapsedRealtime()
                                currentStatus = LinkStatus.CONNECTED
                                emitStatus()
                            }
                        }
                    }
                } else if (activeSocket === socket && Protocol.isRumblePacket(buf, len)) {
                    val large = Protocol.unpackRumbleLarge(buf)
                    val small = Protocol.unpackRumbleSmall(buf)
                    onRumble(large, small)
                }
            } catch (_: SocketTimeoutException) {
                // Expected; keep looping while running
            } catch (_: Exception) {
                if (!running.get() || socket.isClosed) break
            }
        }
    }

    private fun emitStatus() {
        onStatusChanged(currentSnapshot())
    }

    private fun acquireWifiLock() {
        synchronized(wifiLockGuard) {
            try {
                if (wifiLock == null) {
                    val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        @Suppress("DEPRECATION")
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    wifiLock = wm?.createWifiLock(lockMode, "PadLowLatencyLock")?.apply {
                        setReferenceCounted(false)
                    }
                }
                if (wifiLock?.isHeld == false) {
                    wifiLock?.acquire()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun releaseWifiLock() {
        synchronized(wifiLockGuard) {
            try {
                if (wifiLock?.isHeld == true) {
                    wifiLock?.release()
                }
            } catch (_: Exception) {
            }
            wifiLock = null
        }
    }

    // --- LAN Discovery (UDP 29871) ---

    fun startDiscovery() {
        if (discoveryRunning.getAndSet(true)) {
            sendProbeNow()
            return
        }

        try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wm?.createMulticastLock("PadDiscoveryLock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }

        val t = Thread({
            runDiscoveryLoop()
        }, "PadDiscovery").apply {
            isDaemon = true
        }
        discoveryThread = t
        t.start()
    }

    fun stopDiscovery() {
        discoveryRunning.set(false)
        try {
            discoverySocket?.close()
        } catch (_: Exception) {
        }
        discoverySocket = null
        discoveryThread = null
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Exception) {
        }
        multicastLock = null
    }

    fun sendProbeNow() {
        Thread({
            val sock = discoverySocket
            if (sock != null && !sock.isClosed) {
                sendProbePackets(sock)
            } else {
                try {
                    DatagramSocket().use { temp ->
                        temp.broadcast = true
                        sendProbePackets(temp)
                    }
                } catch (_: Exception) {
                }
            }
        }, "PadProbe").start()
    }

    fun getDiscoveredHosts(): List<DiscoveredHost> {
        val now = System.currentTimeMillis()
        val iter = discoveredHosts.entries.iterator()
        var changed = false
        while (iter.hasNext()) {
            val entry = iter.next()
            if (now - entry.value.lastSeenMs > HOST_STALE_MS) {
                iter.remove()
                changed = true
            }
        }
        val list = discoveredHosts.values.sortedBy { it.name.lowercase() }
        if (changed) onHostsUpdated(list)
        return list
    }

    private fun runDiscoveryLoop() {
        val socket = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                soTimeout = 1000
                bind(InetSocketAddress(Protocol.DISCOVERY_PORT))
            }
        } catch (_: Exception) {
            try {
                DatagramSocket().apply {
                    broadcast = true
                    soTimeout = 1000
                }
            } catch (_: Exception) {
                discoveryRunning.set(false)
                return
            }
        }

        discoverySocket = socket
        sendProbePackets(socket)

        val buf = ByteArray(1024)
        val packet = DatagramPacket(buf, buf.size)
        var lastProbeMs = System.currentTimeMillis()

        while (discoveryRunning.get() && !socket.isClosed) {
            try {
                socket.receive(packet)
                val senderIp = packet.address?.hostAddress ?: continue
                val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                val host = Protocol.parseBeacon(text, senderIp, System.currentTimeMillis())
                if (host != null) {
                    discoveredHosts[host.ip] = host
                    onHostsUpdated(discoveredHosts.values.sortedBy { it.name.lowercase() })
                }
            } catch (_: SocketTimeoutException) {
                val now = System.currentTimeMillis()
                if (now - lastProbeMs >= 2000L) {
                    lastProbeMs = now
                    sendProbePackets(socket)
                    getDiscoveredHosts()
                }
            } catch (_: Exception) {
                if (!discoveryRunning.get() || socket.isClosed) break
            }
        }
    }

    private fun sendProbePackets(socket: DatagramSocket) {
        val probe = Protocol.DISCOVERY_PROBE
        try {
            val globalAddr = InetAddress.getByName("255.255.255.255")
            socket.send(DatagramPacket(probe, probe.size, globalAddr, Protocol.DISCOVERY_PORT))
        } catch (_: Exception) {
        }

        // Also probe subnet-directed broadcast addresses for reliability across Windows networks
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                for (ifaceAddr in nif.interfaceAddresses) {
                    val bcast = ifaceAddr.broadcast ?: continue
                    try {
                        socket.send(DatagramPacket(probe, probe.size, bcast, Protocol.DISCOVERY_PORT))
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }
    }
}
