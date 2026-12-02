/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.ui

import android.Manifest
import android.app.Application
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
import dev.bayoubrains.adaptiveanc.bluetooth.ConnectionStatus
import dev.bayoubrains.adaptiveanc.bluetooth.PairedDevice
import dev.bayoubrains.adaptiveanc.data.AppSettings
import dev.bayoubrains.adaptiveanc.engine.EngineConfig
import dev.bayoubrains.adaptiveanc.protocol.DesiredMode
import dev.bayoubrains.adaptiveanc.service.MonitoringForegroundService
import dev.bayoubrains.adaptiveanc.session.formatDba
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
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

    fun refreshDevices() {
        viewModelScope.launch {
            devices.value = runCatching { container.bluetooth.pairedDevices() }.getOrDefault(emptyList())
        }
    }

    fun connect(device: PairedDevice) {
        viewModelScope.launch {
            container.settings.update { it.copy(lastDeviceAddress = device.address) }
            container.bluetooth.connect(device)
            container.diagnostics.log("bluetooth", "Connecting to ${device.name}")
        }
    }

    fun disconnect() {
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
        container.session.manual(mode)
    }

    fun pause() = container.session.pauseAutomation()
    fun resume() = container.session.resumeAutomation()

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
    val config = settings.config
    val permissions = rememberMultiplePermissionsState(monitoringPermissions())
    var showDevices by remember { mutableStateOf(false) }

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
        Text(connectionLabel(connection, snapshot?.serialNumber), style = MaterialTheme.typography.bodyMedium)
        val battery = snapshot?.battery
        Text(
            "L ${battery?.leftPercent?.let { "$it%" } ?: "—"}  " +
                "R ${battery?.rightPercent?.let { "$it%" } ?: "—"}  " +
                "Case ${battery?.caseLevelOutOf10?.let { "$it/10" } ?: "—"}",
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                viewModel.refreshDevices()
                showDevices = true
            }) { Text("Choose Liberty 4 Pro") }
            OutlinedButton(onClick = viewModel::disconnect) { Text("Disconnect") }
        }
        if (showDevices) {
            val libertyDevices = devices.filter { it.likelyLiberty4Pro }
            Text("Only paired devices named like Liberty 4 Pro or A3954 are listed. Other headphones are not controlled by this app.")
            if (devices.isEmpty()) {
                Text("No paired Bluetooth devices. Pair the Soundcore Liberty 4 Pro in system settings, then refresh.")
            } else if (libertyDevices.isEmpty()) {
                Text("None of the paired devices look like a Liberty 4 Pro (A3954). The Bluetooth name needs to include “Liberty 4 Pro” or “A3954”.")
            }
            libertyDevices.forEach { device ->
                OutlinedButton(
                    onClick = {
                        viewModel.connect(device)
                        showDevices = false
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "${device.name} · Liberty 4 Pro (A3954)",
                    )
                }
            }
        }
        val dba = session.estimatedDba
        Text(
            text = dba?.let { formatDba(it) } ?: "—",
            fontSize = 72.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            if (session.calibrated) "Estimated dBA, calibrated offset applied" else "Estimated dBA, uncalibrated",
            style = MaterialTheme.typography.titleMedium,
        )
        Text("Peak ${session.peakDba?.let { formatDba(it) } ?: "—"} · ${session.microphone.ifBlank { "mic idle" }}")
        if (session.clipped) Text("Microphone is clipping. The estimate is unreliable.", color = MaterialTheme.colorScheme.error)
        NoiseMeter(dba = dba, activation = config.ancActivationThresholdDba, deactivation = config.ancDeactivationThresholdDba)
        Text("Sound mode: ${snapshot?.soundMode?.displayLabel() ?: session.modeLabel}")
        Text(session.status, style = MaterialTheme.typography.bodySmall)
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
        }
        if (!permissions.allPermissionsGranted) {
            Text("Microphone, Bluetooth, and notification permission are required before monitoring can start.")
        }
        IntSlider("ANC on at", config.ancActivationThresholdDba, 45, 100) { value ->
            viewModel.updateConfig { it.copy(ancActivationThresholdDba = value) }
        }
        IntSlider("ANC off at", config.ancDeactivationThresholdDba, 30, 99) { value ->
            viewModel.updateConfig { it.copy(ancDeactivationThresholdDba = value) }
        }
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
        Text("Levels 6–10 are the five ANC steps on the wire (slider 7–11). They are not a dB reduction.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { viewModel.manual(DesiredMode.Anc(config.ancLevel)) }) { Text("ANC") }
            Button(onClick = { viewModel.manual(DesiredMode.Transparency(config.transparencyLevel)) }) { Text("Transparency") }
            Button(onClick = { viewModel.manual(DesiredMode.Normal) }) { Text("Normal") }
        }
        config.validationError()?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun NoiseMeter(dba: Double?, activation: Int, deactivation: Int) {
    val fraction = (((dba ?: deactivation.toDouble()) - 30.0) / 70.0).coerceIn(0.0, 1.0).toFloat()
    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
    Text("Meter spans about 30–100 estimated dBA. On ${activation}, off ${deactivation}.")
}

@Composable
private fun IntSlider(label: String, value: Int, min: Int, max: Int, onChange: (Int) -> Unit) {
    Column {
        Text("$label: $value")
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt().coerceIn(min, max)) },
            valueRange = min.toFloat()..max.toFloat(),
            steps = (max - min - 1).coerceIn(0, 20),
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
    return when (status) {
        ConnectionStatus.Idle -> "Not connected. $identity"
        ConnectionStatus.Connecting -> "Connecting. $identity"
        is ConnectionStatus.Connected -> "Connected to ${status.device.name}. $identity"
        is ConnectionStatus.Reconnecting -> "Reconnecting, attempt ${status.attempt}. $identity"
        is ConnectionStatus.Failed -> status.reason
        ConnectionStatus.Disconnected -> "Disconnected. $identity"
    }
}
