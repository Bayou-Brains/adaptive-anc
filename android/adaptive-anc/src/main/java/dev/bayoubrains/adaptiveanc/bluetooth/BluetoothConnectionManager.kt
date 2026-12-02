/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.bluetooth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

sealed interface ConnectionStatus {
    data object Idle : ConnectionStatus
    data object Connecting : ConnectionStatus
    data class Connected(val device: PairedDevice, val serviceUuid: String) : ConnectionStatus
    data class Reconnecting(val attempt: Int, val nextDelayMs: Long) : ConnectionStatus
    data class Failed(val reason: String) : ConnectionStatus
    data object Disconnected : ConnectionStatus
}

/**
 * Paired-device connect loop with a timeout and bounded exponential backoff.
 * It does not scan for unpaired devices and it does not touch firmware.
 */
class BluetoothConnectionManager(
    private val connector: BluetoothConnector,
    private val scope: CoroutineScope,
    private val config: ReconnectConfig = ReconnectConfig(),
) {
    private val statusState = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Idle)
    val status: StateFlow<ConnectionStatus> = statusState.asStateFlow()

    private val transportState = MutableStateFlow<SoundcoreTransport?>(null)
    val transport: StateFlow<SoundcoreTransport?> = transportState.asStateFlow()

    private var session: Job? = null

    fun connect(device: PairedDevice) {
        session?.cancel()
        transportState.value?.close()
        transportState.value = null
        session = scope.launch { runSession(device) }
    }

    suspend fun pairedDevices(): List<PairedDevice> = connector.pairedDevices()

    fun disconnect() {
        session?.cancel()
        session = null
        transportState.value?.close()
        transportState.value = null
        statusState.value = ConnectionStatus.Disconnected
    }

    private suspend fun runSession(device: PairedDevice) {
        var attempt = 0
        var backoff = config.initialBackoffMs
        var lastReason = "Could not open RFCOMM"
        while (attempt < config.maxAttempts) {
            attempt += 1
            statusState.value = ConnectionStatus.Connecting
            val opened = try {
                withTimeout(config.connectTimeoutMs) { connector.connect(device) }
            } catch (cancelled: CancellationException) {
                if (cancelled is TimeoutCancellationException) {
                    lastReason = "RFCOMM timed out"
                    null
                } else {
                    throw cancelled
                }
            } catch (error: Exception) {
                lastReason = error.message ?: error.javaClass.simpleName
                null
            }
            if (opened != null) {
                transportState.value = opened
                statusState.value = ConnectionStatus.Connected(device, opened.serviceUuid)
                attempt = 0
                backoff = config.initialBackoffMs
                try {
                    opened.connected.first { connected -> !connected }
                } catch (cancelled: CancellationException) {
                    opened.close()
                    throw cancelled
                }
                opened.close()
                transportState.value = null
            }
            if (attempt >= config.maxAttempts) {
                statusState.value = ConnectionStatus.Failed(lastReason)
                return
            }
            statusState.value = ConnectionStatus.Reconnecting(attempt, backoff)
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(config.maxBackoffMs)
        }
    }
}
