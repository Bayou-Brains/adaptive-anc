/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 *
 * Pure capture-source selection. Android's UNPROCESSED source can open and
 * then stay silent when the HAL has no unprocessed-mic path.
 */
package dev.bayoubrains.adaptiveanc.noise

enum class MicSourcePreference {
    AUTO,
    MIC,
    VOICE_RECOGNITION,
    UNPROCESSED,
}

enum class CaptureInput {
    UNPROCESSED,
    VOICE_RECOGNITION,
    MIC,
    DEFAULT,
}

data class CaptureCandidate(
    val input: CaptureInput,
    val sampleRate: Int,
)

object AudioSourcePlanner {
    val SAMPLE_RATES = listOf(48_000, 44_100)
    const val STALL_WINDOW_MS = 1_750L
    const val ERRORS_BEFORE_FALLBACK = 3

    fun candidates(
        preference: MicSourcePreference,
        unprocessedSupported: Boolean,
    ): List<CaptureCandidate> {
        val chain = buildList {
            if (unprocessedSupported) addRates(CaptureInput.UNPROCESSED)
            addRates(CaptureInput.VOICE_RECOGNITION)
            addRates(CaptureInput.MIC)
            addRates(CaptureInput.DEFAULT)
        }
        val preferred = when (preference) {
            MicSourcePreference.AUTO -> emptyList()
            MicSourcePreference.MIC -> rates(CaptureInput.MIC)
            MicSourcePreference.VOICE_RECOGNITION -> rates(CaptureInput.VOICE_RECOGNITION)
            MicSourcePreference.UNPROCESSED ->
                if (unprocessedSupported) rates(CaptureInput.UNPROCESSED) else emptyList()
        }
        return (preferred + chain).distinct()
    }

    private fun MutableList<CaptureCandidate>.addRates(input: CaptureInput) {
        addAll(rates(input))
    }

    private fun rates(input: CaptureInput): List<CaptureCandidate> =
        SAMPLE_RATES.map { CaptureCandidate(input, it) }
}

enum class ProbeVerdict {
    KEEP_WAITING,
    LIVE,
    DEAD,
}

/**
 * Declares a capture dead when the first [stallWindowMs] contain no energy,
 * or when reads keep returning errors. A single non-zero sample marks it live.
 */
class SilenceProbe(
    private val stallWindowMs: Long = AudioSourcePlanner.STALL_WINDOW_MS,
    private val errorsBeforeFallback: Int = AudioSourcePlanner.ERRORS_BEFORE_FALLBACK,
) {
    private var startedAtMs: Long? = null
    private var sawEnergy = false
    private var errorReads = 0

    fun onRead(count: Int, samples: ShortArray, nowMs: Long): ProbeVerdict {
        val started = startedAtMs ?: nowMs.also { startedAtMs = it }
        if (count < 0) {
            errorReads += 1
            if (errorReads >= errorsBeforeFallback) return ProbeVerdict.DEAD
            return if (nowMs - started >= stallWindowMs) ProbeVerdict.DEAD else ProbeVerdict.KEEP_WAITING
        }
        if (count == 0) {
            return if (nowMs - started >= stallWindowMs) ProbeVerdict.DEAD else ProbeVerdict.KEEP_WAITING
        }
        errorReads = 0
        val limit = count.coerceAtMost(samples.size)
        for (index in 0 until limit) {
            if (samples[index] != 0.toShort()) {
                sawEnergy = true
                break
            }
        }
        if (sawEnergy) return ProbeVerdict.LIVE
        return if (nowMs - started >= stallWindowMs) ProbeVerdict.DEAD else ProbeVerdict.KEEP_WAITING
    }
}
