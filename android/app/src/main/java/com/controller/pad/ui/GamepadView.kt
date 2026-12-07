package com.controller.pad.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import com.controller.pad.haptics.HapticsEngine
import com.controller.pad.net.ConnectionSnapshot
import com.controller.pad.net.LinkStatus
import com.controller.pad.net.Protocol
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

class GamepadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    companion object {
        private const val BASE_STICK_RADIUS_DP = 65f
        private const val MAX_POINTERS = 16

        private const val ROLE_NONE = 0
        private const val ROLE_STATUS = 1
        private const val ROLE_LT = 2
        private const val ROLE_LB = 3
        private const val ROLE_RT = 4
        private const val ROLE_RB = 5
        private const val ROLE_BACK = 6
        private const val ROLE_GUIDE = 7
        private const val ROLE_START = 8
        private const val ROLE_L3 = 9
        private const val ROLE_R3 = 10
        private const val ROLE_DPAD = 11
        private const val ROLE_ABXY = 12
        private const val ROLE_LEFT_STICK = 13
        private const val ROLE_RIGHT_STICK = 14

        // Matte-dark palette
        private const val COL_BG = 0xFF0A0A0C.toInt()
        private const val COL_SURFACE = 0xFF131318.toInt()
        private const val COL_SURFACE_PRESSED = 0xFF23242E.toInt()
        private const val COL_BORDER = 0xFF25252F.toInt()
        private const val COL_BORDER_ACTIVE = 0xFF4B4E63.toInt()
        private const val COL_TEXT_MUTED = 0xFF7B7F8E.toInt()
        private const val COL_TEXT_BRIGHT = 0xFFF3F4F8.toInt()
        private const val COL_GREEN = 0xFF22E58A.toInt()
        private const val COL_AMBER = 0xFFF59E0B.toInt()
        private const val COL_GRAY_DOT = 0xFF565966.toInt()

        private const val COL_A = 0xFF22E58A.toInt()
        private const val COL_B = 0xFFEF4444.toInt()
        private const val COL_X = 0xFF3B82F6.toInt()
        private const val COL_Y = 0xFFF59E0B.toInt()
    }

    var gamepadState: GamepadState? = null
    var haptics: HapticsEngine? = null
    var onInputChanged: (() -> Unit)? = null
    var onStatusPillTapped: (() -> Unit)? = null

    var showDpad: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    var stickFeel: StickFeel = StickFeel.DEFAULT
        set(value) {
            if (field != value) {
                field = value
                if (width > 0 && height > 0) {
                    layoutControls(width.toFloat(), height.toFloat())
                }
                recomputeState(triggerHaptics = false)
                invalidate()
            }
        }

    var discoveredHostCount: Int = 0
        set(value) {
            if (field != value) {
                field = value
                postInvalidateOnAnimation()
            }
        }

    fun resetInputs() {
        for (i in 0 until MAX_POINTERS) {
            pointerIds[i] = -1
            pointerRoles[i] = ROLE_NONE
        }
        leftStickPointerId = -1
        rightStickPointerId = -1
        recomputeState(triggerHaptics = false)
        invalidate()
    }

    private var connectionSnapshot = ConnectionSnapshot(
        status = LinkStatus.DISCONNECTED,
        hostName = null,
        hostIp = null,
        hostPort = Protocol.INPUT_PORT,
        rttMs = null,
    )

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    // Safe area insets
    private var insetLeft = 0f
    private var insetTop = 0f
    private var insetRight = 0f
    private var insetBottom = 0f

    // Layout rects & anchors
    private val rectLT = RectF()
    private val rectLB = RectF()
    private val rectRT = RectF()
    private val rectRB = RectF()
    private val rectStatus = RectF()
    private val rectBack = RectF()
    private val rectGuide = RectF()
    private val rectStart = RectF()
    private val rectL3 = RectF()
    private val rectR3 = RectF()

    private var dpadCx = 0f
    private var dpadCy = 0f
    private var dpadRadius = 0f
    private val dpadPath = Path()

    private var abxyCx = 0f
    private var abxyCy = 0f
    private var abxySpread = 0f
    private var abxyBtnRadius = 0f
    private var abxyZoneRadius = 0f
    private val btnAX = FloatArray(4) // 0=A, 1=B, 2=X, 3=Y
    private val btnAY = FloatArray(4)

    private var leftStickIdleX = 0f
    private var leftStickIdleY = 0f
    private var rightStickIdleX = 0f
    private var rightStickIdleY = 0f
    private var stickMaxRadius = 0f
    private var stickKnobRadius = 0f
    private val rightStickZone = RectF()

    // Active pointer tracking (zero-alloc)
    private val pointerIds = IntArray(MAX_POINTERS) { -1 }
    private val pointerRoles = IntArray(MAX_POINTERS) { ROLE_NONE }
    private val pointerX = FloatArray(MAX_POINTERS)
    private val pointerY = FloatArray(MAX_POINTERS)

    // Floating stick live state
    private var leftStickPointerId = -1
    private var leftOriginX = 0f
    private var leftOriginY = 0f
    private var leftKnobX = 0f
    private var leftKnobY = 0f

    private var rightStickPointerId = -1
    private var rightOriginX = 0f
    private var rightOriginY = 0f
    private var rightKnobX = 0f
    private var rightKnobY = 0f
    private val stickAxisScratch = IntArray(2)

    // Current packed state for rendering & diffing
    private var activeButtons = 0
    private var activeLt = 0
    private var activeRt = 0
    private var activeLx = 0
    private var activeLy = 0
    private var activeRx = 0
    private var activeRy = 0
    private var statusPressed = false

    // Paints (reused, anti-aliased)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val monoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        typeface = Typeface.MONOSPACE
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(COL_BG)
    }

    fun updateConnection(snapshot: ConnectionSnapshot) {
        connectionSnapshot = snapshot
        postInvalidateOnAnimation()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bars = insets.getInsetsIgnoringVisibility(
                WindowInsets.Type.displayCutout() or WindowInsets.Type.systemBars(),
            )
            insetLeft = bars.left.toFloat()
            insetTop = bars.top.toFloat()
            insetRight = bars.right.toFloat()
            insetBottom = bars.bottom.toFloat()
        } else {
            @Suppress("DEPRECATION")
            val cutout = insets.displayCutout
            insetLeft = (cutout?.safeInsetLeft ?: 0).toFloat()
            insetTop = (cutout?.safeInsetTop ?: 0).toFloat()
            insetRight = (cutout?.safeInsetRight ?: 0).toFloat()
            insetBottom = (cutout?.safeInsetBottom ?: 0).toFloat()
        }
        if (width > 0 && height > 0) {
            layoutControls(width.toFloat(), height.toFloat())
        }
        return super.onApplyWindowInsets(insets)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutControls(w.toFloat(), h.toFloat())
    }

    private fun layoutControls(w: Float, h: Float) {
        val padL = maxOf(dp(18f), insetLeft + dp(10f))
        val padR = maxOf(dp(18f), insetRight + dp(10f))
        val padT = maxOf(dp(14f), insetTop + dp(8f))
        val padB = maxOf(dp(14f), insetBottom + dp(8f))

        val usableW = w - padL - padR
        val usableH = h - padT - padB
        val scale = min(usableW / dp(780f), usableH / dp(360f)).coerceIn(0.78f, 1.28f)

        val trigW = dp(86f) * scale
        val trigH = dp(44f) * scale
        val trigGap = dp(10f) * scale

        // Top-left LT / LB
        rectLT.set(padL, padT, padL + trigW, padT + trigH)
        rectLB.set(rectLT.right + trigGap, padT, rectLT.right + trigGap + trigW, padT + trigH)

        // Top-right RB / RT
        rectRT.set(w - padR - trigW, padT, w - padR, padT + trigH)
        rectRB.set(rectRT.left - trigGap - trigW, padT, rectRT.left - trigGap, padT + trigH)

        // Top-center status pill + Back / Guide / Start
        val cx = w * 0.5f
        val statusW = dp(156f) * scale
        val statusH = dp(34f) * scale
        rectStatus.set(cx - statusW * 0.5f, padT, cx + statusW * 0.5f, padT + statusH)

        val menuW = dp(52f) * scale
        val menuH = dp(30f) * scale
        val menuGap = dp(10f) * scale
        val menuCy = rectStatus.centerY()
        rectBack.set(
            rectStatus.left - menuGap - menuW,
            menuCy - menuH * 0.5f,
            rectStatus.left - menuGap,
            menuCy + menuH * 0.5f,
        )
        rectStart.set(
            rectStatus.right + menuGap,
            menuCy - menuH * 0.5f,
            rectStatus.right + menuGap + menuW,
            menuCy + menuH * 0.5f,
        )
        val guideW = dp(44f) * scale
        val guideH = dp(26f) * scale
        rectGuide.set(
            cx - guideW * 0.5f,
            rectStatus.bottom + dp(8f) * scale,
            cx + guideW * 0.5f,
            rectStatus.bottom + dp(8f) * scale + guideH,
        )

        // Left side: floating stick idle anchor (upper/outer-left) + D-pad (lower-inner-left)
        val bodyTop = padT + trigH + dp(10f) * scale
        val bodyBottom = h - padB
        val bodyH = (bodyBottom - bodyTop).coerceAtLeast(dp(80f))

        // Thumbstick sizing (~20% larger base throw, scaled by preset & clamped cleanly inside bounds)
        val maxAllowedStickRadius = min(bodyH * 0.45f, usableW * 0.16f).coerceAtLeast(dp(40f))
        stickMaxRadius = (dp(BASE_STICK_RADIUS_DP) * scale * stickFeel.throwMultiplier)
            .coerceAtMost(maxAllowedStickRadius)
        stickKnobRadius = dp(22f) * scale

        val stickMargin = dp(4f)
        leftStickIdleX = maxOf(padL + stickMaxRadius + stickMargin, padL + usableW * 0.14f)
        leftStickIdleY = (bodyTop + bodyH * 0.44f).coerceIn(
            bodyTop + stickMaxRadius + stickMargin,
            bodyBottom - stickMaxRadius - stickMargin,
        )

        dpadRadius = dp(54f) * scale
        dpadCx = padL + usableW * 0.31f
        dpadCy = bodyBottom - dpadRadius - dp(10f) * scale

        // L3 & R3 subtle pills near bottom-center
        val l3W = dp(42f) * scale
        val l3H = dp(28f) * scale
        rectL3.set(
            cx - dp(46f) * scale - l3W,
            bodyBottom - l3H - dp(6f) * scale,
            cx - dp(46f) * scale,
            bodyBottom - dp(6f) * scale,
        )
        rectR3.set(
            cx + dp(46f) * scale,
            bodyBottom - l3H - dp(6f) * scale,
            cx + dp(46f) * scale + l3W,
            bodyBottom - dp(6f) * scale,
        )

        // Right side: ABXY diamond (upper/outer-right) + floating right stick (lower-inner-right)
        abxySpread = dp(52f) * scale
        abxyBtnRadius = dp(24f) * scale
        abxyZoneRadius = abxySpread + dp(44f) * scale
        abxyCx = w - padR - usableW * 0.145f
        abxyCy = bodyTop + bodyH * 0.40f

        // 0=A (bottom), 1=B (right), 2=X (left), 3=Y (top)
        btnAX[0] = abxyCx; btnAY[0] = abxyCy + abxySpread
        btnAX[1] = abxyCx + abxySpread; btnAY[1] = abxyCy
        btnAX[2] = abxyCx - abxySpread; btnAY[2] = abxyCy
        btnAX[3] = abxyCx; btnAY[3] = abxyCy - abxySpread

        rightStickIdleX = minOf(w - padR - stickMaxRadius - stickMargin, w - padR - usableW * 0.31f)
        rightStickIdleY = (bodyBottom - stickMaxRadius - dp(10f) * scale).coerceIn(
            bodyTop + stickMaxRadius + stickMargin,
            bodyBottom - stickMaxRadius - stickMargin,
        )
        rightStickZone.set(
            cx,
            bodyTop,
            w,
            h,
        )

        buildDpadPath()
    }

    private fun buildDpadPath() {
        dpadPath.reset()
        val arm = dpadRadius * 0.35f
        val r = dpadRadius
        val c = dp(4f)
        // Crisp geometric cross outline
        dpadPath.moveTo(dpadCx - arm + c, dpadCy - r)
        dpadPath.lineTo(dpadCx + arm - c, dpadCy - r)
        dpadPath.quadTo(dpadCx + arm, dpadCy - r, dpadCx + arm, dpadCy - r + c)
        dpadPath.lineTo(dpadCx + arm, dpadCy - arm)
        dpadPath.lineTo(dpadCx + r - c, dpadCy - arm)
        dpadPath.quadTo(dpadCx + r, dpadCy - arm, dpadCx + r, dpadCy - arm + c)
        dpadPath.lineTo(dpadCx + r, dpadCy + arm - c)
        dpadPath.quadTo(dpadCx + r, dpadCy + arm, dpadCx + r - c, dpadCy + arm)
        dpadPath.lineTo(dpadCx + arm, dpadCy + arm)
        dpadPath.lineTo(dpadCx + arm, dpadCy + r - c)
        dpadPath.quadTo(dpadCx + arm, dpadCy + r, dpadCx + arm - c, dpadCy + r)
        dpadPath.lineTo(dpadCx - arm + c, dpadCy + r)
        dpadPath.quadTo(dpadCx - arm, dpadCy + r, dpadCx - arm, dpadCy + r - c)
        dpadPath.lineTo(dpadCx - arm, dpadCy + arm)
        dpadPath.lineTo(dpadCx - r + c, dpadCy + arm)
        dpadPath.quadTo(dpadCx - r, dpadCy + arm, dpadCx - r, dpadCy + arm - c)
        dpadPath.lineTo(dpadCx - r, dpadCy - arm + c)
        dpadPath.quadTo(dpadCx - r, dpadCy - arm, dpadCx - r + c, dpadCy - arm)
        dpadPath.lineTo(dpadCx - arm, dpadCy - arm)
        dpadPath.lineTo(dpadCx - arm, dpadCy - r + c)
        dpadPath.quadTo(dpadCx - arm, dpadCy - r, dpadCx - arm + c, dpadCy - r)
        dpadPath.close()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val actionMasked = event.actionMasked
        val actionIndex = event.actionIndex

        if (actionMasked == MotionEvent.ACTION_DOWN || actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            requestUnbufferedDispatch(event)
            val id = event.getPointerId(actionIndex)
            val x = event.getX(actionIndex)
            val y = event.getY(actionIndex)
            val role = assignRoleForPoint(x, y)
            registerPointer(id, role, x, y)

            if (role == ROLE_LEFT_STICK && leftStickPointerId == -1) {
                leftStickPointerId = id
                leftOriginX = x
                leftOriginY = y
                leftKnobX = x
                leftKnobY = y
            } else if (role == ROLE_RIGHT_STICK && rightStickPointerId == -1) {
                rightStickPointerId = id
                rightOriginX = x
                rightOriginY = y
                rightKnobX = x
                rightKnobY = y
            }
            recomputeState(triggerHaptics = true)
            invalidate()
            return true
        }

        if (actionMasked == MotionEvent.ACTION_MOVE) {
            val count = event.pointerCount
            for (i in 0 until count) {
                val id = event.getPointerId(i)
                val slot = findPointerSlot(id)
                if (slot >= 0) {
                    val x = event.getX(i)
                    val y = event.getY(i)
                    pointerX[slot] = x
                    pointerY[slot] = y
                    val role = pointerRoles[slot]
                    if (role == ROLE_LEFT_STICK && id == leftStickPointerId) {
                        updateKnobClamped(x, y, leftOriginX, leftOriginY, isLeft = true)
                    } else if (role == ROLE_RIGHT_STICK && id == rightStickPointerId) {
                        updateKnobClamped(x, y, rightOriginX, rightOriginY, isLeft = false)
                    }
                }
            }
            recomputeState(triggerHaptics = true)
            invalidate()
            return true
        }

        if (actionMasked == MotionEvent.ACTION_UP || actionMasked == MotionEvent.ACTION_POINTER_UP) {
            val id = event.getPointerId(actionIndex)
            val slot = findPointerSlot(id)
            if (slot >= 0) {
                val role = pointerRoles[slot]
                val upX = event.getX(actionIndex)
                val upY = event.getY(actionIndex)
                clearPointerSlot(slot)
                if (role == ROLE_STATUS && hitRect(rectStatus, upX, upY, dp(12f))) {
                    onStatusPillTapped?.invoke()
                }
                if (id == leftStickPointerId) {
                    leftStickPointerId = -1
                }
                if (id == rightStickPointerId) {
                    rightStickPointerId = -1
                }
            }
            recomputeState(triggerHaptics = false)
            invalidate()
            return true
        }

        if (actionMasked == MotionEvent.ACTION_CANCEL) {
            for (i in 0 until MAX_POINTERS) {
                pointerIds[i] = -1
                pointerRoles[i] = ROLE_NONE
            }
            leftStickPointerId = -1
            rightStickPointerId = -1
            recomputeState(triggerHaptics = false)
            invalidate()
            return true
        }

        return super.onTouchEvent(event)
    }

    private fun assignRoleForPoint(x: Float, y: Float): Int {
        val pad = dp(8f)
        if (hitRect(rectStatus, x, y, dp(6f))) return ROLE_STATUS
        if (hitRect(rectLT, x, y, pad)) return ROLE_LT
        if (hitRect(rectLB, x, y, pad)) return ROLE_LB
        if (hitRect(rectRT, x, y, pad)) return ROLE_RT
        if (hitRect(rectRB, x, y, pad)) return ROLE_RB
        if (hitRect(rectBack, x, y, pad)) return ROLE_BACK
        if (hitRect(rectGuide, x, y, pad)) return ROLE_GUIDE
        if (hitRect(rectStart, x, y, pad)) return ROLE_START
        if (hitRect(rectL3, x, y, pad)) return ROLE_L3
        if (hitRect(rectR3, x, y, pad)) return ROLE_R3

        if (showDpad && hypot(x - dpadCx, y - dpadCy) <= dpadRadius + dp(14f)) {
            return ROLE_DPAD
        }

        if (hypot(x - abxyCx, y - abxyCy) <= abxyZoneRadius) {
            return ROLE_ABXY
        }

        return if (x < width * 0.5f) {
            ROLE_LEFT_STICK
        } else {
            ROLE_RIGHT_STICK
        }
    }

    private fun hitRect(rect: RectF, x: Float, y: Float, slop: Float): Boolean {
        return x >= rect.left - slop &&
            x <= rect.right + slop &&
            y >= rect.top - slop &&
            y <= rect.bottom + slop
    }

    private fun registerPointer(id: Int, role: Int, x: Float, y: Float) {
        val existing = findPointerSlot(id)
        val slot = if (existing >= 0) existing else findFreeSlot()
        if (slot < 0) return
        pointerIds[slot] = id
        pointerRoles[slot] = role
        pointerX[slot] = x
        pointerY[slot] = y
    }

    private fun findPointerSlot(id: Int): Int {
        for (i in 0 until MAX_POINTERS) {
            if (pointerIds[i] == id) return i
        }
        return -1
    }

    private fun findFreeSlot(): Int {
        for (i in 0 until MAX_POINTERS) {
            if (pointerIds[i] == -1) return i
        }
        return -1
    }

    private fun clearPointerSlot(slot: Int) {
        pointerIds[slot] = -1
        pointerRoles[slot] = ROLE_NONE
    }

    private fun updateKnobClamped(x: Float, y: Float, originX: Float, originY: Float, isLeft: Boolean) {
        val dx = x - originX
        val dy = y - originY
        val dist = hypot(dx, dy)
        val clampedX: Float
        val clampedY: Float
        if (dist > stickMaxRadius && dist > 0.001f) {
            val scale = stickMaxRadius / dist
            clampedX = originX + dx * scale
            clampedY = originY + dy * scale
        } else {
            clampedX = x
            clampedY = y
        }
        if (isLeft) {
            leftKnobX = clampedX
            leftKnobY = clampedY
        } else {
            rightKnobX = clampedX
            rightKnobY = clampedY
        }
    }

    private fun recomputeState(triggerHaptics: Boolean) {
        var buttons = 0
        var lt = 0
        var rt = 0
        var nextStatusPressed = false

        for (i in 0 until MAX_POINTERS) {
            if (pointerIds[i] == -1) continue
            val px = pointerX[i]
            val py = pointerY[i]
            when (pointerRoles[i]) {
                ROLE_STATUS -> nextStatusPressed = true
                ROLE_LT -> lt = 255
                ROLE_LB -> buttons = buttons or Protocol.BTN_LB
                ROLE_RT -> rt = 255
                ROLE_RB -> buttons = buttons or Protocol.BTN_RB
                ROLE_BACK -> buttons = buttons or Protocol.BTN_BACK
                ROLE_GUIDE -> buttons = buttons or Protocol.BTN_GUIDE
                ROLE_START -> buttons = buttons or Protocol.BTN_START
                ROLE_L3 -> buttons = buttons or Protocol.BTN_L3
                ROLE_R3 -> buttons = buttons or Protocol.BTN_R3
                ROLE_DPAD -> buttons = buttons or computeDpadMask(px, py)
                ROLE_ABXY -> buttons = buttons or computeAbxyMask(px, py)
            }
        }

        // Thumbsticks (radial deadzone + smooth exponential curve, +up / -down)
        var lx = 0
        var ly = 0
        if (leftStickPointerId != -1) {
            StickResponse.mapAxes(
                dx = leftKnobX - leftOriginX,
                dy = leftOriginY - leftKnobY,
                maxRadius = stickMaxRadius,
                preset = stickFeel,
                out = stickAxisScratch,
            )
            lx = stickAxisScratch[0]
            ly = stickAxisScratch[1]
        }

        var rx = 0
        var ry = 0
        if (rightStickPointerId != -1) {
            StickResponse.mapAxes(
                dx = rightKnobX - rightOriginX,
                dy = rightOriginY - rightKnobY,
                maxRadius = stickMaxRadius,
                preset = stickFeel,
                out = stickAxisScratch,
            )
            rx = stickAxisScratch[0]
            ry = stickAxisScratch[1]
        }

        if (triggerHaptics) {
            val newlyPressed = buttons and activeButtons.inv()
            val triggerPressed = (lt > 0 && activeLt == 0) || (rt > 0 && activeRt == 0)
            if (newlyPressed != 0 || triggerPressed) {
                haptics?.tick()
            }
        }

        val changed = buttons != activeButtons ||
            lt != activeLt ||
            rt != activeRt ||
            lx != activeLx ||
            ly != activeLy ||
            rx != activeRx ||
            ry != activeRy

        activeButtons = buttons
        activeLt = lt
        activeRt = rt
        activeLx = lx
        activeLy = ly
        activeRx = rx
        activeRy = ry
        statusPressed = nextStatusPressed

        if (changed) {
            gamepadState?.write(buttons, lt, rt, lx, ly, rx, ry)
            onInputChanged?.invoke()
        }
    }

    private fun computeDpadMask(x: Float, y: Float): Int {
        val dx = x - dpadCx
        val dy = y - dpadCy
        if (hypot(dx, dy) < dpadRadius * 0.22f) return 0
        val deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
        return when {
            deg >= -22.5 && deg < 22.5 -> Protocol.BTN_DPAD_RIGHT
            deg >= 22.5 && deg < 67.5 -> Protocol.BTN_DPAD_DOWN or Protocol.BTN_DPAD_RIGHT
            deg >= 67.5 && deg < 112.5 -> Protocol.BTN_DPAD_DOWN
            deg >= 112.5 && deg < 157.5 -> Protocol.BTN_DPAD_DOWN or Protocol.BTN_DPAD_LEFT
            deg >= 157.5 || deg < -157.5 -> Protocol.BTN_DPAD_LEFT
            deg >= -157.5 && deg < -112.5 -> Protocol.BTN_DPAD_UP or Protocol.BTN_DPAD_LEFT
            deg >= -112.5 && deg < -67.5 -> Protocol.BTN_DPAD_UP
            else -> Protocol.BTN_DPAD_UP or Protocol.BTN_DPAD_RIGHT
        }
    }

    /**
     * Voronoi nearest-button selection inside the ABXY zone so thumb-rolling
     * smoothly switches from A -> B -> Y -> X without lifting.
     */
    private fun computeAbxyMask(x: Float, y: Float): Int {
        var bestIdx = 0
        var bestDistSq = Float.MAX_VALUE
        for (i in 0 until 4) {
            val dx = x - btnAX[i]
            val dy = y - btnAY[i]
            val d2 = dx * dx + dy * dy
            if (d2 < bestDistSq) {
                bestDistSq = d2
                bestIdx = i
            }
        }
        return when (bestIdx) {
            0 -> Protocol.BTN_A
            1 -> Protocol.BTN_B
            2 -> Protocol.BTN_X
            else -> Protocol.BTN_Y
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(COL_BG)

        drawPill(canvas, rectLT, "LT", activeLt > 0, accent = COL_TEXT_BRIGHT)
        drawPill(canvas, rectLB, "LB", (activeButtons and Protocol.BTN_LB) != 0, accent = COL_TEXT_BRIGHT)
        drawPill(canvas, rectRB, "RB", (activeButtons and Protocol.BTN_RB) != 0, accent = COL_TEXT_BRIGHT)
        drawPill(canvas, rectRT, "RT", activeRt > 0, accent = COL_TEXT_BRIGHT)

        drawPill(canvas, rectBack, "BACK", (activeButtons and Protocol.BTN_BACK) != 0, small = true, accent = COL_TEXT_BRIGHT)
        drawPill(canvas, rectStart, "START", (activeButtons and Protocol.BTN_START) != 0, small = true, accent = COL_TEXT_BRIGHT)
        drawPill(canvas, rectGuide, "X", (activeButtons and Protocol.BTN_GUIDE) != 0, small = true, accent = COL_GREEN)

        drawStatusPill(canvas)

        drawPill(canvas, rectL3, "L3", (activeButtons and Protocol.BTN_L3) != 0, small = true, accent = COL_TEXT_BRIGHT)
        drawPill(canvas, rectR3, "R3", (activeButtons and Protocol.BTN_R3) != 0, small = true, accent = COL_TEXT_BRIGHT)

        if (showDpad) {
            drawDpad(canvas)
        }

        drawThumbstick(
            canvas = canvas,
            active = leftStickPointerId != -1,
            originX = if (leftStickPointerId != -1) leftOriginX else leftStickIdleX,
            originY = if (leftStickPointerId != -1) leftOriginY else leftStickIdleY,
            knobX = if (leftStickPointerId != -1) leftKnobX else leftStickIdleX,
            knobY = if (leftStickPointerId != -1) leftKnobY else leftStickIdleY,
            label = "L",
        )

        drawThumbstick(
            canvas = canvas,
            active = rightStickPointerId != -1,
            originX = if (rightStickPointerId != -1) rightOriginX else rightStickIdleX,
            originY = if (rightStickPointerId != -1) rightOriginY else rightStickIdleY,
            knobX = if (rightStickPointerId != -1) rightKnobX else rightStickIdleX,
            knobY = if (rightStickPointerId != -1) rightKnobY else rightStickIdleY,
            label = "R",
        )

        drawAbxy(canvas)
    }

    private fun drawPill(
        canvas: Canvas,
        rect: RectF,
        label: String,
        pressed: Boolean,
        small: Boolean = false,
        accent: Int,
    ) {
        val radius = dp(if (small) 10f else 14f)
        fillPaint.color = if (pressed) COL_SURFACE_PRESSED else COL_SURFACE
        canvas.drawRoundRect(rect, radius, radius, fillPaint)

        strokePaint.strokeWidth = dp(if (pressed) 1.6f else 1f)
        strokePaint.color = if (pressed) accent else COL_BORDER
        canvas.drawRoundRect(rect, radius, radius, strokePaint)

        textPaint.textSize = dp(if (small) 10.5f else 13f)
        textPaint.color = if (pressed) COL_TEXT_BRIGHT else COL_TEXT_MUTED
        val baseline = rect.centerY() - (textPaint.descent() + textPaint.ascent()) * 0.5f
        canvas.drawText(label, rect.centerX(), baseline, textPaint)
    }

    private fun drawStatusPill(canvas: Canvas) {
        val radius = rectStatus.height() * 0.5f
        fillPaint.color = if (statusPressed) COL_SURFACE_PRESSED else COL_SURFACE
        canvas.drawRoundRect(rectStatus, radius, radius, fillPaint)

        val isHighLatency = connectionSnapshot.status == LinkStatus.CONNECTED &&
            (connectionSnapshot.rttMs ?: 0.0) > 12.0

        strokePaint.strokeWidth = dp(1f)
        strokePaint.color = when (connectionSnapshot.status) {
            LinkStatus.CONNECTED -> if (isHighLatency) 0x55F59E0B else 0x5522E58A
            LinkStatus.CONNECTING -> 0x55F59E0B
            LinkStatus.DISCONNECTED -> COL_BORDER
        }
        canvas.drawRoundRect(rectStatus, radius, radius, strokePaint)

        val dotRadius = dp(4f)
        val dotX = rectStatus.left + dp(16f)
        val dotY = rectStatus.centerY()
        fillPaint.color = when (connectionSnapshot.status) {
            LinkStatus.CONNECTED -> if (isHighLatency) COL_AMBER else COL_GREEN
            LinkStatus.CONNECTING -> COL_AMBER
            LinkStatus.DISCONNECTED -> COL_GRAY_DOT
        }
        canvas.drawCircle(dotX, dotY, dotRadius, fillPaint)

        val label = when (connectionSnapshot.status) {
            LinkStatus.CONNECTED -> {
                val rtt = connectionSnapshot.rttMs
                if (rtt != null) {
                    String.format(Locale.US, "%.1f ms", rtt)
                } else {
                    connectionSnapshot.hostName ?: "LIVE"
                }
            }
            LinkStatus.CONNECTING -> "CONNECTING"
            LinkStatus.DISCONNECTED -> if (discoveredHostCount > 0) {
                if (discoveredHostCount == 1) "1 PC READY" else "$discoveredHostCount PCS READY"
            } else {
                "TAP TO CONNECT"
            }
        }

        monoPaint.textSize = dp(11.5f)
        monoPaint.color = if (connectionSnapshot.status == LinkStatus.CONNECTED) COL_TEXT_BRIGHT else COL_TEXT_MUTED
        val textX = dotX + dp(10f)
        val baseline = rectStatus.centerY() - (monoPaint.descent() + monoPaint.ascent()) * 0.5f
        canvas.drawText(label, textX, baseline, monoPaint)
    }

    private fun drawDpad(canvas: Canvas) {
        fillPaint.color = COL_SURFACE
        canvas.drawPath(dpadPath, fillPaint)

        strokePaint.strokeWidth = dp(1f)
        strokePaint.color = COL_BORDER
        canvas.drawPath(dpadPath, strokePaint)

        // Highlight active cardinal arms
        val arm = dpadRadius * 0.34f
        val r = dpadRadius * 0.94f
        val pad = dp(3f)
        fillPaint.color = COL_TEXT_BRIGHT
        if ((activeButtons and Protocol.BTN_DPAD_UP) != 0) {
            canvas.drawRoundRect(dpadCx - arm + pad, dpadCy - r + pad, dpadCx + arm - pad, dpadCy - arm * 0.6f, dp(4f), dp(4f), fillPaint)
        }
        if ((activeButtons and Protocol.BTN_DPAD_DOWN) != 0) {
            canvas.drawRoundRect(dpadCx - arm + pad, dpadCy + arm * 0.6f, dpadCx + arm - pad, dpadCy + r - pad, dp(4f), dp(4f), fillPaint)
        }
        if ((activeButtons and Protocol.BTN_DPAD_LEFT) != 0) {
            canvas.drawRoundRect(dpadCx - r + pad, dpadCy - arm + pad, dpadCx - arm * 0.6f, dpadCy + arm - pad, dp(4f), dp(4f), fillPaint)
        }
        if ((activeButtons and Protocol.BTN_DPAD_RIGHT) != 0) {
            canvas.drawRoundRect(dpadCx + arm * 0.6f, dpadCy - arm + pad, dpadCx + r - pad, dpadCy + arm - pad, dp(4f), dp(4f), fillPaint)
        }
    }

    private fun drawThumbstick(
        canvas: Canvas,
        active: Boolean,
        originX: Float,
        originY: Float,
        knobX: Float,
        knobY: Float,
        label: String,
    ) {
        // Outer boundary ring
        fillPaint.color = if (active) 0xFF101116.toInt() else 0x0AFFFFFF
        canvas.drawCircle(originX, originY, stickMaxRadius, fillPaint)

        strokePaint.strokeWidth = dp(if (active) 1.5f else 1f)
        strokePaint.color = if (active) COL_BORDER_ACTIVE else 0xFF1B1B22.toInt()
        canvas.drawCircle(originX, originY, stickMaxRadius, strokePaint)

        // Subtle center crosshair dot
        fillPaint.color = if (active) 0xFF2D303C.toInt() else 0xFF1F2028.toInt()
        canvas.drawCircle(originX, originY, dp(3f), fillPaint)

        if (active) {
            // Subtle tether line from origin to thumb
            strokePaint.strokeWidth = dp(1.5f)
            strokePaint.color = 0x33FFFFFF
            canvas.drawLine(originX, originY, knobX, knobY, strokePaint)
        }

        // Thumb cap
        fillPaint.color = if (active) COL_SURFACE_PRESSED else 0xFF16161C.toInt()
        canvas.drawCircle(knobX, knobY, stickKnobRadius, fillPaint)

        strokePaint.strokeWidth = dp(if (active) 1.8f else 1f)
        strokePaint.color = if (active) COL_TEXT_BRIGHT else 0xFF2A2B36.toInt()
        canvas.drawCircle(knobX, knobY, stickKnobRadius, strokePaint)

        if (!active) {
            textPaint.textSize = dp(10f)
            textPaint.color = 0xFF444754.toInt()
            val baseline = knobY - (textPaint.descent() + textPaint.ascent()) * 0.5f
            canvas.drawText(label, knobX, baseline, textPaint)
        }
    }

    private fun drawAbxy(canvas: Canvas) {
        val labels = arrayOf("A", "B", "X", "Y")
        val masks = intArrayOf(Protocol.BTN_A, Protocol.BTN_B, Protocol.BTN_X, Protocol.BTN_Y)
        val accents = intArrayOf(COL_A, COL_B, COL_X, COL_Y)

        textPaint.textSize = dp(15f)
        for (i in 0 until 4) {
            val pressed = (activeButtons and masks[i]) != 0
            val cx = btnAX[i]
            val cy = btnAY[i]

            fillPaint.color = if (pressed) COL_SURFACE_PRESSED else COL_SURFACE
            canvas.drawCircle(cx, cy, abxyBtnRadius, fillPaint)

            strokePaint.strokeWidth = dp(if (pressed) 2f else 1.1f)
            strokePaint.color = if (pressed) accents[i] else COL_BORDER
            canvas.drawCircle(cx, cy, abxyBtnRadius, strokePaint)

            textPaint.color = if (pressed) accents[i] else COL_TEXT_BRIGHT
            val baseline = cy - (textPaint.descent() + textPaint.ascent()) * 0.5f
            canvas.drawText(labels[i], cx, baseline, textPaint)
        }
    }
}
