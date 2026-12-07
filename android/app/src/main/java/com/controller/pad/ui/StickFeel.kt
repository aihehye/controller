package com.controller.pad.ui

import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt

enum class StickFeel(
    val key: String,
    val label: String,
    val curveExponent: Float,
    val deadzone: Float,
    val throwMultiplier: Float,
) {
    PRECISION(
        key = "precision",
        label = "Precision",
        curveExponent = 2.4f,
        deadzone = 0.10f,
        throwMultiplier = 1.15f,
    ),
    SMOOTH(
        key = "smooth",
        label = "Smooth",
        curveExponent = 1.9f,
        deadzone = 0.08f,
        throwMultiplier = 1.0f,
    ),
    LINEAR(
        key = "linear",
        label = "Linear",
        curveExponent = 1.0f,
        deadzone = 0.06f,
        throwMultiplier = 0.9f,
    );

    companion object {
        val DEFAULT = SMOOTH

        fun fromKey(key: String?): StickFeel {
            return entries.firstOrNull { it.key == key } ?: DEFAULT
        }
    }
}

object StickResponse {
    const val AXIS_MAX = 32767
    const val AXIS_MIN = -32768

    /**
     * Maps a raw radial magnitude [0..∞) through radial deadzone remapping
     * and the preset's exponential response curve, returning [0..1].
     */
    fun mapMagnitude(rawMagnitude: Float, preset: StickFeel): Float {
        if (rawMagnitude <= preset.deadzone) return 0f
        val clamped = rawMagnitude.coerceAtMost(1f)
        val remapped = (clamped - preset.deadzone) / (1f - preset.deadzone)
        return remapped.pow(preset.curveExponent).coerceIn(0f, 1f)
    }

    /**
     * Maps stick displacement (dx, dy) in pixels (where +dx = right, +dy = up)
     * into signed 16-bit controller axis values written to [out] at [offset] (X)
     * and [offset + 1] (Y). Zero allocations on the hot path.
     */
    fun mapAxes(
        dx: Float,
        dy: Float,
        maxRadius: Float,
        preset: StickFeel,
        out: IntArray,
        offset: Int = 0,
    ) {
        if (maxRadius <= 0f) {
            out[offset] = 0
            out[offset + 1] = 0
            return
        }
        val nx = dx / maxRadius
        val ny = dy / maxRadius
        val mag = hypot(nx, ny)
        val curved = mapMagnitude(mag, preset)
        if (curved <= 0f || mag <= 0f) {
            out[offset] = 0
            out[offset + 1] = 0
            return
        }
        val ux = nx / mag
        val uy = ny / mag
        out[offset] = (ux * curved * AXIS_MAX.toFloat()).roundToInt().coerceIn(AXIS_MIN, AXIS_MAX)
        out[offset + 1] = (uy * curved * AXIS_MAX.toFloat()).roundToInt().coerceIn(AXIS_MIN, AXIS_MAX)
    }
}
