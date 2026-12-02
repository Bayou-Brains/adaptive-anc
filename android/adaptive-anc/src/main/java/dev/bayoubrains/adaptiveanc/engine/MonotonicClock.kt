/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.engine

/** Monotonic time source. Engine tests use [ManualMonotonicClock]; the phone uses [SystemMonotonicClock]. */
interface MonotonicClock {
    fun nowMs(): Long
}

class SystemMonotonicClock : MonotonicClock {
    override fun nowMs(): Long = android.os.SystemClock.elapsedRealtime()
}

class ManualMonotonicClock(startMs: Long = 0L) : MonotonicClock {
    var now: Long = startMs
    override fun nowMs(): Long = now
    fun advance(ms: Long) {
        now += ms
    }
}
