package com.controller.pad

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Toast
import com.controller.pad.haptics.HapticsEngine
import com.controller.pad.net.ConnectionLink
import com.controller.pad.net.ConnectionSnapshot
import com.controller.pad.net.ControllerClient
import com.controller.pad.net.DiscoveredHost
import com.controller.pad.net.LinkStatus
import com.controller.pad.net.Protocol
import com.controller.pad.ui.ConnectionSheet
import com.controller.pad.ui.GamepadState
import com.controller.pad.ui.GamepadView
import com.controller.pad.ui.StickFeel

class MainActivity : Activity() {

    companion object {
        private const val PREFS = "pad_prefs"
        private const val KEY_LAST_IP = "last_ip"
        private const val KEY_LAST_PORT = "last_port"
        private const val KEY_LAST_NAME = "last_name"
        private const val KEY_AUTO_RECONNECT = "auto_reconnect"
        private const val KEY_HAPTICS = "micro_haptics"
        private const val KEY_SHOW_DPAD = "show_dpad"
        private const val KEY_STICK_FEEL = "stick_feel"
    }

    private lateinit var gamepadView: GamepadView
    private lateinit var gamepadState: GamepadState
    private lateinit var haptics: HapticsEngine
    private lateinit var client: ControllerClient

    private var activeSheet: ConnectionSheet? = null
    private var latestStatus = ConnectionSnapshot(
        status = LinkStatus.DISCONNECTED,
        hostName = null,
        hostIp = null,
        hostPort = Protocol.INPUT_PORT,
        rttMs = null,
    )

    private var autoReconnect = true
    private var userDisconnected = false
    private var isResumed = false
    private var showOnboardingOnResume = true
    private var pendingQr: ConnectionLink? = null
    private var qrProbe: Thread? = null
    private var qrMessage: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        autoReconnect = prefs.getBoolean(KEY_AUTO_RECONNECT, true)
        val hapticsEnabled = prefs.getBoolean(KEY_HAPTICS, true)
        val showDpad = prefs.getBoolean(KEY_SHOW_DPAD, true)
        val stickFeel = StickFeel.fromKey(prefs.getString(KEY_STICK_FEEL, null))

        gamepadState = GamepadState()
        haptics = HapticsEngine(this).apply {
            microHapticsEnabled = hapticsEnabled
        }

        client = ControllerClient(
            context = this,
            gamepadState = gamepadState,
            onRumble = { large, small -> haptics.applyRumble(large, small) },
            onStatusChanged = {
                runOnUiThread {
                    if (!isDestroyed) updateConnectionStatus(client.currentSnapshot())
                }
            },
            onHostsUpdated = { hosts ->
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    gamepadView.discoveredHostCount = hosts.size
                    activeSheet?.updateHosts(hosts)
                    activeSheet?.updateStatus(latestStatus, qrMessage)
                    tryAutoReconnectFromBeacon(hosts)
                }
            },
        )

        gamepadView = GamepadView(this).apply {
            this.gamepadState = this@MainActivity.gamepadState
            this.haptics = this@MainActivity.haptics
            this.showDpad = showDpad
            this.stickFeel = stickFeel
            this.onInputChanged = { client.notifyInputChanged() }
            this.onStatusPillTapped = { openConnectionSheet() }
        }

        setContentView(gamepadView)
        enableImmersiveMode()
        handleConnectionIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleConnectionIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        isResumed = true
        enableImmersiveMode()
        client.startDiscovery()

        if (showOnboardingOnResume || pendingQr != null || qrMessage != null) {
            showOnboardingOnResume = false
            if (latestStatus.status != LinkStatus.CONNECTED) openConnectionSheet()
        }
        if (pendingQr != null) {
            connectFromQr()
            return
        }

        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastIp = prefs.getString(KEY_LAST_IP, null)
        val lastPort = prefs.getInt(KEY_LAST_PORT, Protocol.INPUT_PORT)
        val lastName = prefs.getString(KEY_LAST_NAME, null)

        if (autoReconnect && !userDisconnected && !lastIp.isNullOrBlank()) {
            if (!client.isConnectedOrConnecting()) {
                client.connect(lastIp, lastPort, lastName)
            } else if (latestStatus.status == LinkStatus.CONNECTING) {
                client.requestImmediatePing()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        isResumed = false
        qrProbe?.interrupt()
        qrProbe = null
        gamepadView.resetInputs()
        haptics.stopAll()
        client.stopDiscovery()
        if (client.isConnectedOrConnecting()) {
            client.disconnect()
        }
    }

    private fun tryAutoReconnectFromBeacon(hosts: List<DiscoveredHost>) {
        if (!isResumed || !autoReconnect || userDisconnected || pendingQr != null) return
        val status = client.currentSnapshot().status
        if (status == LinkStatus.CONNECTED) return

        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastIp = prefs.getString(KEY_LAST_IP, null)?.trim()
        val lastPort = prefs.getInt(KEY_LAST_PORT, Protocol.INPUT_PORT)
        val lastName = prefs.getString(KEY_LAST_NAME, null)?.trim()
        if (lastIp.isNullOrBlank()) return

        val matched = hosts.firstOrNull { it.ip == lastIp }
            ?: if (!lastName.isNullOrBlank() && lastName != lastIp && lastName != "USB") {
                hosts.firstOrNull { it.name == lastName }
            } else {
                null
            }
            ?: return

        if (matched.ip != lastIp || matched.port != lastPort || matched.name != lastName) {
            prefs.edit()
                .putString(KEY_LAST_IP, matched.ip)
                .putInt(KEY_LAST_PORT, matched.port)
                .putString(KEY_LAST_NAME, matched.name)
                .apply()
        }

        val current = client.currentSnapshot()
        if (current.status == LinkStatus.DISCONNECTED) {
            client.connect(matched.ip, matched.port, matched.name)
        } else if (current.status == LinkStatus.CONNECTING) {
            if (current.hostIp != matched.ip || current.hostPort != matched.port) {
                client.connect(matched.ip, matched.port, matched.name)
            } else {
                client.requestImmediatePing()
            }
        }
    }

    private fun handleConnectionIntent(intent: Intent) {
        val uri = intent.data ?: return
        if (intent.action != Intent.ACTION_VIEW || uri.scheme != "controller" || uri.host != "connect") return

        clearQrAttempt()
        pendingQr = ConnectionLink.parse(uri.toString())
        if (pendingQr == null) {
            qrMessage = "This QR code couldn't be read."
        } else {
            userDisconnected = true
            if (client.isConnectedOrConnecting()) client.disconnect()
            qrMessage = "Looking for your PC…"
        }
        if (isResumed) {
            openConnectionSheet()
            activeSheet?.updateStatus(latestStatus, qrMessage)
            connectFromQr()
        }
    }

    private fun connectFromQr() {
        val link = pendingQr ?: return
        if (qrProbe != null || client.isConnectedOrConnecting()) return
        qrMessage = "Looking for your PC…"
        activeSheet?.updateStatus(latestStatus, qrMessage)
        qrProbe = Thread({
            val worker = Thread.currentThread()
            val ip = ControllerClient.findReachableHost(link)
            runOnUiThread {
                if (qrProbe === worker) {
                    qrProbe = null
                    if (ip == null) {
                        pendingQr = null
                        qrMessage = "Couldn't reach your PC. Check the connection and scan again."
                        activeSheet?.updateStatus(latestStatus, qrMessage)
                    } else {
                        qrMessage = null
                        client.connect(ip, link.port, link.name)
                    }
                }
            }
        }, "PadQrProbe").apply { isDaemon = true }
        qrProbe?.start()
    }

    private fun clearQrAttempt() {
        qrProbe?.interrupt()
        qrProbe = null
        pendingQr = null
        qrMessage = null
    }

    private fun updateConnectionStatus(snapshot: ConnectionSnapshot) {
        val newlyConnected = latestStatus.status != LinkStatus.CONNECTED && snapshot.status == LinkStatus.CONNECTED
        latestStatus = snapshot
        gamepadView.updateConnection(snapshot)
        activeSheet?.updateStatus(snapshot, qrMessage)
        if (newlyConnected && isResumed) {
            if (pendingQr != null) {
                snapshot.hostIp?.let { saveHost(it, snapshot.hostPort, snapshot.hostName) }
                userDisconnected = false
                clearQrAttempt()
            }
            activeSheet?.dismiss()
            Toast.makeText(this, "Connected to ${snapshot.hostName ?: snapshot.hostIp}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveHost(ip: String, port: Int, name: String?) {
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LAST_IP, ip)
            .putInt(KEY_LAST_PORT, port)
            .putString(KEY_LAST_NAME, name ?: ip)
            .apply()
    }

    override fun onDestroy() {
        clearQrAttempt()
        super.onDestroy()
        activeSheet?.dismiss()
        activeSheet = null
        haptics.shutdown()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enableImmersiveMode()
        }
    }

    private fun openConnectionSheet() {
        if (activeSheet?.isShowing == true) return
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastIp = prefs.getString(KEY_LAST_IP, "") ?: ""

        client.sendProbeNow()

        val sheet = ConnectionSheet(
            context = this,
            initialIp = lastIp,
            initialAutoReconnect = autoReconnect,
            initialHaptics = haptics.microHapticsEnabled,
            initialShowDpad = gamepadView.showDpad,
            initialStickFeel = gamepadView.stickFeel,
            onConnectHost = { ip, port, name ->
                clearQrAttempt()
                userDisconnected = false
                saveHost(ip, port, name)
                client.connect(ip, port, name)
            },
            onDisconnect = {
                clearQrAttempt()
                userDisconnected = true
                client.disconnect()
            },
            onAutoReconnectChanged = { enabled ->
                autoReconnect = enabled
                prefs.edit().putBoolean(KEY_AUTO_RECONNECT, enabled).apply()
            },
            onHapticsChanged = { enabled ->
                haptics.microHapticsEnabled = enabled
                prefs.edit().putBoolean(KEY_HAPTICS, enabled).apply()
            },
            onShowDpadChanged = { enabled ->
                gamepadView.showDpad = enabled
                prefs.edit().putBoolean(KEY_SHOW_DPAD, enabled).apply()
            },
            onStickFeelChanged = { preset ->
                gamepadView.stickFeel = preset
                prefs.edit().putString(KEY_STICK_FEEL, preset.key).apply()
            },
        )
        sheet.setOnDismissListener {
            activeSheet = null
            enableImmersiveMode()
        }
        activeSheet = sheet
        sheet.show()
        sheet.updateHosts(client.getDiscoveredHosts())
        sheet.updateStatus(latestStatus, qrMessage)
    }

    private fun enableImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (Build.VERSION.SDK_INT < 35) {
                @Suppress("DEPRECATION")
                window.setDecorFitsSystemWindows(false)
            }
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                )
        }
    }
}
