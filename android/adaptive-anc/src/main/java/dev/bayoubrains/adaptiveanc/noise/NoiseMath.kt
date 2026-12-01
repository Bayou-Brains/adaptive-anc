/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.noise

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Levels are estimates. [calibrationOffsetDb] is added to the uncalibrated
 * dBFS-style level. It does not make the result a certified SPL.
 */
object NoiseMath {
    const val FULL_SCALE = 32768.0
    const val CLIP_THRESHOLD = 32760

    fun rms(samples: DoubleArray): Double {
        if (samples.isEmpty()) return 0.0
        var sum = 0.0
        for (sample in samples) sum += sample * sample
        return sqrt(sum / samples.size)
    }

    /** 20 log10(rms). Returns negative infinity for silence. */
    fun dbUncalibrated(rms: Double): Double {
        if (rms <= 0.0) return Double.NEGATIVE_INFINITY
        return 20.0 * log10(rms)
    }

    fun estimatedDba(rms: Double, calibrationOffsetDb: Double): Double =
        dbUncalibrated(rms) + calibrationOffsetDb

    /**
     * Offset that makes the app's current uncalibrated level match an external
     * SPL meter. Positive when the phone reads low.
     */
    fun calibrationOffset(meterDba: Double, measuredUncalibratedDba: Double): Double =
        meterDba - measuredUncalibratedDba

    fun applyOffset(uncalibratedDba: Double, offsetDb: Double): Double = uncalibratedDba + offsetDb

    /** Energy-average of levels, the discrete form of Leq. */
    fun leq(levelsDba: DoubleArray): Double {
        if (levelsDba.isEmpty()) return Double.NEGATIVE_INFINITY
        var energy = 0.0
        for (level in levelsDba) {
            energy += Math.pow(10.0, level / 10.0)
        }
        return 10.0 * log10(energy / levelsDba.size)
    }

    fun shortToUnit(sample: Short): Double = sample.toDouble() / FULL_SCALE

    fun isClipped(sample: Short): Boolean = kotlin.math.abs(sample.toInt()) >= CLIP_THRESHOLD
}

class RollingLevel(
    sampleRate: Int,
    windowMs: Long,
) {
    private val capacity = ((sampleRate.toLong() * windowMs) / 1000L).toInt().coerceAtLeast(1)
    private val samples = DoubleArray(capacity)
    private var position = 0
    private var filled = 0
    private var sumSquares = 0.0
    private var peak = 0.0

    fun clear() {
        position = 0
        filled = 0
        sumSquares = 0.0
        peak = 0.0
        samples.fill(0.0)
    }

    fun push(sample: Double) {
        if (filled == capacity) {
            val removed = samples[position]
            sumSquares -= removed * removed
        } else {
            filled += 1
        }
        if (sumSquares < 0.0) sumSquares = 0.0
        samples[position] = sample
        sumSquares += sample * sample
        position = (position + 1) % capacity
        if (kotlin.math.abs(sample) > peak) peak = kotlin.math.abs(sample)
    }

    fun rms(): Double = if (filled == 0) 0.0 else sqrt(sumSquares / filled)

    fun peakAbs(): Double = peak

    fun decayPeak() {
        peak = 0.0
        for (i in 0 until filled) {
            val index = if (filled == capacity) {
                (position + i) % capacity
            } else {
                i
            }
            val magnitude = kotlin.math.abs(samples[index])
            if (magnitude > peak) peak = magnitude
        }
    }
}
