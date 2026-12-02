/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.bluetooth

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

data class PairedDevice(
    val name: String,
    val address: String,
    val likelyLiberty4Pro: Boolean,
)

interface SoundcoreTransport {
    val serviceUuid: String
    val incoming: Flow<ByteArray>
    val connected: StateFlow<Boolean>
    suspend fun write(bytes: ByteArray)
    fun close()
}

interface BluetoothConnector {
    suspend fun pairedDevices(): List<PairedDevice>
    suspend fun connect(device: PairedDevice): SoundcoreTransport
}

data class ReconnectConfig(
    val maxAttempts: Int = 5,
    val initialBackoffMs: Long = 500,
    val maxBackoffMs: Long = 8_000,
    val connectTimeoutMs: Long = 10_000,
)
