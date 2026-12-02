/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 *
 * Pure decision logic. No Android, Bluetooth, or microphone types.
 */
package dev.bayoubrains.adaptiveanc.engine

import dev.bayoubrains.adaptiveanc.protocol.DesiredMode

data class NoiseSample(
    val estimatedDba: Double,
    val monotonicMs: Long,
    val clipped: Boolean = false,
    val calibrated: Boolean = false,
)

/**
 * Hysteresis ANC controller.
 *
 * Between the deactivation and activation thresholds the current mode is kept
 * and any pending timer is cleared. A timer also resets when the condition
 * that started it is no longer true. Every delay is compared against [MonotonicClock].
 *
 * A missing or stale sample suspends switching and does not change the last
 * earbud mode. Levels are never described as a decibel reduction.
 */
class AdaptiveAncEngine(
    private val clock: MonotonicClock,
) {
    private var pendingTarget: DesiredMode? = null
    private var pendingSinceMs: Long? = null
    private var lastAttemptMs: Long = Long.MIN_VALUE
    private var lastApplied: DesiredMode? = null
    private var overrideUntilMs: Long? = null
    private var runtimeEnabled: Boolean = true
    private var progressiveIndex: Int? = null

    fun setRuntimeEnabled(enabled: Boolean) {
        runtimeEnabled = enabled
        if (!enabled) clearPending()
    }

    fun noteUserOverride(nowMs: Long = clock.nowMs(), config: EngineConfig) {
        overrideUntilMs = when (config.overrideBehavior) {
            OverrideBehavior.PAUSE_UNTIL_RESUME -> Long.MAX_VALUE
            OverrideBehavior.RESUME_AFTER_DELAY -> nowMs + config.overrideResumeDelayMs
        }
        clearPending()
    }

    fun resumeAutomation() {
        overrideUntilMs = null
        clearPending()
    }

    /** Null when auto may run. [Long.MAX_VALUE] means paused until [resumeAutomation]. */
    fun overrideRemainingMs(nowMs: Long = clock.nowMs()): Long? {
        val until = overrideUntilMs ?: return null
        if (until == Long.MAX_VALUE) return Long.MAX_VALUE
        val left = until - nowMs
        return if (left > 0) left else null
    }

    fun noteAttempt(nowMs: Long = clock.nowMs()) {
        lastAttemptMs = nowMs
    }

    fun noteApplied(mode: DesiredMode, nowMs: Long = clock.nowMs(), bands: List<ProgressiveBand> = emptyList()) {
        lastApplied = mode
        lastAttemptMs = nowMs
        clearPending()
        progressiveIndex = bands.indexOfFirst { it.action.toDesired() == mode }.takeIf { it >= 0 }
    }

    fun evaluate(
        measurement: NoiseSample?,
        nowMs: Long = clock.nowMs(),
        deviceMode: DesiredMode?,
        config: EngineConfig,
        deviceModeUnusable: Boolean = false,
    ): EngineDecision {
        config.validationError()?.let {
            clearPending()
            return EngineDecision(EngineStatus.INVALID_CONFIG, null, it)
        }
        if (!config.automationEnabled || !runtimeEnabled) {
            clearPending()
            return EngineDecision(EngineStatus.DISABLED, null, "Automation is off")
        }
        val overrideUntil = overrideUntilMs
        if (overrideUntil != null) {
            if (nowMs >= overrideUntil && overrideUntil != Long.MAX_VALUE) {
                overrideUntilMs = null
            } else {
                clearPending()
                return EngineDecision(
                    EngineStatus.SUSPENDED_OVERRIDE,
                    null,
                    "Paused after a manual change",
                )
            }
        }
        if (deviceModeUnusable) {
            clearPending()
            return EngineDecision(
                EngineStatus.SUSPENDED_UNKNOWN_MODE,
                null,
                "Earbud reported a mode this app does not command",
            )
        }
        if (!fresh(measurement, nowMs, config.staleAfterMs)) {
            clearPending()
            return EngineDecision(
                EngineStatus.SUSPENDED_MIC,
                null,
                "Microphone measurement is missing or stale. Last earbud mode is unchanged.",
            )
        }
        val dba = measurement!!.estimatedDba
        val desired = if (config.progressiveEnabled) {
            selectProgressive(dba, config)
        } else {
            selectSimple(dba, config, deviceMode)
        }
        if (desired == null) {
            clearPending()
            return EngineDecision(EngineStatus.HOLDING, null, "Inside the hysteresis band")
        }
        val current = deviceMode ?: lastApplied
        if (current == desired) {
            lastApplied = desired
            clearPending()
            return EngineDecision(EngineStatus.HOLDING, null, "Requested mode is already active")
        }
        if (pendingTarget != desired) {
            pendingTarget = desired
            pendingSinceMs = nowMs
        }
        val delay = if (closure(desired) > closure(current)) {
            config.activationDelayMs
        } else {
            config.deactivationDelayMs
        }
        val elapsed = nowMs - (pendingSinceMs ?: nowMs)
        if (elapsed < delay) {
            return EngineDecision(
                EngineStatus.WAITING_DELAY,
                null,
                "Waiting ${delay - elapsed} ms before switching",
                waitRemainingMs = delay - elapsed,
                pending = desired,
            )
        }
        val sinceAttempt = if (lastAttemptMs == Long.MIN_VALUE) Long.MAX_VALUE else nowMs - lastAttemptMs
        if (sinceAttempt < config.minimumSwitchIntervalMs) {
            return EngineDecision(
                EngineStatus.WAITING_INTERVAL,
                null,
                "Minimum switching interval has not elapsed",
                waitRemainingMs = config.minimumSwitchIntervalMs - sinceAttempt,
                pending = desired,
            )
        }
        return EngineDecision(
            EngineStatus.APPLY,
            desired,
            "Threshold held long enough",
            pending = desired,
        )
    }

    private fun selectSimple(dba: Double, config: EngineConfig, deviceMode: DesiredMode?): DesiredMode? {
        val activation = config.ancActivationThresholdDba.toDouble()
        val deactivation = config.ancDeactivationThresholdDba.toDouble()
        return when {
            dba >= activation -> config.loudDesired()
            dba <= deactivation -> config.quietDesired()
            else -> null
        }.also { desired ->
            // Hysteresis is the gap itself: between the two thresholds, preserve
            // whatever the earbuds are doing, including a mode we did not set.
            if (desired == null) {
                deviceMode?.let { lastApplied = it }
            }
        }
    }

    private fun selectProgressive(dba: Double, config: EngineConfig): DesiredMode? {
        val bands = config.progressiveBands
        val raw = rawBand(dba, bands) ?: return null
        val chosen = applyBandHysteresis(dba, bands, progressiveIndex, raw, config.progressiveHysteresisDb)
        progressiveIndex = chosen
        return bands[chosen].action.toDesired()
    }

    private fun fresh(measurement: NoiseSample?, nowMs: Long, staleAfterMs: Long): Boolean {
        if (measurement == null) return false
        return nowMs - measurement.monotonicMs <= staleAfterMs
    }

    private fun clearPending() {
        pendingTarget = null
        pendingSinceMs = null
    }

    companion object {
        fun rawBand(dba: Double, bands: List<ProgressiveBand>): Int? {
            val index = bands.indexOfFirst { band ->
                val min = band.minDbaInclusive?.toDouble() ?: Double.NEGATIVE_INFINITY
                val max = band.maxDbaExclusive?.toDouble() ?: Double.POSITIVE_INFINITY
                dba >= min && dba < max
            }
            return index.takeIf { it >= 0 }
        }

        fun applyBandHysteresis(
            dba: Double,
            bands: List<ProgressiveBand>,
            current: Int?,
            raw: Int,
            hysteresisDb: Double,
        ): Int {
            if (current == null || current !in bands.indices || hysteresisDb <= 0.0) return raw
            val band = bands[current]
            val min = band.minDbaInclusive?.toDouble() ?: Double.NEGATIVE_INFINITY
            val max = band.maxDbaExclusive?.toDouble() ?: Double.POSITIVE_INFINITY
            val low = if (current == 0 || min == Double.NEGATIVE_INFINITY) min else min - hysteresisDb
            val high = if (current == bands.lastIndex || max == Double.POSITIVE_INFINITY) max else max + hysteresisDb
            return if (dba >= low && dba < high) current else raw
        }

        /** Higher means more closed (stronger ANC). Used only to pick which delay applies. */
        fun closure(mode: DesiredMode?): Int = when (mode) {
            is DesiredMode.Anc -> 100 + mode.level
            DesiredMode.Normal -> 50
            is DesiredMode.Transparency -> 40 - mode.level
            null -> 50
        }
    }
}

private fun BandAction.toDesired(): DesiredMode? = when (this) {
    is BandAction.Anc -> DesiredMode.Anc(level)
    is BandAction.Transparency -> DesiredMode.Transparency(level)
    BandAction.Normal -> DesiredMode.Normal
    BandAction.Preserve -> null
}
