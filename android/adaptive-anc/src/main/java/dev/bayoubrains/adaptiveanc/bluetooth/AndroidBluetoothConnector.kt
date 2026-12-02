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
 * devices over BLE. UUIDs the phone already listed are tried first (vendor
 * `0cf12d31` before standard SPP). Unadvertised fallbacks come after that.
 */
class AndroidBluetoothConnector(
    context: Context,
    private val trace: (String) -> Unit = {},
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
        val devices = bonded.map { device ->
            val name = device.name?.takeIf { it.isNotBlank() } ?: "Unnamed device"
            PairedDevice(
                name = name,
                address = device.address,
                likelyLiberty4Pro = ExistingSoundcoreProtocolAdapter.looksLikeLiberty4ProName(name),
            )
        }.sortedByDescending { it.likelyLiberty4Pro }
        val matched = devices.filter { device ->
            ExistingSoundcoreProtocolAdapter.matchesSoundcoreName(device.name)
        }
        trace(
            "bonded devices matched: " + if (matched.isEmpty()) {
                "none"
            } else {
                matched.joinToString { it.name }
            },
        )
        devices
    }

    @SuppressLint("MissingPermission")
    override suspend fun connect(device: PairedDevice): SoundcoreTransport = withContext(Dispatchers.IO) {
        trace("connect ${device.name}")
        val remote = adapter?.getRemoteDevice(device.address)
            ?: throw IOException("Bluetooth is off")
        val advertised = try {
            remote.uuids?.map { it.uuid }.orEmpty()
        } catch (_: SecurityException) {
            emptyList()
        }
        trace(
            "SDP uuids: " + if (advertised.isEmpty()) {
                "none cached"
            } else {
                advertised.joinToString { it.toString() }
            },
        )
        var last: Exception? = null
        for (attempt in socketAttempts(advertised)) {
            val mode = if (attempt.insecure) "insecure" else "secure"
            trace("RFCOMM try $mode ${attempt.uuid}")
            val socket = try {
                if (attempt.insecure) {
                    remote.createInsecureRfcommSocketToServiceRecord(attempt.uuid)
                } else {
                    remote.createRfcommSocketToServiceRecord(attempt.uuid)
                }
            } catch (error: SecurityException) {
                trace("RFCOMM permission missing")
                throw IOException("Bluetooth connect permission is missing", error)
            } catch (error: Exception) {
                trace("RFCOMM $mode ${attempt.uuid} create failed: ${error.javaClass.simpleName}")
                last = error
                continue
            }
            try {
                adapter?.cancelDiscovery()
                socket.connect()
                trace("RFCOMM open $mode ${attempt.uuid}")
                return@withContext AndroidRfcommTransport(socket, attempt.uuid.toString())
            } catch (error: Exception) {
                trace("RFCOMM $mode ${attempt.uuid} failed: ${error.javaClass.simpleName}")
                last = error
                runCatching { socket.close() }
            }
        }
        throw last ?: IOException("No RFCOMM service accepted the connection")
    }

    private fun socketAttempts(advertised: List<UUID>): List<SocketAttempt> {
        val ordered = ExistingSoundcoreProtocolAdapter.rfcommUuidOrder(advertised.map { it.toString() })
        return ordered.flatMap { uuid ->
            val parsed = UUID.fromString(uuid)
            listOf(SocketAttempt(parsed, insecure = false), SocketAttempt(parsed, insecure = true))
        }
    }

    private data class SocketAttempt(val uuid: UUID, val insecure: Boolean)
}

class AndroidRfcommTransport(
    private val socket: BluetoothSocket,
    override val serviceUuid: String,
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
