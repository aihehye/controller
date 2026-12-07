package com.controller.pad.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.controller.pad.net.ConnectionSnapshot
import com.controller.pad.net.DiscoveredHost
import com.controller.pad.net.LinkStatus
import com.controller.pad.net.Protocol

class ConnectionSheet(
    context: Context,
    private val initialIp: String,
    private val initialAutoReconnect: Boolean,
    private val initialHaptics: Boolean,
    private val initialShowDpad: Boolean,
    private val initialStickFeel: StickFeel,
    private val onConnectHost: (ip: String, port: Int, name: String?) -> Unit,
    private val onDisconnect: () -> Unit,
    private val onRescan: () -> Unit,
    private val onAutoReconnectChanged: (Boolean) -> Unit,
    private val onHapticsChanged: (Boolean) -> Unit,
    private val onShowDpadChanged: (Boolean) -> Unit,
    private val onStickFeelChanged: (StickFeel) -> Unit,
) : Dialog(context) {

    private lateinit var statusLine: TextView
    private lateinit var hostsContainer: LinearLayout
    private lateinit var ipInput: EditText
    private lateinit var disconnectBtn: Button

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()
    private fun dpf(v: Float): Float = v * density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = GradientDrawable().apply {
                setColor(0xFF121216.toInt())
                cornerRadius = dpf(16f)
                setStroke(dp(1), 0xFF282834.toInt())
            }
        }

        // Top bar
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val title = TextView(context).apply {
            text = "Controller Link"
            textSize = 17f
            setTextColor(0xFFF3F4F8.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        statusLine = TextView(context).apply {
            text = "Not connected"
            textSize = 12f
            setTextColor(0xFF7B7F8E.toInt())
        }
        titleCol.addView(title)
        titleCol.addView(statusLine)

        val rescanBtn = makePillButton("Scan", 0xFF1E1F28.toInt(), 0xFFD0D4E0.toInt()) {
            onRescan()
        }
        val closeBtn = makePillButton("Done", 0xFF1E1F28.toInt(), 0xFFD0D4E0.toInt()) {
            dismiss()
        }.apply {
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            lp.marginStart = dp(8)
            layoutParams = lp
        }

        header.addView(titleCol)
        header.addView(rescanBtn)
        header.addView(closeBtn)
        root.addView(header)

        // Scrollable body
        val scroll = ScrollView(context).apply {
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            lp.topMargin = dp(12)
            layoutParams = lp
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Quick 1-tap USB option
        val usbBtn = makeActionRow("USB (127.0.0.1)", "ADB reverse / wired tunnel") {
            onConnectHost("127.0.0.1", Protocol.INPUT_PORT, "USB")
            dismiss()
        }
        body.addView(usbBtn)

        // Discovered LAN hosts section
        val lanLabel = TextView(context).apply {
            text = "DISCOVERED PCS (UDP 29871)"
            textSize = 10.5f
            letterSpacing = 0.08f
            setTextColor(0xFF6B6F7E.toInt())
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            lp.topMargin = dp(14)
            lp.bottomMargin = dp(6)
            layoutParams = lp
        }
        body.addView(lanLabel)

        hostsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        body.addView(hostsContainer)

        // Manual IP entry
        val manualLabel = TextView(context).apply {
            text = "MANUAL IP"
            textSize = 10.5f
            letterSpacing = 0.08f
            setTextColor(0xFF6B6F7E.toInt())
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            lp.topMargin = dp(14)
            lp.bottomMargin = dp(6)
            layoutParams = lp
        }
        body.addView(manualLabel)

        val manualRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        ipInput = EditText(context).apply {
            setText(initialIp)
            hint = "192.168.1.100"
            setHintTextColor(0xFF4F5360.toInt())
            setTextColor(0xFFF3F4F8.toInt())
            textSize = 14f
            typeface = Typeface.MONOSPACE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setSingleLine(true)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(0xFF0B0B0E.toInt())
                cornerRadius = dpf(10f)
                setStroke(dp(1), 0xFF282834.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val connectBtn = makePillButton("Connect", 0xFF22E58A.toInt(), 0xFF06160E.toInt()) {
            connectManual()
        }.apply {
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            lp.marginStart = dp(8)
            layoutParams = lp
        }
        ipInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                connectManual()
                true
            } else {
                false
            }
        }
        manualRow.addView(ipInput)
        manualRow.addView(connectBtn)
        body.addView(manualRow)

        // Stick feel 1-tap segmented preset selector
        body.addView(makeStickFeelRow(initialStickFeel, onStickFeelChanged).apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(14)
        })

        // Preferences toggles
        body.addView(makeSwitchRow("Auto-reconnect last host", initialAutoReconnect, onAutoReconnectChanged).apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(10)
        })
        body.addView(makeSwitchRow("Micro-haptics on button press", initialHaptics, onHapticsChanged))
        body.addView(makeSwitchRow("Show D-pad", initialShowDpad, onShowDpadChanged))

        // Disconnect action
        disconnectBtn = makePillButton("Disconnect", 0xFF2B1418.toInt(), 0xFFFCA5A5.toInt()) {
            onDisconnect()
        }.apply {
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            lp.topMargin = dp(14)
            layoutParams = lp
        }
        body.addView(disconnectBtn)

        scroll.addView(body)
        root.addView(scroll)

        setContentView(root)
        window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            val widthPx = (context.resources.displayMetrics.widthPixels * 0.62f).toInt()
                .coerceAtLeast(dp(360))
                .coerceAtMost(dp(520))
            setLayout(widthPx, WindowManager.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun connectManual() {
        val raw = ipInput.text.toString().trim()
        if (raw.isEmpty()) return
        val parts = raw.split(":")
        val ip = parts[0].trim()
        val port = parts.getOrNull(1)?.toIntOrNull() ?: Protocol.INPUT_PORT
        if (ip.isNotEmpty()) {
            onConnectHost(ip, port, null)
            dismiss()
        }
    }

    fun updateStatus(snapshot: ConnectionSnapshot) {
        if (!::statusLine.isInitialized) return
        when (snapshot.status) {
            LinkStatus.CONNECTED -> {
                val rtt = snapshot.rttMs?.let { String.format("%.1f ms", it) } ?: "live"
                statusLine.text = "Connected to ${snapshot.hostName ?: snapshot.hostIp} ($rtt)"
                statusLine.setTextColor(0xFF22E58A.toInt())
                disconnectBtn.visibility = View.VISIBLE
            }
            LinkStatus.CONNECTING -> {
                statusLine.text = "Connecting to ${snapshot.hostIp}:${snapshot.hostPort}..."
                statusLine.setTextColor(0xFFF59E0B.toInt())
                disconnectBtn.visibility = View.VISIBLE
            }
            LinkStatus.DISCONNECTED -> {
                statusLine.text = "Disconnected"
                statusLine.setTextColor(0xFF7B7F8E.toInt())
                disconnectBtn.visibility = View.GONE
            }
        }
    }

    fun updateHosts(hosts: List<DiscoveredHost>) {
        if (!::hostsContainer.isInitialized) return
        hostsContainer.removeAllViews()
        if (hosts.isEmpty()) {
            val empty = TextView(context).apply {
                text = "Scanning LAN... Run the Windows host to auto-appear."
                textSize = 12f
                setTextColor(0xFF6B6F7E.toInt())
                setPadding(dp(4), dp(6), dp(4), dp(6))
            }
            hostsContainer.addView(empty)
            return
        }
        for (host in hosts) {
            val row = makeActionRow(host.name, "${host.ip}:${host.port}") {
                onConnectHost(host.ip, host.port, host.name)
                dismiss()
            }
            hostsContainer.addView(row)
        }
    }

    private fun makeActionRow(title: String, subtitle: String, onClick: () -> Unit): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(0xFF181920.toInt())
                cornerRadius = dpf(10f)
                setStroke(dp(1), 0xFF262733.toInt())
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            lp.bottomMargin = dp(6)
            layoutParams = lp
            setOnClickListener { onClick() }
        }

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(context).apply {
            text = title
            textSize = 14f
            setTextColor(0xFFF3F4F8.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        textCol.addView(TextView(context).apply {
            text = subtitle
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(0xFF7B7F8E.toInt())
        })

        val badge = TextView(context).apply {
            text = "TAP"
            textSize = 10.5f
            setTextColor(0xFF22E58A.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

        row.addView(textCol)
        row.addView(badge)
        return row
    }

    private fun makePillButton(
        label: String,
        bgColor: Int,
        fgColor: Int,
        onClick: () -> Unit,
    ): Button {
        return Button(context).apply {
            text = label
            isAllCaps = false
            textSize = 12.5f
            setTextColor(fgColor)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = dpf(10f)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeStickFeelRow(
        initial: StickFeel,
        onSelect: (StickFeel) -> Unit,
    ): View {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        val label = TextView(context).apply {
            text = "STICK FEEL"
            textSize = 10.5f
            letterSpacing = 0.08f
            setTextColor(0xFF6B6F7E.toInt())
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            lp.bottomMargin = dp(6)
            layoutParams = lp
        }
        container.addView(label)

        val track = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = GradientDrawable().apply {
                setColor(0xFF0B0B0E.toInt())
                cornerRadius = dpf(10f)
                setStroke(dp(1), 0xFF282834.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        var selected = initial
        val presets = StickFeel.entries
        val buttons = ArrayList<TextView>(presets.size)

        fun renderSelection() {
            for (i in presets.indices) {
                val isSelected = presets[i] == selected
                val btn = buttons[i]
                btn.setTextColor(if (isSelected) 0xFF22E58A.toInt() else 0xFF7B7F8E.toInt())
                btn.background = if (isSelected) {
                    GradientDrawable().apply {
                        setColor(0xFF1D2228.toInt())
                        cornerRadius = dpf(7f)
                        setStroke(dp(1), 0x5522E58A)
                    }
                } else {
                    null
                }
            }
        }

        for (preset in presets) {
            val btn = TextView(context).apply {
                text = preset.label
                textSize = 12.5f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    if (selected != preset) {
                        selected = preset
                        renderSelection()
                        onSelect(preset)
                    }
                }
            }
            buttons.add(btn)
            track.addView(btn)
        }

        renderSelection()
        container.addView(track)
        return container
    }

    private fun makeSwitchRow(
        label: String,
        initial: Boolean,
        onToggle: (Boolean) -> Unit,
    ): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(6), dp(2), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        val tv = TextView(context).apply {
            text = label
            textSize = 13f
            setTextColor(0xFFD5D8E2.toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sw = Switch(context).apply {
            isChecked = initial
            setOnCheckedChangeListener { _, checked -> onToggle(checked) }
        }
        row.addView(tv)
        row.addView(sw)
        return row
    }
}
