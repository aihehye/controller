package com.controller.pad.haptics

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

class HapticsEngine(context: Context) {
    private val vibrator: Vibrator? = run {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(VibratorManager::class.java)
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private val hasAmplitudeControl: Boolean = vibrator?.hasAmplitudeControl() == true
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "PadHaptics").apply { isDaemon = true }
    }

    private val tickEffect: VibrationEffect? = if (vibrator?.hasVibrator() == true) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
        } else {
            val amp = if (hasAmplitudeControl) 90 else VibrationEffect.DEFAULT_AMPLITUDE
            VibrationEffect.createOneShot(8L, amp)
        }
    } else {
        null
    }

    @Volatile
    var microHapticsEnabled: Boolean = true

    @Volatile
    var rumbleEnabled: Boolean = true

    private var lastRumbleAmp: Int = 0
    private var lastRumbleMs: Long = 0L

    fun tick() {
        if (!microHapticsEnabled) return
        val v = vibrator ?: return
        val effect = tickEffect ?: return
        if (!v.hasVibrator()) return
        // Avoid interrupting heavy active game rumble with a tiny click
        if (lastRumbleAmp > 40 && (System.currentTimeMillis() - lastRumbleMs) < 100L) return
        executor.execute {
            try {
                v.vibrate(effect)
            } catch (_: Exception) {
            }
        }
    }

    fun applyRumble(largeMotor: Int, smallMotor: Int) {
        if (!rumbleEnabled) return
        val v = vibrator ?: return
        if (!v.hasVibrator()) return

        val combined = max(
            largeMotor.coerceIn(0, 255),
            (smallMotor.coerceIn(0, 255) * 0.85f).roundToInt(),
        )
        val now = System.currentTimeMillis()

        if (combined == 0) {
            if (lastRumbleAmp != 0) {
                lastRumbleAmp = 0
                lastRumbleMs = now
                executor.execute {
                    try {
                        v.cancel()
                    } catch (_: Exception) {
                    }
                }
            }
            return
        }

        // Throttle redundant updates while sustaining smooth vibration
        if (abs(combined - lastRumbleAmp) < 10 && (now - lastRumbleMs) < 45L) {
            return
        }

        lastRumbleAmp = combined
        lastRumbleMs = now
        val amp = if (hasAmplitudeControl) combined.coerceIn(1, 255) else VibrationEffect.DEFAULT_AMPLITUDE
        val effect = VibrationEffect.createOneShot(120L, amp)

        executor.execute {
            try {
                v.vibrate(effect)
            } catch (_: Exception) {
            }
        }
    }

    fun stopAll() {
        lastRumbleAmp = 0
        executor.execute {
            try {
                vibrator?.cancel()
            } catch (_: Exception) {
            }
        }
    }

    fun shutdown() {
        stopAll()
        executor.shutdownNow()
    }
}
