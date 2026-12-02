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
import dev.bayoubrains.adaptiveanc.engine.AutoInputs
import dev.bayoubrains.adaptiveanc.engine.EngineStatus
import dev.bayoubrains.adaptiveanc.engine.MonotonicClock
import dev.bayoubrains.adaptiveanc.engine.autoLogPhrase
import dev.bayoubrains.adaptiveanc.engine.describeAuto
import dev.bayoubrains.adaptiveanc.noise.AmbientNoiseMonitor
import dev.bayoubrains.adaptiveanc.noise.LogLine
import dev.bayoubrains.adaptiveanc.noise.MonitorConfig
import dev.bayoubrains.adaptiveanc.noise.MonitorEvent
import dev.bayoubrains.adaptiveanc.noise.PhoneMicrophone
import dev.bayoubrains.adaptiveanc.noise.phoneCallActive
import dev.bayoubrains.adaptiveanc.protocol.DesiredMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SessionUi(
    val running: Boolean = false,
    val estimatedDba: Double? = null,
    val peakDbfs: Double? = null,
    val calibrated: Boolean = false,
    val clipped: Boolean = false,
    val modeLabel: String = "—",
    val status: String = "Not monitoring",
    val microphone: String = "",
    val failure: String? = null,
    val userPaused: Boolean = false,
    val engineStatus: EngineStatus? = null,
    val waitRemainingMs: Long? = null,
    val pendingMode: DesiredMode? = null,
    val overrideRemainingMs: Long? = null,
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

    private val micPaused = MutableStateFlow(false)
    private var capture: Job? = null
    val runState = MonitoringRunState()

    fun start() {
        diagnostics.info("monitor", "monitoring start")
        micPaused.value = false
        uiState.value = uiState.value.copy(userPaused = false, running = true)
        runState.onStart()
        engine.setRuntimeEnabled(true)
        if (job?.isActive == true) return
        job = scope.launch { runMonitoring() }
    }

    fun stop() {
        diagnostics.info("monitor", "monitoring stop")
        runState.onStop()
        micPaused.value = false
        capture?.cancel()
        job?.cancel()
        job = null
        uiState.value = uiState.value.copy(
            running = false,
            status = "Stopped",
            failure = null,
            estimatedDba = null,
            peakDbfs = null,
            userPaused = false,
            engineStatus = null,
            waitRemainingMs = null,
            pendingMode = null,
        )
    }

    fun pauseAutomation() {
        diagnostics.info("monitor", "monitoring pause")
        runState.onPause()
        engine.setRuntimeEnabled(false)
        micPaused.value = true
        capture?.cancel()
        uiState.value = uiState.value.copy(
            status = "Auto paused by user",
            running = job?.isActive == true,
            userPaused = true,
        )
    }

    fun resumeAutomation() {
        diagnostics.info("monitor", "monitoring resume")
        val wasPaused = runState.phase == MonitoringRunState.Phase.PAUSED || micPaused.value
        micPaused.value = false
        if (wasPaused) runState.onResume()
        engine.setRuntimeEnabled(true)
        engine.resumeAutomation()
        uiState.value = uiState.value.copy(
            status = "Resuming",
            failure = null,
            running = true,
            userPaused = false,
            overrideRemainingMs = null,
        )
        if (job?.isActive != true) {
            runState.onStart()
            job = scope.launch { runMonitoring() }
        }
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
                overrideRemainingMs = engine.overrideRemainingMs(clock.nowMs()),
                engineStatus = EngineStatus.SUSPENDED_OVERRIDE,
            )
        }
    }

    fun noteExternalManualChange() {
        scope.launch {
            val current = settings.current()
            engine.noteUserOverride(clock.nowMs(), current.config)
            uiState.value = uiState.value.copy(
                overrideRemainingMs = engine.overrideRemainingMs(clock.nowMs()),
                engineStatus = EngineStatus.SUSPENDED_OVERRIDE,
            )
        }
    }

    fun resumeAuto() {
        engine.resumeAutomation()
        diagnostics.info("engine", "auto resumed")
        uiState.value = uiState.value.copy(
            overrideRemainingMs = null,
            engineStatus = null,
            status = "Auto active — waiting for a level",
        )
    }

    suspend fun sendManual(mode: DesiredMode): CommandOutcome {
        diagnostics.info("command", "manual button ${label(mode)}")
        val current = settings.current()
        engine.noteUserOverride(clock.nowMs(), current.config)
        uiState.value = uiState.value.copy(
            overrideRemainingMs = engine.overrideRemainingMs(clock.nowMs()),
            engineStatus = EngineStatus.SUSPENDED_OVERRIDE,
            status = "Auto paused — manual override active (until you tap Resume Auto)",
        )
        val outcome = earbuds.setDesired(mode)
        diagnostics.info("command", "Manual ${label(mode)}: $outcome")
        return outcome
    }

    private suspend fun runMonitoring() {
        uiState.value = uiState.value.copy(running = true, failure = null, status = "Starting microphone")
        diagnostics.log("monitor", "Monitoring started from the foreground")
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        while (scope.isActive && job?.isActive != false) {
            if (micPaused.value) {
                uiState.value = uiState.value.copy(status = "Paused", running = true, failure = null)
                micPaused.first { paused -> !paused }
                continue
            }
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
                kotlinx.coroutines.coroutineScope {
                    val child = launch {
                        monitor.levels(
                            source,
                            MonitorConfig(
                                measurementIntervalMs = prefs.measurementIntervalMs,
                                windowMs = prefs.windowMs,
                                calibrationOffsetDb = prefs.calibrationOffsetDb,
                                calibrated = prefs.calibrated,
                            ),
                        ).collect { event ->
                            if (micPaused.value) throw PausedMicrophone()
                            if (phoneCallActive(audio)) {
                                throw CallInterrupted()
                            }
                            when (event) {
                                is MonitorEvent.Failed -> {
                                    uiState.value = uiState.value.copy(failure = event.reason, status = "Microphone failed")
                                    diagnostics.error("mic", event.reason)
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
                    }
                    capture = child
                    child.join()
                }
            } catch (cancelled: CancellationException) {
                if (!micPaused.value) throw cancelled
                uiState.value = uiState.value.copy(status = "Paused", running = true, failure = null)
            } catch (_: PausedMicrophone) {
                uiState.value = uiState.value.copy(status = "Paused", running = true, failure = null)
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
        if (runState.phase == MonitoringRunState.Phase.STOPPED || micPaused.value) return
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
        val connected = earbuds.linkConnected()
        val phrase = autoLogPhrase(connected, decision, prefs.config, event.sample.estimatedDba)
        if (phrase != null && phrase != lastDecision) {
            lastDecision = phrase
            diagnostics.info("engine", phrase)
        }
        if (decision.status == EngineStatus.APPLY && decision.target != null && connected) {
            engine.noteAttempt(clock.nowMs())
            val outcome = earbuds.setDesired(decision.target)
            diagnostics.info(
                "command",
                "Auto ${label(decision.target)} → $outcome (${formatDba(event.sample.estimatedDba)} dBA est.)",
            )
            if (outcome == CommandOutcome.CONFIRMED || outcome == CommandOutcome.SUPPRESSED_DUPLICATE) {
                engine.noteApplied(decision.target, clock.nowMs(), prefs.config.progressiveBands)
            }
        } else if (decision.status == EngineStatus.SUSPENDED_MIC && phrase == null) {
            diagnostics.warn("engine", decision.reason)
        }
        val described = describeAuto(
            AutoInputs(
                connected = connected,
                monitoring = true,
                pausedByUser = false,
                config = prefs.config,
                estimatedDba = event.sample.estimatedDba,
                engineStatus = decision.status,
                waitRemainingMs = decision.waitRemainingMs,
                pendingMode = decision.pending,
                currentMode = desired,
                overrideRemainingMs = engine.overrideRemainingMs(clock.nowMs()),
            ),
        )
        if (!loggedFirstLevel) {
            loggedFirstLevel = true
            diagnostics.info(
                "mic",
                "first level est ${formatDba(event.sample.estimatedDba)} dBA " +
                    "peak ${"%.0f".format(event.peakDbfs)} dBFS uncal ${formatDba(event.uncalibratedDba)} dBA",
            )
        }
        val nowEpoch = System.currentTimeMillis()
        if (nowEpoch - lastHeartbeatMs >= 5_000) {
            lastHeartbeatMs = nowEpoch
            diagnostics.debug(
                "mic",
                "heartbeat est ${formatDba(event.sample.estimatedDba)} dBA peak ${"%.0f".format(event.peakDbfs)} dBFS " +
                    "mode ${earbuds.confirmedMode()?.displayLabel() ?: "—"}",
            )
        }
        val modeLabel = earbuds.confirmedMode()?.displayLabel() ?: "—"
        uiState.value = uiState.value.copy(
            running = true,
            estimatedDba = event.sample.estimatedDba,
            peakDbfs = event.peakDbfs,
            calibrated = event.sample.calibrated,
            clipped = event.sample.clipped,
            modeLabel = modeLabel,
            status = described.line,
            failure = null,
            userPaused = false,
            engineStatus = decision.status,
            waitRemainingMs = decision.waitRemainingMs,
            pendingMode = decision.pending,
            overrideRemainingMs = engine.overrideRemainingMs(clock.nowMs()),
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
    private class PausedMicrophone : RuntimeException()
}

/** Pause, resume, and stop rules. The session follows these transitions. */
class MonitoringRunState {
    enum class Phase { IDLE, RUNNING, PAUSED, STOPPED }

    var phase: Phase = Phase.IDLE
        private set

    fun onStart(): Phase {
        phase = Phase.RUNNING
        return phase
    }

    fun onPause(): Phase {
        if (phase == Phase.RUNNING) phase = Phase.PAUSED
        return phase
    }

    fun onResume(): Phase {
        if (phase == Phase.PAUSED) phase = Phase.RUNNING
        return phase
    }

    fun onStop(): Phase {
        phase = Phase.STOPPED
        return phase
    }
}

private fun label(mode: DesiredMode): String = when (mode) {
    is DesiredMode.Anc -> "ANC ${mode.level}"
    is DesiredMode.Transparency -> "Transparency ${mode.level}"
    DesiredMode.Normal -> "Normal"
}

fun formatDba(value: Double): String = if (value.isFinite()) "%.0f".format(value) else "—"
