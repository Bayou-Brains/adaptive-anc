/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.engine

import dev.bayoubrains.adaptiveanc.protocol.DesiredMode
import kotlin.math.roundToInt

data class AutoInputs(
    val connected: Boolean,
    val monitoring: Boolean,
    val pausedByUser: Boolean,
    val config: EngineConfig,
    val estimatedDba: Double?,
    val engineStatus: EngineStatus?,
    val waitRemainingMs: Long?,
    val pendingMode: DesiredMode?,
    val currentMode: DesiredMode?,
    val overrideRemainingMs: Long?,
)

data class AutoStatus(
    val line: String,
    val resumeOffered: Boolean,
)

fun describeAuto(input: AutoInputs): AutoStatus {
    if (!input.connected) {
        return AutoStatus("Auto waiting — connect Liberty 4 Pro first", resumeOffered = false)
    }
    if (!input.config.automationEnabled) {
        return AutoStatus("Auto off", resumeOffered = false)
    }
    if (input.pausedByUser) {
        return AutoStatus("Auto paused by user", resumeOffered = false)
    }
    if (!input.monitoring) {
        return AutoStatus("Auto waiting — start monitoring", resumeOffered = false)
    }
    val override = input.overrideRemainingMs
    if (override != null) {
        val left = if (override == Long.MAX_VALUE) {
            "until you tap Resume Auto"
        } else {
            formatRemaining(override)
        }
        return AutoStatus("Auto paused — manual override active ($left)", resumeOffered = true)
    }
    val dba = input.estimatedDba
    val status = input.engineStatus
    if (dba == null || status == null) {
        return AutoStatus("Auto active — waiting for a level", resumeOffered = false)
    }
    val on = input.config.ancActivationThresholdDba
    val off = input.config.ancDeactivationThresholdDba
    val now = dba.roundToInt()
    val line = when (status) {
        EngineStatus.WAITING_DELAY, EngineStatus.WAITING_INTERVAL, EngineStatus.APPLY ->
            if (input.config.progressiveEnabled && input.pendingMode != null) {
                val name = commandLabel(input.pendingMode)
                val action = when (status) {
                    EngineStatus.WAITING_INTERVAL -> "waiting out the minimum switch gap before $name"
                    EngineStatus.APPLY -> "switching to $name"
                    else -> "switching to $name in ${formatSeconds(input.waitRemainingMs ?: 0)}..."
                }
                "Auto active — $action (now $now dBA)"
            } else if (dba >= on) {
                val action = if (status == EngineStatus.WAITING_INTERVAL) {
                    "waiting out the minimum switch gap"
                } else if (status == EngineStatus.APPLY) {
                    "switching to ANC"
                } else {
                    "switching to ANC in ${formatSeconds(input.waitRemainingMs ?: 0)}..."
                }
                "Auto active — loud ($now dBA ≥ $on dBA), $action"
            } else {
                val quiet = quietName(input.config)
                val action = if (status == EngineStatus.WAITING_INTERVAL) {
                    "waiting out the minimum switch gap"
                } else if (status == EngineStatus.APPLY) {
                    "switching to $quiet"
                } else {
                    "switching to $quiet in ${formatSeconds(input.waitRemainingMs ?: 0)}..."
                }
                "Auto active — quiet ($now dBA ≤ $off dBA), $action"
            }
        EngineStatus.HOLDING -> when {
            dba >= on && matchesLoud(input.currentMode, input.config) ->
                "Auto active — loud ($now dBA ≥ $on dBA), ANC already on"
            dba <= off && matchesQuiet(input.currentMode, input.config) ->
                "Auto active — quiet ($now dBA ≤ $off dBA), ${quietName(input.config)} already on"
            else -> "Auto active — waiting to exceed $on dBA (now $now dBA)"
        }
        EngineStatus.SUSPENDED_MIC -> "Auto active — waiting for the microphone"
        EngineStatus.SUSPENDED_UNKNOWN_MODE -> "Auto paused — earbud mode is not one this app sets"
        EngineStatus.INVALID_CONFIG -> "Auto paused — check the ANC on and off thresholds"
        EngineStatus.DISABLED -> "Auto off"
        EngineStatus.SUSPENDED_OVERRIDE ->
            "Auto paused — manual override active (until you tap Resume Auto)"
    }
    return AutoStatus(line, resumeOffered = status == EngineStatus.SUSPENDED_OVERRIDE)
}

/** Logcat line for a transition. Null when nothing new should be logged. */
fun autoLogPhrase(
    connected: Boolean,
    decision: EngineDecision,
    config: EngineConfig,
    estimatedDba: Double,
): String? {
    if (decision.status == EngineStatus.SUSPENDED_OVERRIDE) return "auto blocked: manual override"
    if (!connected && decision.status == EngineStatus.APPLY) return "auto blocked: disconnected"
    if (decision.status == EngineStatus.APPLY && decision.target != null) {
        val (operator, threshold) = if (estimatedDba >= config.ancActivationThresholdDba) {
            ">=" to config.ancActivationThresholdDba
        } else {
            "<=" to config.ancDeactivationThresholdDba
        }
        val level = estimatedDba.roundToInt()
        return "auto switch -> ${commandLabel(decision.target)} (est $level dBA $operator $threshold dBA)"
    }
    if (decision.status == EngineStatus.WAITING_DELAY && decision.pending != null) {
        val wait = decision.waitRemainingMs ?: return null
        val (operator, threshold) = if (estimatedDba >= config.ancActivationThresholdDba) {
            ">=" to config.ancActivationThresholdDba
        } else {
            "<=" to config.ancDeactivationThresholdDba
        }
        val level = estimatedDba.roundToInt()
        return "auto hold -> ${commandLabel(decision.pending)} in $wait ms (est $level dBA $operator $threshold dBA)"
    }
    if (decision.status == EngineStatus.WAITING_INTERVAL) return "auto hold: minimum switch interval"
    return null
}

fun commandLabel(mode: DesiredMode): String = when (mode) {
    is DesiredMode.Anc -> "ANC ${mode.level}"
    is DesiredMode.Transparency -> "Transparency ${mode.level}"
    DesiredMode.Normal -> "Normal"
}

private fun quietName(config: EngineConfig): String = when (config.quietMode) {
    QuietEnvironmentMode.TRANSPARENCY -> "Transparency"
    QuietEnvironmentMode.NORMAL -> "Normal"
}

private fun matchesLoud(mode: DesiredMode?, config: EngineConfig): Boolean =
    mode is DesiredMode.Anc && mode.level == config.ancLevel

private fun matchesQuiet(mode: DesiredMode?, config: EngineConfig): Boolean =
    mode == config.quietDesired()

private fun formatSeconds(ms: Long): String {
    val safe = ms.coerceAtLeast(0)
    val whole = safe / 1000
    val tenth = (safe % 1000) / 100
    return "$whole.${tenth}s"
}

private fun formatRemaining(ms: Long): String {
    val total = ms.coerceAtLeast(0) / 1000
    val minutes = total / 60
    val seconds = total % 60
    return if (minutes > 0) "${minutes}m ${seconds}s left" else "${seconds}s left"
}
