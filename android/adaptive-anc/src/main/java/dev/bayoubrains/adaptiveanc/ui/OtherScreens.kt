/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.ui

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.bayoubrains.adaptiveanc.AdaptiveAncApplication
import dev.bayoubrains.adaptiveanc.data.AncProfile
import dev.bayoubrains.adaptiveanc.engine.AdaptiveAncEngine
import dev.bayoubrains.adaptiveanc.engine.BandAction
import dev.bayoubrains.adaptiveanc.engine.EngineConfig
import dev.bayoubrains.adaptiveanc.engine.EngineStatus
import dev.bayoubrains.adaptiveanc.engine.ManualMonotonicClock
import dev.bayoubrains.adaptiveanc.engine.NoiseSample
import dev.bayoubrains.adaptiveanc.engine.OverrideBehavior
import dev.bayoubrains.adaptiveanc.engine.ProgressiveBand
import dev.bayoubrains.adaptiveanc.engine.QuietEnvironmentMode
import dev.bayoubrains.adaptiveanc.data.DiagnosticsLog
import dev.bayoubrains.adaptiveanc.engine.defaultProgressiveBands
import dev.bayoubrains.adaptiveanc.noise.MicSourcePreference
import dev.bayoubrains.adaptiveanc.noise.NoiseCalibrationManager
import dev.bayoubrains.adaptiveanc.protocol.DesiredMode
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

class RepoViewModel(app: Application) : AndroidViewModel(app) {
    val container = (app as AdaptiveAncApplication).container
    val settings = container.settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), dev.bayoubrains.adaptiveanc.data.AppSettings())
    val history = container.history.recent()
    val diagnostics = container.diagnostics.events

    fun update(transform: (dev.bayoubrains.adaptiveanc.data.AppSettings) -> dev.bayoubrains.adaptiveanc.data.AppSettings) {
        viewModelScope.launch { container.settings.update(transform) }
    }
}

@Composable
fun ProgressiveScreen(viewModel: RepoViewModel = viewModel()) {
    val settings by viewModel.settings.collectAsState()
    val config = settings.config
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DisclaimerBanner()
        Text("Progressive mode picks an earbud step from estimated dBA. Bands do not promise a decibel reduction.")
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text("Progressive mode")
            Switch(
                checked = config.progressiveEnabled,
                onCheckedChange = { enabled -> viewModel.update { it.copy(config = it.config.copy(progressiveEnabled = enabled)) } },
            )
        }
        Text("Hysteresis ${config.progressiveHysteresisDb.toInt()} dB")
        Slider(
            value = config.progressiveHysteresisDb.toFloat(),
            onValueChange = { value ->
                viewModel.update { it.copy(config = it.config.copy(progressiveHysteresisDb = value.roundToInt().toDouble())) }
            },
            valueRange = 0f..10f,
            steps = 9,
        )
        config.progressiveBands.forEachIndexed { index, band ->
            Text(bandLabel(band))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { shiftBand(viewModel, index, -1) }) { Text("Quieter") }
                OutlinedButton(onClick = { shiftBand(viewModel, index, 1) }) { Text("Louder") }
            }
        }
        OutlinedButton(onClick = {
            viewModel.update { it.copy(config = it.config.copy(progressiveBands = defaultProgressiveBands())) }
        }) { Text("Reset example bands") }
        EngineConfig.progressiveError(config.progressiveBands)?.let {
            Text(it, color = MaterialTheme.colorScheme.error)
        }
    }
}

private fun bandLabel(band: ProgressiveBand): String {
    val low = band.minDbaInclusive?.toString() ?: "below"
    val high = band.maxDbaExclusive?.let { (it - 1).toString() } ?: "and above"
    val action = when (val action = band.action) {
        is BandAction.Anc -> "ANC ${action.level}"
        is BandAction.Transparency -> "Transparency ${action.level}"
        BandAction.Normal -> "Normal"
        BandAction.Preserve -> "Preserve current mode"
    }
    return "$low–$high dBA → $action"
}

private fun shiftBand(viewModel: RepoViewModel, index: Int, direction: Int) {
    viewModel.update { settings ->
        val bands = settings.config.progressiveBands.toMutableList()
        val band = bands.getOrNull(index) ?: return@update settings
        bands[index] = band.copy(action = cycle(band.action, direction))
        val next = settings.config.copy(progressiveBands = bands)
        if (next.validationError() != null) settings else settings.copy(config = next)
    }
}

private fun cycle(action: BandAction, direction: Int): BandAction {
    val order = listOf(
        BandAction.Transparency(1),
        BandAction.Transparency(3),
        BandAction.Transparency(5),
        BandAction.Normal,
        BandAction.Preserve,
        BandAction.Anc(6),
        BandAction.Anc(8),
        BandAction.Anc(10),
    )
    val index = order.indexOfFirst { it == action }.let { if (it < 0) 4 else it }
    return order[(index + direction).floorMod(order.size)]
}

private fun Int.floorMod(size: Int): Int = ((this % size) + size) % size

@Composable
fun HistoryScreen(viewModel: RepoViewModel = viewModel()) {
    val rows by viewModel.history.collectAsState(initial = emptyList())
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text("Estimated levels only. Raw audio is not stored.")
        OutlinedButton(onClick = { viewModel.viewModelScope.launch { viewModel.container.history.clear() } }) {
            Text("Clear history")
        }
        LazyColumn {
            items(rows, key = { it.id }) { row ->
                val whenText = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(row.epochMs))
                Text(
                    "$whenText  ${"%.0f".format(row.estimatedDba)} dBA ${if (row.calibrated) "cal" else "est"}  ${row.modeLabel}" +
                        if (row.clipped) "  clipping" else "",
                )
            }
        }
    }
}

@Composable
fun CalibrationScreen(viewModel: RepoViewModel = viewModel()) {
    val settings by viewModel.settings.collectAsState()
    val session by viewModel.container.session.ui.collectAsState()
    var meter by remember { mutableStateOf("70") }
    var message by remember { mutableStateOf("") }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DisclaimerBanner()
        Text("Hold the phone beside an independently calibrated SPL meter in a steady noise. Enter the meter's reading. The app stores only the offset.")
        Text(
            if (settings.calibrated) {
                "Current offset ${"%.1f".format(settings.calibrationOffsetDb)} dB"
            } else {
                "No calibration stored. Readings are uncalibrated estimates."
            },
        )
        Text("Live estimate ${session.estimatedDba?.let { "%.1f".format(it) } ?: "—"} (start monitoring on the dashboard first)")
        OutlinedTextField(
            value = meter,
            onValueChange = { meter = it },
            label = { Text("SPL meter dBA") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
        Button(onClick = {
            val reading = meter.toDoubleOrNull()
            val live = session.estimatedDba
            if (reading == null || live == null || !live.isFinite()) {
                message = "Need a finite meter reading and a live estimate."
            } else {
                val uncalibrated = live - settings.calibrationOffsetDb
                val manager = NoiseCalibrationManager(settings.calibrationOffsetDb, settings.calibrated)
                try {
                    val offset = manager.calibrate(reading, uncalibrated)
                    viewModel.update { it.copy(calibrationOffsetDb = offset, calibrated = true) }
                    message = "Stored offset ${"%.1f".format(offset)} dB. This is still an estimate."
                } catch (error: IllegalArgumentException) {
                    message = error.message ?: "Could not calibrate"
                }
            }
        }) { Text("Save offset") }
        OutlinedButton(onClick = {
            viewModel.update { it.copy(calibrationOffsetDb = 0.0, calibrated = false) }
            message = "Calibration cleared."
        }) { Text("Clear calibration") }
        if (message.isNotEmpty()) Text(message)
    }
}

@Composable
fun DiagnosticsScreen(viewModel: RepoViewModel = viewModel()) {
    val clipboard = LocalClipboardManager.current
    val events by viewModel.diagnostics.collectAsState()
    val newestFirst = events.asReversed()
    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("App logs for Liberty 4 Pro (A3954). Newest first. The same lines go to adb logcat -s AdaptiveANC. Serial numbers, raw audio, and packet bodies are not stored.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                clipboard.setText(AnnotatedString(viewModel.container.diagnostics.exportText()))
            }) { Text("Copy logs") }
            OutlinedButton(onClick = { viewModel.container.diagnostics.clear() }) { Text("Clear") }
        }
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(newestFirst) { event ->
                Text(
                    "${DiagnosticsLog.timestamp(event.epochMs)} ${event.level} ${event.category} ${event.message}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
fun SettingsScreen(viewModel: RepoViewModel = viewModel()) {
    val settings by viewModel.settings.collectAsState()
    val config = settings.config
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DisclaimerBanner()
        Text("Quiet environment")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { viewModel.update { it.copy(config = it.config.copy(quietMode = QuietEnvironmentMode.TRANSPARENCY)) } }) {
                Text("Transparency")
            }
            Button(onClick = { viewModel.update { it.copy(config = it.config.copy(quietMode = QuietEnvironmentMode.NORMAL)) } }) {
                Text("Normal")
            }
        }
        Text("Current quiet mode: ${config.quietMode}")
        Text("Minimum switching interval ${config.minimumSwitchIntervalMs / 1000} s (0–30)")
        Slider(
            value = config.minimumSwitchIntervalMs.toFloat(),
            onValueChange = { value ->
                viewModel.update { it.copy(config = it.config.copy(minimumSwitchIntervalMs = value.roundToInt().toLong())) }
            },
            valueRange = 0f..30_000f,
        )
        Text("Measurement interval ${settings.measurementIntervalMs} ms")
        Slider(
            value = settings.measurementIntervalMs.toFloat(),
            onValueChange = { value -> viewModel.update { it.copy(measurementIntervalMs = value.roundToInt().toLong()) } },
            valueRange = 100f..2_000f,
        )
        Text("Leq window ${settings.windowMs} ms")
        Slider(
            value = settings.windowMs.toFloat(),
            onValueChange = { value -> viewModel.update { it.copy(windowMs = value.roundToInt().toLong()) } },
            valueRange = 250f..5_000f,
        )
        Text("After a manual change")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                viewModel.update { it.copy(config = it.config.copy(overrideBehavior = OverrideBehavior.PAUSE_UNTIL_RESUME)) }
            }) { Text("Stay paused") }
            OutlinedButton(onClick = {
                viewModel.update { it.copy(config = it.config.copy(overrideBehavior = OverrideBehavior.RESUME_AFTER_DELAY)) }
            }) { Text("Resume later") }
        }
        Text("Resume delay ${config.overrideResumeDelayMs / 1000} s · behavior ${config.overrideBehavior}")
        Slider(
            value = config.overrideResumeDelayMs.toFloat(),
            onValueChange = { value ->
                viewModel.update { it.copy(config = it.config.copy(overrideResumeDelayMs = value.roundToInt().toLong())) }
            },
            valueRange = 0f..300_000f,
        )
        Text("Stale microphone window ${config.staleAfterMs / 1000} s")
        Text("Microphone source: ${audioSourceLabel(settings.audioSource)}")
        Text("Auto skips Unprocessed unless this phone reports support, then falls back if the input stays silent.", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MicSourcePreference.entries.forEach { choice ->
                OutlinedButton(onClick = { viewModel.update { it.copy(audioSource = choice) } }) {
                    Text(audioSourceLabel(choice))
                }
            }
        }
        Text("Adaptive ANC for Soundcore Liberty 4 Pro (A3954) runs on this Android phone. It does not use a cloud service, account, or analytics. There is no iOS version.")
    }
}

@Composable
fun ProfilesScreen(viewModel: RepoViewModel = viewModel()) {
    val clipboard = LocalClipboardManager.current
    val settings by viewModel.settings.collectAsState()
    var profiles by remember { mutableStateOf(viewModel.container.profiles.all()) }
    var importText by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Active profile: ${settings.activeProfileId}")
        profiles.forEach { profile ->
            Column {
                Text("${profile.name}${if (profile.builtin) "" else " · custom"}")
                Text(
                    "On ${profile.config.ancActivationThresholdDba} / off ${profile.config.ancDeactivationThresholdDba} · ANC ${profile.config.ancLevel} · transparency ${profile.config.transparencyLevel}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        viewModel.update { it.copy(config = profile.config, activeProfileId = profile.id) }
                        message = "Applied ${profile.name}"
                    }) { Text("Apply") }
                    OutlinedButton(onClick = {
                        viewModel.container.profiles.save(
                            profile.copy(config = settings.config, builtin = profile.builtin),
                        )
                        profiles = viewModel.container.profiles.all()
                        message = "Saved current settings into ${profile.name}"
                    }) { Text("Overwrite") }
                }
            }
        }
        OutlinedButton(onClick = {
            val created = AncProfile(
                id = "custom-${System.currentTimeMillis()}",
                name = "Custom ${profiles.size + 1}",
                builtin = false,
                config = settings.config,
            )
            viewModel.container.profiles.save(created)
            profiles = viewModel.container.profiles.all()
        }) { Text("Save as new profile") }
        Button(onClick = { clipboard.setText(AnnotatedString(viewModel.container.profiles.exportJson())) }) {
            Text("Copy JSON")
        }
        OutlinedTextField(
            value = importText,
            onValueChange = { importText = it },
            label = { Text("Import JSON") },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(onClick = {
            try {
                viewModel.container.profiles.importJson(importText)
                profiles = viewModel.container.profiles.all()
                message = "Imported ${profiles.size} profiles"
            } catch (error: Exception) {
                message = error.message ?: "Import failed"
            }
        }) { Text("Import") }
        if (message.isNotEmpty()) Text(message)
    }
}

@Composable
fun SimulationScreen() {
    val clock = remember { ManualMonotonicClock() }
    val engine = remember { AdaptiveAncEngine(clock) }
    var dba by remember { mutableStateOf(60f) }
    var config by remember { mutableStateOf(EngineConfig()) }
    var status by remember { mutableStateOf("Move the slider. Nothing is sent to earbuds.") }
    var mode by remember { mutableStateOf<DesiredMode?>(DesiredMode.Normal) }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DisclaimerBanner()
        Text("Simulation uses the Liberty 4 Pro (A3954) engine and does not open Bluetooth or the microphone.")
        Text("Simulated ${dba.roundToInt()} dBA est.")
        Slider(value = dba, onValueChange = { dba = it }, valueRange = 30f..100f)
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text("Progressive")
            Switch(checked = config.progressiveEnabled, onCheckedChange = { config = config.copy(progressiveEnabled = it) })
        }
        Button(onClick = {
            clock.advance(250)
            val decision = engine.evaluate(
                measurement = NoiseSample(dba.toDouble(), clock.nowMs()),
                nowMs = clock.nowMs(),
                deviceMode = mode,
                config = config,
            )
            if (decision.status == EngineStatus.APPLY && decision.target != null) {
                engine.noteAttempt(clock.nowMs())
                engine.noteApplied(decision.target, clock.nowMs(), config.progressiveBands)
                mode = decision.target
            }
            status = "${decision.status}: ${decision.reason}. Mode ${mode.label()}"
        }) { Text("Step 250 ms") }
        Button(onClick = {
            clock.advance(3_000)
            val decision = engine.evaluate(
                NoiseSample(dba.toDouble(), clock.nowMs()),
                clock.nowMs(),
                mode,
                config,
            )
            if (decision.status == EngineStatus.APPLY && decision.target != null) {
                engine.noteApplied(decision.target, clock.nowMs(), config.progressiveBands)
                mode = decision.target
            }
            status = "${decision.status}: ${decision.reason}. Mode ${mode.label()}"
        }) { Text("Step 3 s") }
        Text(status)
    }
}

private fun audioSourceLabel(preference: MicSourcePreference): String = when (preference) {
    MicSourcePreference.AUTO -> "Auto"
    MicSourcePreference.MIC -> "Standard mic"
    MicSourcePreference.VOICE_RECOGNITION -> "Voice recognition"
    MicSourcePreference.UNPROCESSED -> "Unprocessed"
}

private fun DesiredMode?.label(): String = when (this) {
    is DesiredMode.Anc -> "ANC $level"
    is DesiredMode.Transparency -> "Transparency $level"
    DesiredMode.Normal -> "Normal"
    null -> "unknown"
}
