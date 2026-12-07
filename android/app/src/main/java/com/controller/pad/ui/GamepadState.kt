package com.controller.pad.ui

import java.util.concurrent.atomic.AtomicInteger

/**
 * Lock-free seqlock-backed gamepad state shared between the UI touch thread
 * (single writer) and the dedicated UDP sender thread (single reader).
 * Zero allocations on the hot path.
 */
class GamepadState {
    private val seq = AtomicInteger(0)

    @Volatile private var _buttons: Int = 0
    @Volatile private var _lt: Int = 0
    @Volatile private var _rt: Int = 0
    @Volatile private var _lx: Int = 0
    @Volatile private var _ly: Int = 0
    @Volatile private var _rx: Int = 0
    @Volatile private var _ry: Int = 0

    data class Snapshot(
        var buttons: Int = 0,
        var lt: Int = 0,
        var rt: Int = 0,
        var lx: Int = 0,
        var ly: Int = 0,
        var rx: Int = 0,
        var ry: Int = 0,
    )

    fun write(
        buttons: Int,
        lt: Int,
        rt: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
    ) {
        val s = seq.get()
        seq.lazySet(s + 1) // odd = write in progress
        _buttons = buttons
        _lt = lt
        _rt = rt
        _lx = lx
        _ly = ly
        _rx = rx
        _ry = ry
        seq.set(s + 2) // even = write complete + memory barrier
    }

    fun readInto(out: Snapshot) {
        while (true) {
            val s1 = seq.get()
            if ((s1 and 1) != 0) continue
            val b = _buttons
            val lt = _lt
            val rt = _rt
            val lx = _lx
            val ly = _ly
            val rx = _rx
            val ry = _ry
            val s2 = seq.get()
            if (s1 == s2) {
                out.buttons = b
                out.lt = lt
                out.rt = rt
                out.lx = lx
                out.ly = ly
                out.rx = rx
                out.ry = ry
                return
            }
        }
    }
}
