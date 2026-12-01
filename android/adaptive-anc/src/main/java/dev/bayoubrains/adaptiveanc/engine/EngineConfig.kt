/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.engine

import dev.bayoubrains.adaptiveanc.protocol.DesiredMode
import kotlinx.serialization.Serializable

@Serializable
enum class QuietEnvironmentMode {
    TRANSPARENCY,
    NORMAL,
}

@Serializable
enum class OverrideBehavior {
    /** Stay paused until the user turns automation back on. */
    PAUSE_UNTIL_RESUME,

    /** Resume automatic switching after [EngineConfig.overrideResumeDelayMs]. */
    RESUME_AFTER_DELAY,
}

@Serializable
sealed interface BandAction {
    @Serializable
    data class Anc(val level: Int) : BandAction

    @Serializable
    data class Transparency(val level: Int) : BandAction

    @Serializable
    data object Normal : BandAction

    @Serializable
    data object Preserve : BandAction
}

@Serializable
data class ProgressiveBand(
    /** Inclusive lower bound in estimated dBA. Null means no lower bound. */
    val minDbaInclusive: Int?,
    /** Exclusive upper bound in estimated dBA. Null means no upper bound. */
    val maxDbaExclusive: Int?,
    val action: BandAction,
)

@Serializable
data class EngineConfig(
    val automationEnabled: Boolean = true,
    val ancActivationThresholdDba: Int = 75,
    val ancDeactivationThresholdDba: Int = 65,
    val ancLevel: Int = 10,
    val transparencyLevel: Int = 3,
    val activationDelayMs: Long = 250,
    val deactivationDelayMs: Long = 3_000,
    val minimumSwitchIntervalMs: Long = 2_000,
    val quietMode: QuietEnvironmentMode = QuietEnvironmentMode.TRANSPARENCY,
    val progressiveEnabled: Boolean = false,
    val progressiveHysteresisDb: Double = 2.0,
    val progressiveBands: List<ProgressiveBand> = defaultProgressiveBands(),
    val staleAfterMs: Long = 5_000,
    val overrideBehavior: OverrideBehavior = OverrideBehavior.PAUSE_UNTIL_RESUME,
    val overrideResumeDelayMs: Long = 60_000,
) {
    fun quietDesired(): DesiredMode = when (quietMode) {
        QuietEnvironmentMode.TRANSPARENCY -> DesiredMode.Transparency(transparencyLevel)
        QuietEnvironmentMode.NORMAL -> DesiredMode.Normal
    }

    fun loudDesired(): DesiredMode = DesiredMode.Anc(ancLevel)

    fun validationError(): String? {
        if (ancActivationThresholdDba !in 45..100) {
            return "ANC activation threshold must be 45–100 dBA"
        }
        if (ancDeactivationThresholdDba !in 30..99) {
            return "ANC deactivation threshold must be 30–99 dBA"
        }
        if (ancDeactivationThresholdDba >= ancActivationThresholdDba) {
            return "Deactivation threshold must be below the activation threshold"
        }
        if (ancLevel !in DesiredMode.ANC_LEVELS) return "ANC level must be 6–10"
        if (transparencyLevel !in DesiredMode.TRANSPARENCY_LEVELS) {
            return "Transparency level must be 1–5"
        }
        if (activationDelayMs !in 0..3_000) return "Activation delay must be 0–3 seconds"
        if (deactivationDelayMs !in 0..30_000) return "Deactivation delay must be 0–30 seconds"
        if (minimumSwitchIntervalMs !in 0..120_000) return "Minimum switching interval is out of range"
        if (progressiveHysteresisDb !in 0.0..15.0) return "Progressive hysteresis must be 0–15 dB"
        if (staleAfterMs !in 1_000..60_000) return "Stale measurement window must be 1–60 seconds"
        if (overrideResumeDelayMs !in 0..30 * 60_000) return "Override resume delay is out of range"
        return progressiveError(progressiveBands)
    }

    companion object {
        fun progressiveError(bands: List<ProgressiveBand>): String? {
            if (bands.isEmpty()) return "Progressive mode needs at least one band"
            var previousMax: Int? = null
            bands.forEachIndexed { index, band ->
                val min = band.minDbaInclusive
                val max = band.maxDbaExclusive
                if (min != null && max != null && max <= min) {
                    return "Band ${index + 1} ends at or before it starts"
                }
                if (index == 0 && min != null && bands.size > 1 && bands.drop(1).any { (it.minDbaInclusive ?: Int.MIN_VALUE) < min }) {
                    return "Progressive bands must be ordered from quiet to loud"
                }
                if (index > 0) {
                    val prev = previousMax
                    if (min == null) return "Only the first band may omit a lower bound"
                    if (prev == null) return "Only the last band may omit an upper bound"
                    if (min < prev) return "Progressive bands overlap or are out of order"
                }
                when (val action = band.action) {
                    is BandAction.Anc -> if (action.level !in DesiredMode.ANC_LEVELS) {
                        return "ANC level ${action.level} is outside 6–10"
                    }
                    is BandAction.Transparency -> if (action.level !in DesiredMode.TRANSPARENCY_LEVELS) {
                        return "Transparency level ${action.level} is outside 1–5"
                    }
                    BandAction.Normal, BandAction.Preserve -> Unit
                }
                previousMax = max
            }
            return null
        }
    }
}

fun defaultProgressiveBands(): List<ProgressiveBand> = listOf(
    ProgressiveBand(null, 65, BandAction.Transparency(3)),
    ProgressiveBand(65, 70, BandAction.Preserve),
    ProgressiveBand(70, 75, BandAction.Anc(6)),
    ProgressiveBand(75, 80, BandAction.Anc(7)),
    ProgressiveBand(80, 85, BandAction.Anc(8)),
    ProgressiveBand(85, 90, BandAction.Anc(9)),
    ProgressiveBand(90, null, BandAction.Anc(10)),
)

enum class EngineStatus {
    DISABLED,
    INVALID_CONFIG,
    HOLDING,
    WAITING_DELAY,
    WAITING_INTERVAL,
    APPLY,
    SUSPENDED_MIC,
    SUSPENDED_OVERRIDE,
    SUSPENDED_UNKNOWN_MODE,
}

data class EngineDecision(
    val status: EngineStatus,
    val target: DesiredMode?,
    val reason: String,
)
