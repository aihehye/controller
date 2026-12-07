package com.controller.pad.ui

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.controller.pad.net.ConnectionSnapshot
import com.controller.pad.net.DiscoveredHost
import com.controller.pad.net.LinkStatus
import com.controller.pad.net.Protocol
import kotlin.math.roundToInt

class ConnectionSheet(
    context: Context,
    private val initialIp: String,
    private val initialAutoReconnect: Boolean,
    private val initialHaptics: Boolean,
    private val initialShowDpad: Boolean,
    private val initialStickFeel: StickFeel,
    private val onConnectHost: (ip: String, port: Int, name: String?) -> Unit,
    private val onDisconnect: () -> Unit,
    private val onAutoReconnectChanged: (Boolean) -> Unit,
    private val onHapticsChanged: (Boolean) -> Unit,
    private val onShowDpadChanged: (Boolean) -> Unit,
    private val onStickFeelChanged: (StickFeel) -> Unit,
) : Dialog(context) {

    private companion object {
        const val OBSIDIAN = 0xFF0A0A0C.toInt()
        const val SURFACE = 0xFF131318.toInt()
        const val BORDER = 0xFF303039.toInt()
        const val EMERALD = 0xFF22E58A.toInt()
        const val TEXT = 0xFFF3F4F8.toInt()
        const val MUTED = 0xFFAAABB6.toInt()
    }

    private lateinit var statusLine: TextView
    private lateinit var hostsContainer: LinearLayout
    private lateinit var ipInput: EditText
    private lateinit var disconnectButton: Button
    private var displayedHosts: List<Triple<String, String, Int>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = column().apply {
            background = rounded(OBSIDIAN, 20f, BORDER)
            val padding = dp(16f)
            setPadding(padding, dp(10f), padding, padding)
            isFocusableInTouchMode = true
        }
        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(heading("Controller Link", 21f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        header.addView(button("Done") { dismiss() })
        root.addView(header)

        statusLine = label("Looking for PCs…", 13f, MUTED).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(statusLine)

        val body = column()
        body.addSpaced(heading("Instant Connect"), top = 12)
        hostsContainer = column().apply { clipChildren = false }
        body.addView(hostsContainer)
        body.addSpaced(card(
            title = "Scan Laptop QR",
            description = "Run Controller on your PC and point your phone camera at the QR code to connect instantly.",
        ))

        body.addSpaced(heading("Pick Your Speed"), top = 16)
        body.addSpaced(card("USB-C Cable", "Plug into PC and turn on USB Tethering.", "FASTEST · ~3 ms").apply {
            addSpaced(button("Open USB Settings") { openUsbSettings() })
        })
        body.addSpaced(card(
            title = "Laptop 5 GHz Hotspot",
            description = "Turn on Windows Mobile Hotspot (5 GHz) and join it from Wi-Fi.",
            rank = "FASTER · 4–6 ms",
        ).apply {
            addSpaced(button("Open Wi-Fi") { openSettings(Intent(Settings.ACTION_WIFI_SETTINGS)) })
        })
        body.addSpaced(card(
            title = "Same Wi-Fi",
            description = "Keep phone and PC on the same Wi-Fi — your PC shows up above automatically.",
            rank = "EASIEST · 4–9 ms",
        ))

        body.addSpaced(heading("Controls & Feel"), top = 16)
        body.addSpaced(column().apply {
            addView(label("Stick Feel", 13f, MUTED))
            addView(stickFeelSelector())
            addView(toggle("Haptics", initialHaptics, onHapticsChanged))
            addView(toggle("Show D-Pad", initialShowDpad, onShowDpadChanged))
            addView(toggle("Auto-Reconnect", initialAutoReconnect, onAutoReconnectChanged))
        })
        body.addSpaced(manualIpPanel())

        disconnectButton = button("Disconnect", textColor = 0xFFFCA5A5.toInt(), action = onDisconnect)
        body.addSpaced(disconnectButton)
        root.addView(ScrollView(context).apply {
            addView(body)
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        setContentView(root)
        window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            val width = (context.resources.displayMetrics.widthPixels * 0.9f).roundToInt()
            setLayout(minOf(width, dp(540f)), WRAP_CONTENT)
        }
        root.requestFocus()
    }

    fun updateStatus(snapshot: ConnectionSnapshot, message: String? = null) {
        if (!::statusLine.isInitialized) return
        val host = snapshot.hostName ?: snapshot.hostIp.orEmpty()
        val statusText = message ?: when (snapshot.status) {
            LinkStatus.CONNECTED -> "Connected to $host"
            LinkStatus.CONNECTING -> "Connecting to $host…"
            LinkStatus.DISCONNECTED ->
                if (displayedHosts.isNullOrEmpty()) "Looking for PCs…" else "Choose a PC to connect."
        }
        if (statusLine.text != statusText) statusLine.text = statusText
        statusLine.setTextColor(if (snapshot.status == LinkStatus.CONNECTED) EMERALD else MUTED)
        disconnectButton.visibility = if (snapshot.status == LinkStatus.DISCONNECTED) View.GONE else View.VISIBLE
    }

    fun updateHosts(hosts: List<DiscoveredHost>) {
        if (!::hostsContainer.isInitialized) return
        val options = hosts.map { Triple(it.name, it.ip, it.port) }
        if (displayedHosts == options) return
        displayedHosts = options
        hostsContainer.removeAllViews()
        for ((index, host) in hosts.withIndex()) {
            hostsContainer.addSpaced(button(
                title = "Tap to Connect — ${host.name}\n${host.ip}",
                primary = index == 0,
            ) {
                onConnectHost(host.ip, host.port, host.name)
            })
        }
    }

    private fun card(title: String, description: String, rank: String? = null): LinearLayout =
        column().apply {
            background = rounded(SURFACE, 12f, BORDER)
            val padding = dp(12f)
            setPadding(padding, padding, padding, padding)
            rank?.let { addView(label(it, 12f, EMERALD)) }
            addView(heading(title))
            addSpaced(label(description, 14f, MUTED), top = 2)
        }

    private fun manualIpPanel(): LinearLayout = column().apply {
        val fields = column().apply {
            visibility = View.GONE
            ipInput = EditText(context).apply {
                setText(initialIp)
                hint = "IP address, e.g. 192.168.1.100"
                setHintTextColor(MUTED)
                setTextColor(TEXT)
                textSize = 14f
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                setSingleLine(true)
                minimumHeight = dp(48f)
                setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
                background = focusBackground(SURFACE)
                setOnEditorActionListener { _, action, _ ->
                    if (action == EditorInfo.IME_ACTION_GO) {
                        connectManual()
                        true
                    } else {
                        false
                    }
                }
            }
            addSpaced(ipInput)
            addSpaced(button("Connect") { connectManual() })
            addSpaced(button("Connect via ADB tunnel") {
                onConnectHost("127.0.0.1", Protocol.INPUT_PORT, "USB")
            })
        }
        val manualButton = button("Manual IP  ▾") {}.apply {
            if (Build.VERSION.SDK_INT >= 30) stateDescription = "Collapsed"
        }
        manualButton.setOnClickListener {
            val expanded = fields.visibility != View.VISIBLE
            fields.visibility = if (expanded) View.VISIBLE else View.GONE
            manualButton.text = if (expanded) "Manual IP  ▴" else "Manual IP  ▾"
            if (Build.VERSION.SDK_INT >= 30) {
                manualButton.stateDescription = if (expanded) "Expanded" else "Collapsed"
            }
        }
        addView(manualButton)
        addView(fields)
    }

    private fun connectManual() {
        val raw = ipInput.text.toString().trim()
        val host = raw.substringBefore(':').trim()
        val port = if (':' in raw) raw.substringAfter(':').trim().toIntOrNull() else Protocol.INPUT_PORT
        if (host.isEmpty() || port == null || port !in 1..65535) {
            ipInput.error = "Enter an IP address with an optional port."
            return
        }
        onConnectHost(host, port, null)
        context.getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(ipInput.windowToken, 0)
        ipInput.clearFocus()
    }

    private fun stickFeelSelector(): RadioGroup = RadioGroup(context).apply {
        orientation = LinearLayout.HORIZONTAL
        val presetsById = StickFeel.entries.associateBy { View.generateViewId() }
        for ((viewId, preset) in presetsById) {
            addView(RadioButton(context).apply {
                id = viewId
                text = preset.label
                setTextColor(TEXT)
                textSize = 13f
                buttonTintList = controlTint()
                minimumHeight = dp(48f)
            }, RadioGroup.LayoutParams(0, WRAP_CONTENT, 1f))
            if (preset == initialStickFeel) check(viewId)
        }
        setOnCheckedChangeListener { _, id -> presetsById[id]?.let(onStickFeelChanged) }
    }

    private fun toggle(title: String, initial: Boolean, action: (Boolean) -> Unit): Switch =
        Switch(context).apply {
            text = title
            textSize = 14f
            setTextColor(TEXT)
            thumbTintList = controlTint()
            minimumHeight = dp(48f)
            isChecked = initial
            setOnCheckedChangeListener { _, checked -> action(checked) }
        }

    private fun openUsbSettings() {
        openSettings(
            Intent("android.settings.TETHER_SETTINGS"),
            Intent().setClassName("com.android.settings", "com.android.settings.Settings\$TetherSettingsActivity"),
            Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
        )
    }

    private fun openSettings(vararg shortcuts: Intent) {
        for (intent in shortcuts.asList() + Intent(Settings.ACTION_SETTINGS)) {
            try {
                context.startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
                // Some devices hide this settings screen.
            } catch (_: SecurityException) {
                // Some manufacturers restrict access to their settings components.
            }
        }
        Toast.makeText(context, "Couldn't open Settings.", Toast.LENGTH_SHORT).show()
    }

    private fun button(
        title: String,
        primary: Boolean = false,
        textColor: Int = TEXT,
        action: () -> Unit,
    ): Button = Button(context).apply {
        text = title
        isAllCaps = false
        textSize = if (primary) 16f else 14f
        setTextColor(if (primary) OBSIDIAN else textColor)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        minimumHeight = dp(if (primary) 60f else 48f)
        setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
        backgroundTintList = null
        val fill = if (primary) EMERALD else SURFACE
        background = RippleDrawable(
            ColorStateList.valueOf(if (primary) 0x260A0A0C else 0x2922E58A),
            focusBackground(fill),
            null,
        )
        if (primary) {
            elevation = dp(4f).toFloat()
            if (Build.VERSION.SDK_INT >= 28) {
                outlineAmbientShadowColor = EMERALD
                outlineSpotShadowColor = EMERALD
            }
        }
        setOnClickListener { action() }
    }

    private fun focusBackground(fill: Int): StateListDrawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), rounded(fill, 10f, if (fill == EMERALD) TEXT else EMERALD))
        addState(intArrayOf(), rounded(fill, 10f, if (fill == EMERALD) EMERALD else BORDER))
    }

    private fun controlTint(): ColorStateList = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
        intArrayOf(EMERALD, MUTED),
    )

    private fun column(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }

    private fun heading(title: String, size: Float = 16f): TextView = label(title, size, TEXT).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    private fun label(copy: String, size: Float, color: Int): TextView = TextView(context).apply {
        text = copy
        textSize = size
        setTextColor(color)
    }

    private fun LinearLayout.addSpaced(view: View, top: Int = 8) {
        addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(top.toFloat())
        })
    }

    private fun rounded(fill: Int, radius: Float, stroke: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radius).toFloat()
            setStroke(dp(1f), stroke)
        }

    private fun dp(value: Float): Int =
        (value * context.resources.displayMetrics.density).roundToInt()
}
