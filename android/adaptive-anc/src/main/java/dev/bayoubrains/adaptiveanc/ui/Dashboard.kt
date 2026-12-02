/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.ui

import android.Manifest
import android.app.Application
import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.bayoubrains.adaptiveanc.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.rememberMultiplePermissionsState
import dev.bayoubrains.adaptiveanc.AdaptiveAncApplication
import dev.bayoubrains.adaptiveanc.bluetooth.CommandOutcome
import dev.bayoubrains.adaptiveanc.bluetooth.ConnectionStatus
import dev.bayoubrains.adaptiveanc.bluetooth.PairedDevice
import dev.bayoubrains.adaptiveanc.data.AppSettings
import dev.bayoubrains.adaptiveanc.engine.AutoInputs
import dev.bayoubrains.adaptiveanc.engine.EngineConfig
import dev.bayoubrains.adaptiveanc.engine.describeAuto
import dev.bayoubrains.adaptiveanc.protocol.DesiredMode
import dev.bayoubrains.adaptiveanc.protocol.ExistingSoundcoreProtocolAdapter
import dev.bayoubrains.adaptiveanc.service.MonitoringForegroundService
import dev.bayoubrains.adaptiveanc.session.formatDba
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

class DashboardViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as AdaptiveAncApplication).container
    val settings: StateFlow<AppSettings> = container.settings.settings.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        AppSettings(),
    )
    val session = container.session.ui
    val connection = container.bluetooth.status
    val snapshot = container.earbuds.snapshot
    val devices = MutableStateFlow<List<PairedDevice>>(emptyList())
    val manualFeedback = MutableStateFlow("")

    fun refreshDevices() {
        viewModelScope.launch {
            devices.value = runCatching { container.bluetooth.pairedDevices() }.getOrDefault(emptyList())
        }
    }

    fun connect(device: PairedDevice) {
        viewModelScope.launch {
            container.diagnostics.info("bluetooth", "Connect tapped for ${device.name}")
            container.settings.update { it.copy(lastDeviceAddress = device.address) }
            container.bluetooth.connect(device)
        }
    }

    fun connectPreferred() {
        viewModelScope.launch {
            val listed = runCatching { container.bluetooth.pairedDevices() }.getOrDefault(emptyList())
            devices.value = listed
            val target = listed.firstOrNull { it.likelyLiberty4Pro }
            if (target == null) {
                manualFeedback.value = "No paired Liberty 4 Pro. Pair soundcore Liberty 4 Pro, then tap Connect."
                return@launch
            }
            connect(target)
        }
    }

    fun disconnect() {
        container.diagnostics.info("bluetooth", "Disconnect tapped")
        container.bluetooth.disconnect()
    }

    fun updateConfig(transform: (EngineConfig) -> EngineConfig) {
        viewModelScope.launch {
            container.settings.update { current ->
                val next = transform(current.config)
                if (next.validationError() != null) current else current.copy(config = next)
            }
        }
    }

    fun manual(mode: DesiredMode) {
        viewModelScope.launch {
            val label = manualLabel(mode)
            if (container.bluetooth.status.value !is ConnectionStatus.Connected) {
                val listed = runCatching { container.bluetooth.pairedDevices() }.getOrDefault(emptyList())
                devices.value = listed
                val target = listed.firstOrNull { it.likelyLiberty4Pro }
                if (target == null) {
                    manualFeedback.value = "Not connected — tap Connect above first"
                    container.diagnostics.info("command", "Manual $label: not connected")
                    return@launch
                }
                manualFeedback.value = "Connecting..."
                container.bluetooth.connect(target)
                val reached = withTimeoutOrNull(12_000) {
                    container.bluetooth.status.first { status ->
                        status is ConnectionStatus.Connected || status is ConnectionStatus.Failed
                    }
                }
                if (reached !is ConnectionStatus.Connected) {
                    manualFeedback.value = "Not connected — tap Connect above first"
                    return@launch
                }
            }
            manualFeedback.value = "Sending $label"
            val outcome = container.session.sendManual(mode)
            manualFeedback.value = if (outcome == CommandOutcome.DISCONNECTED) {
                "Not connected — tap Connect above first"
            } else {
                "Sent $label"
            }
        }
    }

    fun pause() = container.session.pauseAutomation()
    fun resume() = container.session.resumeAutomation()
    fun resumeAuto() = container.session.resumeAuto()

    fun stopMonitoring(context: Context) {
        container.session.stop()
        MonitoringForegroundService.stop(context)
    }

    private fun manualLabel(mode: DesiredMode): String = when (mode) {
        is DesiredMode.Anc -> "ANC (level ${mode.level})"
        is DesiredMode.Transparency -> "Transparency (level ${mode.level})"
        DesiredMode.Normal -> "Normal"
    }

    fun notePermissions(granted: Boolean, missing: List<String>) {
        if (granted) {
            container.diagnostics.info("permission", "Start monitoring tapped. Required permissions are granted.")
        } else {
            container.diagnostics.warn("permission", "Start monitoring blocked. Missing ${missing.joinToString()}.")
        }
    }
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun DashboardScreen(viewModel: DashboardViewModel = viewModel()) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val session by viewModel.session.collectAsState()
    val connection by viewModel.connection.collectAsState()
    val snapshot by viewModel.snapshot.collectAsState()
    val devices by viewModel.devices.collectAsState()
    val manualFeedback by viewModel.manualFeedback.collectAsState()
    val config = settings.config
    val permissions = rememberMultiplePermissionsState(monitoringPermissions())
    var showAllBonded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { viewModel.refreshDevices() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DisclaimerBanner()
        Text(stringResource(R.string.product_model), style = MaterialTheme.typography.headlineSmall)
        Text(
            "Android only. This screen controls a Liberty 4 Pro (A3954), identified by name and then by serial prefix 3954.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text("Liberty 4 Pro connection", style = MaterialTheme.typography.titleMedium)
        Text(connectionLabel(connection, snapshot?.serialNumber), style = MaterialTheme.typography.bodyMedium)
        val battery = snapshot?.battery
        Text(
            "L ${battery?.leftPercent?.let { "$it%" } ?: "—"}  " +
                "R ${battery?.rightPercent?.let { "$it%" } ?: "—"}  " +
                "Case ${battery?.caseLevelOutOf10?.let { "$it/10" } ?: "—"}",
        )
        val connected = connection is ConnectionStatus.Connected
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                if (connected) viewModel.disconnect() else viewModel.connectPreferred()
            }) { Text(if (connected) "Disconnect" else "Connect") }
            OutlinedButton(onClick = {
                showAllBonded = !showAllBonded
                viewModel.refreshDevices()
            }) { Text(if (showAllBonded) "Soundcore only" else "All bonded devices") }
        }
        val listed = if (showAllBonded) {
            devices
        } else {
            devices.filter { ExistingSoundcoreProtocolAdapter.matchesSoundcoreName(it.name) }
        }
        if (devices.isEmpty()) {
            Text("No paired Bluetooth devices. Pair the Soundcore Liberty 4 Pro in system settings.")
        } else if (listed.isEmpty()) {
            Text("No bonded device is named Liberty 4 Pro or Soundcore. Use All bonded devices to pick one.")
        }
        listed.forEach { device ->
            val tag = when {
                device.likelyLiberty4Pro -> "Liberty 4 Pro (A3954)"
                ExistingSoundcoreProtocolAdapter.matchesSoundcoreName(device.name) -> "Soundcore"
                else -> "Bonded"
            }
            OutlinedButton(
                onClick = { viewModel.connect(device) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("${device.name} · $tag") }
        }
        val dba = session.estimatedDba
        Text(
            text = dba?.let { formatDba(it) } ?: "—",
            fontSize = 72.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            if (session.calibrated) "Estimated dBA" else "Estimated dBA (uncalibrated)",
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            "Peak ${session.peakDbfs?.let { "${"%.0f".format(it)} dBFS" } ?: "—"} · ${session.microphone.ifBlank { "mic idle" }}",
        )
        if (session.clipped) Text("Microphone is clipping. The estimate is unreliable.", color = MaterialTheme.colorScheme.error)
        NoiseMeter(dba = dba, activation = config.ancActivationThresholdDba, deactivation = config.ancDeactivationThresholdDba)
        Text("Sound mode: ${snapshot?.soundMode?.displayLabel() ?: session.modeLabel}")
        val auto = describeAuto(
            AutoInputs(
                connected = connected,
                monitoring = session.running,
                pausedByUser = session.userPaused,
                config = config,
                estimatedDba = session.estimatedDba,
                engineStatus = session.engineStatus,
                waitRemainingMs = session.waitRemainingMs,
                pendingMode = session.pendingMode,
                currentMode = snapshot?.soundMode?.desiredOrNull(),
                overrideRemainingMs = session.overrideRemainingMs,
            ),
        )
        Text("Auto status", style = MaterialTheme.typography.titleMedium)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(auto.line, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            if (auto.resumeOffered) {
                Button(onClick = viewModel::resumeAuto) { Text("Resume Auto") }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text("Automation")
            Switch(
                checked = config.automationEnabled,
                onCheckedChange = { enabled -> viewModel.updateConfig { it.copy(automationEnabled = enabled) } },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                if (permissions.allPermissionsGranted) {
                    viewModel.notePermissions(granted = true, missing = emptyList())
                    MonitoringForegroundService.start(context)
                } else {
                    viewModel.notePermissions(
                        granted = false,
                        missing = permissions.revokedPermissions.map { it.permission },
                    )
                    permissions.launchMultiplePermissionRequest()
                }
            }) { Text(if (session.running) "Monitoring" else "Start monitoring") }
            OutlinedButton(onClick = viewModel::pause) { Text("Pause") }
            OutlinedButton(onClick = viewModel::resume) { Text("Resume") }
            OutlinedButton(onClick = { viewModel.stopMonitoring(context) }) { Text("Stop") }
        }
        if (!permissions.allPermissionsGranted) {
            Text("Microphone, Bluetooth, and notification permission are required before monitoring can start.")
        }
        IntSlider(
            "ANC on at",
            config.ancActivationThresholdDba,
            EngineConfig.MIN_ANC_ON_DBA,
            EngineConfig.MAX_ANC_ON_DBA,
        ) { value ->
            viewModel.updateConfig { it.withActivationThreshold(value) }
        }
        IntSlider(
            "ANC off at",
            config.ancDeactivationThresholdDba,
            EngineConfig.MIN_ANC_OFF_DBA,
            EngineConfig.MAX_ANC_OFF_DBA,
        ) { value ->
            viewModel.updateConfig { it.withDeactivationThreshold(value) }
        }
        Text(
            "Off stays at least ${EngineConfig.MIN_THRESHOLD_GAP_DBA} dBA below on. Dragging one moves the other when they get too close.",
            style = MaterialTheme.typography.bodySmall,
        )
        IntSlider("ANC level", config.ancLevel, 6, 10) { value ->
            viewModel.updateConfig { it.copy(ancLevel = value) }
        }
        IntSlider("Transparency level", config.transparencyLevel, 1, 5) { value ->
            viewModel.updateConfig { it.copy(transparencyLevel = value) }
        }
        IntSlider("Activation delay ms", config.activationDelayMs.toInt(), 0, 3_000) { value ->
            viewModel.updateConfig { it.copy(activationDelayMs = value.toLong()) }
        }
        IntSlider("Deactivation delay ms", config.deactivationDelayMs.toInt(), 0, 30_000) { value ->
            viewModel.updateConfig { it.copy(deactivationDelayMs = value.toLong()) }
        }
        IntSlider(
            "Minimum switch interval s",
            (config.minimumSwitchIntervalMs / 1_000).toInt(),
            0,
            30,
        ) { seconds ->
            viewModel.updateConfig { it.copy(minimumSwitchIntervalMs = seconds * 1_000L) }
        }
        Text("Levels 6–10 are the five ANC steps on the wire (slider 7–11). They are not a dB reduction.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { viewModel.manual(DesiredMode.Anc(config.ancLevel)) }) { Text("ANC") }
            Button(onClick = { viewModel.manual(DesiredMode.Transparency(config.transparencyLevel)) }) { Text("Transparency") }
            Button(onClick = { viewModel.manual(DesiredMode.Normal) }) { Text("Normal") }
        }
        if (manualFeedback.isNotBlank()) {
            Text(manualFeedback, style = MaterialTheme.typography.bodyMedium)
        }
        config.validationError()?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun NoiseMeter(dba: Double?, activation: Int, deactivation: Int) {
    val fraction = ((dba ?: deactivation.toDouble()) / 110.0).coerceIn(0.0, 1.0).toFloat()
    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
    Text("Meter spans about 0–110 estimated dBA. On ${activation}, off ${deactivation}.")
}

@Composable
private fun IntSlider(label: String, value: Int, min: Int, max: Int, onChange: (Int) -> Unit) {
    Column {
        Text("$label: $value")
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt().coerceIn(min, max)) },
            valueRange = min.toFloat()..max.toFloat(),
            steps = if (max - min <= 21) (max - min - 1).coerceAtLeast(0) else 0,
        )
    }
}

private fun monitoringPermissions(): List<String> = buildList {
    add(Manifest.permission.RECORD_AUDIO)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        add(Manifest.permission.BLUETOOTH_CONNECT)
        add(Manifest.permission.BLUETOOTH_SCAN)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}

private fun connectionLabel(status: ConnectionStatus, serial: String?): String {
    val identity = when {
        serial == null -> "Serial not read yet"
        serial.startsWith("3954") -> "Serial prefix 3954"
        else -> "Serial does not start with 3954"
    }
    val state = when (status) {
        ConnectionStatus.Idle, ConnectionStatus.Disconnected -> "Disconnected"
        ConnectionStatus.Connecting -> "Connecting..."
        is ConnectionStatus.Connected -> "Connected (RFCOMM) ${status.serviceUuid}"
        is ConnectionStatus.Reconnecting -> "Connecting... attempt ${status.attempt}"
        is ConnectionStatus.Failed -> status.reason
    }
    return "$state. $identity"
}
