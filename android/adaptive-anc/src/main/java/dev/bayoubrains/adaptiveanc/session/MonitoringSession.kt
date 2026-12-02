/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.session

import android.content.Context
import android.media.AudioManager
import dev.bayoubrains.adaptiveanc.bluetooth.CommandOutcome
import dev.bayoubrains.adaptiveanc.bluetooth.EarbudController
import dev.bayoubrains.adaptiveanc.data.DiagnosticsLog
import dev.bayoubrains.adaptiveanc.data.NoiseHistoryRepository
import dev.bayoubrains.adaptiveanc.data.NoiseHistorySample
import dev.bayoubrains.adaptiveanc.data.SettingsRepository
import dev.bayoubrains.adaptiveanc.engine.AdaptiveAncEngine
import dev.bayoubrains.adaptiveanc.engine.EngineStatus
import dev.bayoubrains.adaptiveanc.engine.MonotonicClock
import dev.bayoubrains.adaptiveanc.noise.AmbientNoiseMonitor
import dev.bayoubrains.adaptiveanc.noise.LogLine
import dev.bayoubrains.adaptiveanc.noise.MonitorConfig
import dev.bayoubrains.adaptiveanc.noise.MonitorEvent
import dev.bayoubrains.adaptiveanc.noise.PhoneMicrophone
import dev.bayoubrains.adaptiveanc.noise.phoneCallActive
import dev.bayoubrains.adaptiveanc.protocol.DesiredMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SessionUi(
    val running: Boolean = false,
    val estimatedDba: Double? = null,
    val peakDba: Double? = null,
    val calibrated: Boolean = false,
    val clipped: Boolean = false,
    val modeLabel: String = "—",
    val status: String = "Not monitoring",
    val microphone: String = "",
    val failure: String? = null,
)

class MonitoringSession(
    private val context: Context,
    private val scope: CoroutineScope,
    private val clock: MonotonicClock,
    private val engine: AdaptiveAncEngine,
    private val earbuds: EarbudController,
    private val settings: SettingsRepository,
    private val history: NoiseHistoryRepository,
    private val diagnostics: DiagnosticsLog,
    private val monitor: AmbientNoiseMonitor = AmbientNoiseMonitor(clock),
) {
    private val uiState = MutableStateFlow(SessionUi())
    val ui: StateFlow<SessionUi> = uiState.asStateFlow()

    private var job: Job? = null
    private var lastHistoryMs = 0L
    private var lastHeartbeatMs = 0L
    private var loggedFirstLevel = false
    private var lastDecision = ""

    fun start() {
        if (job?.isActive == true) return
        engine.setRuntimeEnabled(true)
        job = scope.launch { runMonitoring() }
    }

    fun stop() {
        job?.cancel()
        job = null
        uiState.value = uiState.value.copy(running = false, status = "Stopped", failure = null)
        diagnostics.info("monitor", "Monitoring stopped")
    }

    fun pauseAutomation() {
        engine.setRuntimeEnabled(false)
        uiState.value = uiState.value.copy(status = "Automation paused")
        diagnostics.log("automation", "Paused from the notification or the dashboard")
    }

    fun resumeAutomation() {
        engine.setRuntimeEnabled(true)
        engine.resumeAutomation()
        uiState.value = uiState.value.copy(status = "Automation on")
        diagnostics.log("automation", "Automation resumed")
    }

    fun maximumAnc() {
        scope.launch {
            val current = settings.current()
            engine.noteUserOverride(clock.nowMs(), current.config)
            val outcome = earbuds.setDesired(DesiredMode.Anc(10), force = true)
            diagnostics.log("command", "Maximum ANC requested: $outcome")
            uiState.value = uiState.value.copy(
                status = "Maximum ANC ($outcome)",
                modeLabel = earbuds.confirmedMode()?.displayLabel() ?: uiState.value.modeLabel,
            )
        }
    }

    fun manual(mode: DesiredMode) {
        scope.launch {
            val current = settings.current()
            engine.noteUserOverride(clock.nowMs(), current.config)
            val outcome = earbuds.setDesired(mode)
            diagnostics.log("command", "Manual ${label(mode)}: $outcome")
        }
    }

    private suspend fun runMonitoring() {
        uiState.value = uiState.value.copy(running = true, failure = null, status = "Starting microphone")
        diagnostics.log("monitor", "Monitoring started from the foreground")
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        while (scope.isActive && job?.isActive != false) {
            if (phoneCallActive(audio)) {
                suspendFor("Paused during a call. The microphone stays closed until the call ends.")
                delay(500)
                continue
            }
            val prefs = settings.current()
            loggedFirstLevel = false
            val openedWith = prefs.audioSource
            val source = try {
                PhoneMicrophone.open(
                    context = context,
                    preference = openedWith,
                    onStatus = { status ->
                        uiState.value = uiState.value.copy(
                            running = true,
                            status = status,
                            failure = null,
                        )
                    },
                    log = ::mirrorMicLog,
                )
            } catch (error: Exception) {
                uiState.value = uiState.value.copy(
                    running = true,
                    failure = error.message ?: "Microphone unavailable",
                    status = "Microphone unavailable",
                )
                diagnostics.error("mic", error.message ?: "Microphone unavailable")
                engine.evaluate(null, clock.nowMs(), earbuds.confirmedMode()?.desiredOrNull(), prefs.config)
                delay(1_000)
                continue
            }
            uiState.value = uiState.value.copy(
                microphone = source.sourceLabel,
                failure = null,
                status = "Receiving ${source.sourceLabel}",
            )
            diagnostics.info("mic", "Opened ${source.sourceLabel}")
            try {
                monitor.levels(
                    source,
                    MonitorConfig(
                        measurementIntervalMs = prefs.measurementIntervalMs,
                        windowMs = prefs.windowMs,
                        calibrationOffsetDb = prefs.calibrationOffsetDb,
                        calibrated = prefs.calibrated,
                    ),
                ).collect { event ->
                    if (phoneCallActive(audio)) {
                        throw CallInterrupted()
                    }
                    when (event) {
                        is MonitorEvent.Failed -> {
                            uiState.value = uiState.value.copy(failure = event.reason, status = "Microphone failed")
                            diagnostics.log("mic", event.reason)
                            val config = settings.current().config
                            engine.evaluate(null, clock.nowMs(), earbuds.confirmedMode()?.desiredOrNull(), config)
                            throw MicFailed()
                        }
                        is MonitorEvent.Level -> {
                            val currentPreference = settings.current().audioSource
                            if (currentPreference != openedWith) {
                                diagnostics.info("mic", "Audio source preference changed to $currentPreference. Reopening.")
                                source.release()
                                throw ReopenMicrophone()
                            }
                            onLevel(event)
                        }
                    }
                }
            } catch (_: CallInterrupted) {
                suspendFor("Paused during a call. Monitoring resumes when the call ends.")
            } catch (_: MicFailed) {
                delay(1_000)
            } catch (_: ReopenMicrophone) {
                uiState.value = uiState.value.copy(status = "Restarting microphone", failure = null)
            }
        }
        uiState.value = uiState.value.copy(running = false, status = "Stopped")
    }

    private suspend fun onLevel(event: MonitorEvent.Level) {
        val prefs = settings.current()
        val deviceMode = earbuds.confirmedMode()
        val desired = deviceMode?.desiredOrNull()
        val unusable = deviceMode != null && desired == null &&
            deviceMode.ambient != dev.bayoubrains.adaptiveanc.protocol.AmbientKind.NORMAL
        val decision = engine.evaluate(
            measurement = event.sample,
            nowMs = clock.nowMs(),
            deviceMode = desired,
            config = prefs.config,
            deviceModeUnusable = unusable,
        )
        if (decision.status == EngineStatus.APPLY && decision.target != null) {
            engine.noteAttempt(clock.nowMs())
            val outcome = earbuds.setDesired(decision.target)
            diagnostics.log(
                "command",
                "Auto ${label(decision.target)} → $outcome (${formatDba(event.sample.estimatedDba)} dBA est.)",
            )
            if (outcome == CommandOutcome.CONFIRMED || outcome == CommandOutcome.SUPPRESSED_DUPLICATE) {
                engine.noteApplied(decision.target, clock.nowMs(), prefs.config.progressiveBands)
            }
        } else if (decision.status == EngineStatus.SUSPENDED_MIC) {
            diagnostics.warn("engine", decision.reason)
        }
        val decisionLine = "${decision.status}: ${decision.reason}"
        if (decisionLine != lastDecision) {
            lastDecision = decisionLine
            diagnostics.info("engine", decisionLine)
        }
        if (!loggedFirstLevel) {
            loggedFirstLevel = true
            diagnostics.info(
                "mic",
                "first level est ${formatDba(event.sample.estimatedDba)} dBA " +
                    "peak ${formatDba(event.peakDba)} uncal ${"%.1f".format(event.uncalibratedDba)}",
            )
        }
        val nowEpoch = System.currentTimeMillis()
        if (nowEpoch - lastHeartbeatMs >= 5_000) {
            lastHeartbeatMs = nowEpoch
            diagnostics.debug(
                "mic",
                "heartbeat est ${formatDba(event.sample.estimatedDba)} dBA peak ${formatDba(event.peakDba)} " +
                    "mode ${earbuds.confirmedMode()?.displayLabel() ?: "—"}",
            )
        }
        val modeLabel = earbuds.confirmedMode()?.displayLabel() ?: "—"
        uiState.value = uiState.value.copy(
            running = true,
            estimatedDba = event.sample.estimatedDba,
            peakDba = event.peakDba,
            calibrated = event.sample.calibrated,
            clipped = event.sample.clipped,
            modeLabel = modeLabel,
            status = decision.reason,
            failure = null,
        )
        if (nowEpoch - lastHistoryMs >= 2_000 && event.sample.estimatedDba.isFinite()) {
            lastHistoryMs = nowEpoch
            history.record(
                NoiseHistorySample(
                    epochMs = nowEpoch,
                    estimatedDba = event.sample.estimatedDba,
                    calibrated = event.sample.calibrated,
                    clipped = event.sample.clipped,
                    modeLabel = modeLabel,
                ),
            )
        }
    }

    private fun suspendFor(reason: String) {
        uiState.value = uiState.value.copy(status = reason, failure = reason)
        diagnostics.log("monitor", reason)
    }

    private fun mirrorMicLog(line: LogLine) {
        when (line) {
            is LogLine.Debug -> diagnostics.debug("mic", line.message)
            is LogLine.Info -> diagnostics.info("mic", line.message)
            is LogLine.Warn -> diagnostics.warn("mic", line.message)
            is LogLine.Error -> diagnostics.error("mic", line.message)
        }
    }

    private class CallInterrupted : RuntimeException()
    private class MicFailed : RuntimeException()
    private class ReopenMicrophone : RuntimeException()
}

private fun label(mode: DesiredMode): String = when (mode) {
    is DesiredMode.Anc -> "ANC ${mode.level}"
    is DesiredMode.Transparency -> "Transparency ${mode.level}"
    DesiredMode.Normal -> "Normal"
}

fun formatDba(value: Double): String = if (value.isFinite()) "%.0f".format(value) else "—"
