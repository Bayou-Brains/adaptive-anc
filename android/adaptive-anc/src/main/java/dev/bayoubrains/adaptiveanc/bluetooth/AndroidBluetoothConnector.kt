/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import dev.bayoubrains.adaptiveanc.protocol.ExistingSoundcoreProtocolAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

/**
 * Classic RFCOMM only. OpenSCQ30 explicitly does not connect to Soundcore
 * devices over BLE. UUIDs tried, in order: advertised vendor UUIDs, the A3954
 * faker UUID from `a3954.toml`, then the standard SPP UUID.
 */
class AndroidBluetoothConnector(
    context: Context,
) : BluetoothConnector {
    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    @SuppressLint("MissingPermission")
    override suspend fun pairedDevices(): List<PairedDevice> = withContext(Dispatchers.IO) {
        val bonded = try {
            adapter?.bondedDevices.orEmpty()
        } catch (_: SecurityException) {
            emptySet()
        }
        bonded.map { device ->
            val name = device.name ?: device.address
            PairedDevice(
                name = name,
                address = device.address,
                likelyLiberty4Pro = ExistingSoundcoreProtocolAdapter.looksLikeLiberty4ProName(name),
            )
        }.sortedByDescending { it.likelyLiberty4Pro }
    }

    @SuppressLint("MissingPermission")
    override suspend fun connect(device: PairedDevice): SoundcoreTransport = withContext(Dispatchers.IO) {
        val remote = adapter?.getRemoteDevice(device.address)
            ?: throw IOException("Bluetooth is off")
        var last: Exception? = null
        for (uuid in candidateUuids(remote)) {
            val socket = try {
                remote.createRfcommSocketToServiceRecord(uuid)
            } catch (error: SecurityException) {
                throw IOException("Bluetooth connect permission is missing", error)
            }
            try {
                adapter?.cancelDiscovery()
                socket.connect()
                return@withContext AndroidRfcommTransport(socket)
            } catch (error: Exception) {
                last = error
                runCatching { socket.close() }
            }
        }
        throw last ?: IOException("No RFCOMM service accepted the connection")
    }

    @SuppressLint("MissingPermission")
    private fun candidateUuids(device: BluetoothDevice): List<UUID> {
        val advertised = try {
            device.uuids?.map { it.uuid }?.filter { uuid ->
                ExistingSoundcoreProtocolAdapter.isVendorRfcommUuid(uuid.toString())
            }.orEmpty()
        } catch (_: SecurityException) {
            emptyList()
        }
        return (advertised + UUID.fromString(ExistingSoundcoreProtocolAdapter.A3954_FAKER_VENDOR_UUID) +
            UUID.fromString(ExistingSoundcoreProtocolAdapter.STANDARD_SPP_UUID)).distinct()
    }
}

class AndroidRfcommTransport(
    private val socket: BluetoothSocket,
) : SoundcoreTransport {
    private val incomingChannel = Channel<ByteArray>(capacity = Channel.UNLIMITED)
    override val incoming: Flow<ByteArray> = incomingChannel.receiveAsFlow()

    private val connectedState = MutableStateFlow(true)
    override val connected: StateFlow<Boolean> = connectedState.asStateFlow()

    private val reader = Thread({
        val input = socket.inputStream
        val buffer = ByteArray(1024)
        try {
            while (!Thread.currentThread().isInterrupted) {
                val count = input.read(buffer)
                if (count < 0) break
                incomingChannel.trySend(buffer.copyOf(count))
            }
        } catch (_: Exception) {
            // Closed or the link dropped. The state change below is the signal.
        } finally {
            connectedState.value = false
            incomingChannel.close()
        }
    }, "a3954-rfcomm")

    init {
        reader.isDaemon = true
        reader.start()
    }

    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        if (!connectedState.value) throw IOException("RFCOMM link is closed")
        socket.outputStream.write(bytes)
        socket.outputStream.flush()
    }

    override fun close() {
        connectedState.value = false
        reader.interrupt()
        runCatching { socket.close() }
        incomingChannel.close()
    }
}
