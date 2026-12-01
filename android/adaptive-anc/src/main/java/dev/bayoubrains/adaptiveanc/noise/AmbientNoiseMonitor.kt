/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 *
 * PCM in, estimated levels out. Samples are not stored or sent anywhere.
 */
package dev.bayoubrains.adaptiveanc.noise

import dev.bayoubrains.adaptiveanc.engine.MonotonicClock
import dev.bayoubrains.adaptiveanc.engine.NoiseSample
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlin.math.abs

interface PcmSource {
    val sampleRate: Int
    val sourceLabel: String

    /** Reads up to [buffer.size] samples. Returns the count, or -1 when the source fails. */
    suspend fun read(buffer: ShortArray): Int
    fun release()
}

data class MonitorConfig(
    val measurementIntervalMs: Long = 250,
    val windowMs: Long = 1_000,
    val calibrationOffsetDb: Double = 0.0,
    val calibrated: Boolean = false,
)

sealed interface MonitorEvent {
    data class Level(val sample: NoiseSample, val peakDba: Double, val uncalibratedDba: Double) : MonitorEvent
    data class Failed(val reason: String) : MonitorEvent
}

class AmbientNoiseMonitor(
    private val clock: MonotonicClock,
) {
    fun levels(source: PcmSource, config: MonitorConfig): Flow<MonitorEvent> = flow {
        val filter = AWeightingFilter.design(source.sampleRate)
        val window = RollingLevel(source.sampleRate, config.windowMs)
        val buffer = ShortArray(source.sampleRate.coerceAtMost(4_096).coerceAtLeast(256))
        var nextPublish = clock.nowMs()
        var failures = 0
        while (currentCoroutineContext().isActive) {
            val count = try {
                source.read(buffer)
            } catch (error: Exception) {
                emit(MonitorEvent.Failed(error.message ?: "Microphone read failed"))
                break
            }
            if (count < 0) {
                failures += 1
                if (failures >= 3) {
                    emit(MonitorEvent.Failed("Microphone read failed"))
                    break
                }
                delay(50)
                continue
            }
            failures = 0
            var clipped = false
            for (i in 0 until count) {
                val raw = buffer[i]
                if (NoiseMath.isClipped(raw)) clipped = true
                val filtered = filter.process(NoiseMath.shortToUnit(raw))
                window.push(filtered)
            }
            val now = clock.nowMs()
            if (now >= nextPublish) {
                val uncalibrated = NoiseMath.dbUncalibrated(window.rms())
                val estimated = if (uncalibrated.isFinite()) {
                    NoiseMath.applyOffset(uncalibrated, config.calibrationOffsetDb)
                } else {
                    uncalibrated
                }
                val peakUncalibrated = NoiseMath.dbUncalibrated(window.peakAbs())
                val peak = if (peakUncalibrated.isFinite()) {
                    NoiseMath.applyOffset(peakUncalibrated, config.calibrationOffsetDb)
                } else {
                    peakUncalibrated
                }
                if (estimated.isFinite()) {
                    emit(
                        MonitorEvent.Level(
                            sample = NoiseSample(
                                estimatedDba = estimated,
                                monotonicMs = now,
                                clipped = clipped,
                                calibrated = config.calibrated,
                            ),
                            peakDba = peak,
                            uncalibratedDba = uncalibrated,
                        ),
                    )
                }
                window.decayPeak()
                nextPublish = now + config.measurementIntervalMs
            }
        }
        source.release()
    }
}

/** Ignores values that are not finite so the UI never shows "NaN dBA". */
fun finiteOrNull(value: Double): Double? = value.takeIf { it.isFinite() && abs(it) < 200.0 }
