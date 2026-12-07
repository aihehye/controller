package com.controller.pad

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import com.controller.pad.haptics.HapticsEngine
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
    private var latestHosts: List<DiscoveredHost> = emptyList()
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
            onStatusChanged = { snapshot ->
                latestStatus = snapshot
                runOnUiThread {
                    gamepadView.updateConnection(snapshot)
                    activeSheet?.updateStatus(snapshot)
                }
            },
            onHostsUpdated = { hosts ->
                latestHosts = hosts
                runOnUiThread {
                    gamepadView.discoveredHostCount = hosts.size
                    activeSheet?.updateHosts(hosts)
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
    }

    override fun onResume() {
        super.onResume()
        isResumed = true
        enableImmersiveMode()
        client.startDiscovery()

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
        gamepadView.resetInputs()
        haptics.stopAll()
        client.stopDiscovery()
        if (client.isConnectedOrConnecting()) {
            client.disconnect()
        }
    }

    private fun tryAutoReconnectFromBeacon(hosts: List<DiscoveredHost>) {
        if (!isResumed || !autoReconnect || userDisconnected) return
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

    override fun onDestroy() {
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
                userDisconnected = false
                prefs.edit()
                    .putString(KEY_LAST_IP, ip)
                    .putInt(KEY_LAST_PORT, port)
                    .putString(KEY_LAST_NAME, name ?: ip)
                    .apply()
                client.connect(ip, port, name)
            },
            onDisconnect = {
                userDisconnected = true
                client.disconnect()
            },
            onRescan = {
                client.sendProbeNow()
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
        sheet.updateStatus(latestStatus)
        sheet.updateHosts(client.getDiscoveredHosts().ifEmpty { latestHosts })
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
