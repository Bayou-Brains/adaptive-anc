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

    /** Smallest amplitude reported as dBFS. 1e-5 is -100 dBFS. */
    const val DBFS_FLOOR = 1e-5

    /**
     * Added to A-weighted dBFS to estimate SPL. A quiet room near -55 dBFS
     * then reads about 39 dBA, and loud speech near -20 dBFS reads about 74 dBA.
     * This is not a calibration of the phone.
     */
    const val PHONE_MIC_REFERENCE_DB = 94.0

    fun rms(samples: DoubleArray): Double {
        if (samples.isEmpty()) return 0.0
        var sum = 0.0
        for (sample in samples) sum += sample * sample
        return sqrt(sum / samples.size)
    }

    /** 20 log10(amplitude), clamped to [-100, 0]. Silence and denormals stay at -100. */
    fun dbfs(amplitude: Double): Double {
        val safe = if (amplitude.isFinite()) amplitude.coerceAtLeast(DBFS_FLOOR) else DBFS_FLOOR
        return (20.0 * log10(safe)).coerceIn(-100.0, 0.0)
    }

    /** Estimated SPL. [dbfsValue] plus 94 dB plus the user's offset, clamped to [0, 130]. */
    fun estimatedSplDba(dbfsValue: Double, calibrationOffsetDb: Double): Double {
        val sum = dbfsValue + PHONE_MIC_REFERENCE_DB + calibrationOffsetDb
        return (if (sum.isFinite()) sum else 0.0).coerceIn(0.0, 130.0)
    }

    fun levelsFromUnitSamples(samples: DoubleArray, calibrationOffsetDb: Double = 0.0): SplReading {
        val rmsDbfs = dbfs(rms(samples))
        var peak = 0.0
        for (sample in samples) {
            val magnitude = kotlin.math.abs(sample)
            if (magnitude > peak) peak = magnitude
        }
        return SplReading(
            estimatedDba = estimatedSplDba(rmsDbfs, calibrationOffsetDb),
            peakDbfs = dbfs(peak),
            rmsDbfs = rmsDbfs,
        )
    }

    /** @deprecated raw dB without the 94 dB reference. Prefer [dbfs]. */
    fun dbUncalibrated(rms: Double): Double = dbfs(rms)

    fun estimatedDba(rms: Double, calibrationOffsetDb: Double): Double =
        estimatedSplDba(dbfs(rms), calibrationOffsetDb)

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

data class SplReading(
    val estimatedDba: Double,
    val peakDbfs: Double,
    val rmsDbfs: Double,
)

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
