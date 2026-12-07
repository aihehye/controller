package com.controller.pad.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

class StickFeelTest {

    @Test
    fun deadzone_returnsZeroForAllPresets() {
        val out = IntArray(2)
        val radius = 100f

        for (preset in StickFeel.entries) {
            assertEquals(0f, StickResponse.mapMagnitude(0f, preset), 1e-6f)
            assertEquals(0f, StickResponse.mapMagnitude(preset.deadzone * 0.5f, preset), 1e-6f)
            assertEquals(0f, StickResponse.mapMagnitude(preset.deadzone, preset), 1e-6f)

            StickResponse.mapAxes(radius * preset.deadzone * 0.9f, 0f, radius, preset, out)
            assertEquals(0, out[0])
            assertEquals(0, out[1])
        }
    }

    @Test
    fun midDeflection_isDampenedVsLinear() {
        val mid = 0.5f
        val linear = StickResponse.mapMagnitude(mid, StickFeel.LINEAR)
        val smooth = StickResponse.mapMagnitude(mid, StickFeel.SMOOTH)
        val precision = StickResponse.mapMagnitude(mid, StickFeel.PRECISION)

        assertTrue("Expected precision ($precision) < smooth ($smooth)", precision < smooth)
        assertTrue("Expected smooth ($smooth) < linear ($linear)", smooth < linear)

        val expectedSmooth = ((mid - StickFeel.SMOOTH.deadzone) / (1f - StickFeel.SMOOTH.deadzone))
            .pow(StickFeel.SMOOTH.curveExponent)
        assertEquals(expectedSmooth, smooth, 1e-5f)

        val outLinear = IntArray(2)
        val outSmooth = IntArray(2)
        val outPrecision = IntArray(2)
        StickResponse.mapAxes(50f, 0f, 100f, StickFeel.LINEAR, outLinear)
        StickResponse.mapAxes(50f, 0f, 100f, StickFeel.SMOOTH, outSmooth)
        StickResponse.mapAxes(50f, 0f, 100f, StickFeel.PRECISION, outPrecision)

        assertTrue(outPrecision[0] in 1 until outSmooth[0])
        assertTrue(outSmooth[0] < outLinear[0])
    }

    @Test
    fun fullDeflection_returnsMaxAxisAndClampsOvershoot() {
        val out = IntArray(2)
        val radius = 100f

        for (preset in StickFeel.entries) {
            assertEquals(1f, StickResponse.mapMagnitude(1f, preset), 1e-6f)
            assertEquals(1f, StickResponse.mapMagnitude(1.4f, preset), 1e-6f)

            StickResponse.mapAxes(radius, 0f, radius, preset, out)
            assertEquals(32767, out[0])
            assertEquals(0, out[1])

            StickResponse.mapAxes(-radius, 0f, radius, preset, out)
            assertEquals(-32767, out[0])
            assertEquals(0, out[1])

            StickResponse.mapAxes(0f, radius * 1.5f, radius, preset, out)
            assertEquals(0, out[0])
            assertEquals(32767, out[1])

            StickResponse.mapAxes(0f, -radius * 1.5f, radius, preset, out)
            assertEquals(0, out[0])
            assertEquals(-32767, out[1])
        }
    }

    @Test
    fun diagonalDeflection_preservesDirectionAngle() {
        val out = IntArray(2)
        val radius = 100f
        val angleRad = Math.toRadians(35.0)
        val mag = 0.65f
        val dx = (cos(angleRad) * radius * mag).toFloat()
        val dy = (sin(angleRad) * radius * mag).toFloat()

        for (preset in StickFeel.entries) {
            StickResponse.mapAxes(dx, dy, radius, preset, out)
            val actualAngle = atan2(out[1].toDouble(), out[0].toDouble())
            assertEquals(angleRad, actualAngle, 0.002)

            val expectedMag = StickResponse.mapMagnitude(mag, preset)
            val actualMag = hypot(out[0].toDouble(), out[1].toDouble()) / StickResponse.AXIS_MAX
            assertEquals(expectedMag.toDouble(), actualMag, 0.001)
        }
    }

    @Test
    fun fromKey_resolvesPresetsAndDefaultsToSmooth() {
        assertEquals(StickFeel.PRECISION, StickFeel.fromKey("precision"))
        assertEquals(StickFeel.SMOOTH, StickFeel.fromKey("smooth"))
        assertEquals(StickFeel.LINEAR, StickFeel.fromKey("linear"))
        assertEquals(StickFeel.SMOOTH, StickFeel.fromKey(null))
        assertEquals(StickFeel.SMOOTH, StickFeel.fromKey("unknown"))
    }
}
