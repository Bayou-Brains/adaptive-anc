/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.noise

/**
 * Compares the phone's uncalibrated level with an independently calibrated
 * SPL meter and stores the difference. Raw audio is never kept.
 */
class NoiseCalibrationManager(
    initialOffsetDb: Double = 0.0,
    initiallyCalibrated: Boolean = false,
) {
    var offsetDb: Double = initialOffsetDb
        private set
    var isCalibrated: Boolean = initiallyCalibrated
        private set

    fun estimatedDba(uncalibratedDba: Double): Double =
        NoiseMath.applyOffset(uncalibratedDba, offsetDb)

    /**
     * [meterDba] is what the reference meter showed during the same period as
     * [measuredUncalibratedDba]. Returns the offset that was stored.
     */
    fun calibrate(meterDba: Double, measuredUncalibratedDba: Double): Double {
        require(meterDba.isFinite()) { "Meter reading must be a finite number" }
        require(measuredUncalibratedDba.isFinite()) { "Measured level must be a finite number" }
        require(meterDba in 20.0..140.0) { "Meter reading looks outside a usable SPL range" }
        offsetDb = NoiseMath.calibrationOffset(meterDba, measuredUncalibratedDba)
        isCalibrated = true
        return offsetDb
    }

    fun clear() {
        offsetDb = 0.0
        isCalibrated = false
    }
}
