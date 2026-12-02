/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc

import dev.bayoubrains.adaptiveanc.bluetooth.BluetoothCommandQueue
import dev.bayoubrains.adaptiveanc.bluetooth.BluetoothConnectionManager
import dev.bayoubrains.adaptiveanc.bluetooth.BluetoothConnector
import dev.bayoubrains.adaptiveanc.bluetooth.CommandOutcome
import dev.bayoubrains.adaptiveanc.bluetooth.ConnectionStatus
import dev.bayoubrains.adaptiveanc.bluetooth.EarbudController
import dev.bayoubrains.adaptiveanc.bluetooth.PairedDevice
import dev.bayoubrains.adaptiveanc.bluetooth.ReconnectConfig
import dev.bayoubrains.adaptiveanc.bluetooth.SoundcoreTransport
import dev.bayoubrains.adaptiveanc.data.AncProfile
import dev.bayoubrains.adaptiveanc.data.ProfileCodec
import dev.bayoubrains.adaptiveanc.data.ProfileRepository
import dev.bayoubrains.adaptiveanc.engine.AdaptiveAncEngine
import dev.bayoubrains.adaptiveanc.engine.EngineConfig
import dev.bayoubrains.adaptiveanc.engine.EngineStatus
import dev.bayoubrains.adaptiveanc.engine.ManualMonotonicClock
import dev.bayoubrains.adaptiveanc.engine.NoiseSample
import dev.bayoubrains.adaptiveanc.protocol.A3954StateLayout
import dev.bayoubrains.adaptiveanc.protocol.Command
import dev.bayoubrains.adaptiveanc.protocol.DesiredMode
import dev.bayoubrains.adaptiveanc.protocol.ExistingSoundcoreProtocolAdapter
import dev.bayoubrains.adaptiveanc.protocol.SoundcorePacketCodec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class EarbudControllerTest {
    @Test
    fun duplicateSelectionIsNotWritten() = runTest {
        val transport = FakeTransport()
        val controller = EarbudController()
        controller.attach(transport, this)
        transport.emit(statePacket(ambient = 0, slider = 11))
        testScheduler.advanceUntilIdle()
        val outcome = controller.setDesired(DesiredMode.Anc(10))
        assertEquals(CommandOutcome.SUPPRESSED_DUPLICATE, outcome)
        assertTrue(transport.written.isEmpty())
        controller.detach()
    }

    @Test
    fun setIsAckedAndConfirmedFromDeviceState() = runTest {
        val transport = FakeTransport()
        transport.responder = { bytes ->
            val command = Command(bytes[5].toInt() and 0xFF, bytes[6].toInt() and 0xFF)
            when (command) {
                ExistingSoundcoreProtocolAdapter.SET_SOUND_MODE -> {
                    transport.emit(SoundcorePacketCodec.encodeInbound(command, byteArrayOf()))
                    val body = bytes.copyOfRange(9, bytes.size - 1)
                    transport.emit(statePacket(body[0].toInt() and 0xFF, body[1].toInt() and 0xFF))
                }
                ExistingSoundcoreProtocolAdapter.REQUEST_STATE -> {
                    transport.emit(statePacket(ambient = 0, slider = 9))
                }
            }
        }
        val controller = EarbudController()
        controller.attach(transport, this)
        val outcome = controller.setDesired(DesiredMode.Anc(8))
        assertEquals(CommandOutcome.CONFIRMED, outcome)
        assertEquals(DesiredMode.Anc(8), controller.confirmedMode()?.desiredOrNull())
        assertTrue(transport.written.size >= 2)
        controller.detach()
    }

    @Test
    fun disconnectedControllerDoesNotWrite() = runTest {
        val controller = EarbudController()
        val outcome = controller.setDesired(DesiredMode.Normal)
        assertEquals(CommandOutcome.DISCONNECTED, outcome)

        val transport = FakeTransport(connected = false)
        controller.attach(transport, this)
        assertEquals(CommandOutcome.DISCONNECTED, controller.setDesired(DesiredMode.Anc(10)))
        assertTrue(transport.written.isEmpty())
        controller.detach()
    }

    @Test
    fun unsolicitedSoundModeIsAManualChange() = runTest {
        val transport = FakeTransport()
        val controller = EarbudController()
        controller.attach(transport, this)
        val seen = mutableListOf<String>()
        val collect = launch { controller.manualChanges.collect { seen += it.mode.displayLabel() } }
        transport.emit(statePacket(ambient = 2, slider = 6))
        testScheduler.advanceUntilIdle()
        transport.emit(
            SoundcorePacketCodec.encodeInbound(
                ExistingSoundcoreProtocolAdapter.SOUND_MODE_NOTIFY,
                byteArrayOf(0, 11, 0, 0),
            ),
        )
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("ANC 10"), seen)
        collect.cancel()
        controller.detach()
    }

    @Test
    fun cleanWriteWithoutAckUpdatesModeAndDoesNotRepeat() = runTest {
        val transport = FakeTransport()
        val lines = mutableListOf<String>()
        val controller = EarbudController(soundModeAckTimeoutMs = 400, trace = { lines += it })
        controller.attach(transport, this)
        transport.emit(byteArrayOf(0x00, 0x11, 0x22))
        testScheduler.advanceUntilIdle()
        assertTrue(lines.any { it.startsWith("RX unexpected header") && it.contains("00 11 22") })

        val outcome = controller.setDesired(DesiredMode.Anc(10))
        assertEquals(CommandOutcome.OPTIMISTIC, outcome)
        assertEquals(DesiredMode.Anc(10), controller.confirmedMode()?.desiredOrNull())
        assertEquals(1, transport.written.size)

        val engine = AdaptiveAncEngine(ManualMonotonicClock())
        val config = EngineConfig(
            ancActivationThresholdDba = 17,
            ancDeactivationThresholdDba = 10,
            activationDelayMs = 0,
            deactivationDelayMs = 0,
            minimumSwitchIntervalMs = 2_000,
        )
        engine.noteApplied(DesiredMode.Anc(10), 0)
        val again = engine.evaluate(
            NoiseSample(42.0, 2_100),
            2_100,
            controller.confirmedMode()?.desiredOrNull(),
            config,
        )
        assertEquals(EngineStatus.HOLDING, again.status)
        assertNull(again.target)
        assertEquals(1, transport.written.size)

        val quiet = engine.evaluate(
            NoiseSample(8.0, 5_000),
            5_000,
            controller.confirmedMode()?.desiredOrNull(),
            config,
        )
        assertEquals(EngineStatus.APPLY, quiet.status)
        assertEquals(DesiredMode.Transparency(3), quiet.target)
        assertEquals(CommandOutcome.OPTIMISTIC, controller.setDesired(quiet.target!!))
        assertEquals(DesiredMode.Transparency(3), controller.confirmedMode()?.desiredOrNull())
        assertEquals(2, transport.written.size)

        transport.emit(
            SoundcorePacketCodec.encodeInbound(
                ExistingSoundcoreProtocolAdapter.SOUND_MODE_NOTIFY,
                byteArrayOf(2, 6, 0, 0),
            ),
        )
        testScheduler.advanceUntilIdle()
        assertEquals(DesiredMode.Normal, controller.confirmedMode()?.desiredOrNull())
        controller.detach()
    }

    @Test
    fun writeFailureLeavesTheModeUnset() = runTest {
        val transport = FakeTransport()
        transport.failWrites = true
        val controller = EarbudController(soundModeAckTimeoutMs = 50)
        controller.attach(transport, this)
        assertEquals(CommandOutcome.WRITE_FAILED, controller.setDesired(DesiredMode.Anc(10)))
        assertEquals(null, controller.confirmedMode())
        assertTrue(transport.written.isEmpty())
        controller.detach()
    }
}

class BluetoothConnectionManagerTest {
    @Test
    fun retriesWithBackoffThenConnects() = runTest {
        val connector = FakeConnector(failuresBeforeSuccess = 2)
        val manager = BluetoothConnectionManager(
            connector,
            this,
            ReconnectConfig(maxAttempts = 5, initialBackoffMs = 500, maxBackoffMs = 8_000, connectTimeoutMs = 1_000),
        )
        manager.connect(PairedDevice("Soundcore Liberty 4 Pro", "00:11:22:33:44:55", true))
        testScheduler.advanceUntilIdle()
        assertTrue(manager.status.value is ConnectionStatus.Connected)
        assertEquals(3, connector.attempts)
        manager.disconnect()
    }

    @Test
    fun connectionTimeoutCountsAsAFailedAttempt() = runTest {
        val manager = BluetoothConnectionManager(
            HangConnector(),
            this,
            ReconnectConfig(maxAttempts = 1, initialBackoffMs = 10, maxBackoffMs = 10, connectTimeoutMs = 100),
        )
        manager.connect(PairedDevice("Soundcore Liberty 4 Pro", "00:00:00:00:00:01", true))
        testScheduler.advanceUntilIdle()
        assertTrue(manager.status.value is ConnectionStatus.Failed)
    }

    @Test
    fun dropStartsAnotherAttempt() = runTest {
        val connector = FakeConnector(failuresBeforeSuccess = 0)
        val manager = BluetoothConnectionManager(
            connector,
            this,
            ReconnectConfig(maxAttempts = 3, initialBackoffMs = 100, maxBackoffMs = 100, connectTimeoutMs = 1_000),
        )
        val device = PairedDevice("A3954", "AA:BB:CC:DD:EE:FF", true)
        manager.connect(device)
        testScheduler.advanceUntilIdle()
        assertTrue(manager.status.value is ConnectionStatus.Connected)
        connector.active!!.setConnected(false)
        testScheduler.advanceUntilIdle()
        assertTrue(manager.status.value is ConnectionStatus.Connected)
        assertEquals(2, connector.attempts)
        manager.disconnect()
    }
}

class CommandQueueTest {
    @Test
    fun commandsDoNotOverlap() = runTest {
        val queue = BluetoothCommandQueue()
        var inFlight = 0
        var maxInFlight = 0
        val jobs = List(4) {
            launch {
                queue.submit {
                    inFlight += 1
                    if (inFlight > maxInFlight) maxInFlight = inFlight
                    delay(50)
                    inFlight -= 1
                }
            }
        }
        jobs.forEach { it.join() }
        assertEquals(1, maxInFlight)
    }
}

class ProfileCodecTest {
    @Test
    fun jsonRoundTripKeepsThresholds() {
        var stored: String? = null
        val repository = ProfileRepository(loadText = { stored }, saveText = { stored = it })
        val office = repository.find("office")!!
        assertEquals(70, office.config.ancActivationThresholdDba)
        repository.save(office.copy(config = office.config.copy(ancLevel = 7)))
        val again = ProfileCodec.decode(stored!!).first { it.id == "office" }
        assertEquals(7, again.config.ancLevel)
        val imported = ProfileRepository(loadText = { stored }, saveText = { stored = it })
        assertEquals(7, imported.find("office")?.config?.ancLevel)
    }

    @Test
    fun invalidImportIsRejected() {
        val bad = ProfileCodec.encode(
            listOf(AncProfile("x", "Broken", false, dev.bayoubrains.adaptiveanc.engine.EngineConfig(ancLevel = 4))),
        )
        try {
            ProfileCodec.decode(bad)
            throw AssertionError("expected invalid profile")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message!!.contains("ANC"))
        }
    }
}

private class FakeTransport(connected: Boolean = true) : SoundcoreTransport {
    private val incomingChannel = Channel<ByteArray>(Channel.UNLIMITED)
    override val incoming = incomingChannel.receiveAsFlow()
    private val connectedState = MutableStateFlow(connected)
    override val serviceUuid: String = "test-uuid"
    override val connected: StateFlow<Boolean> = connectedState.asStateFlow()
    val written = mutableListOf<ByteArray>()
    var responder: (suspend (ByteArray) -> Unit)? = null
    var failWrites = false

    override suspend fun write(bytes: ByteArray) {
        if (!connectedState.value) throw IOException("closed")
        if (failWrites) throw IOException("write failed")
        written += bytes.copyOf()
        responder?.invoke(bytes)
    }

    override fun close() {
        connectedState.value = false
    }

    fun emit(bytes: ByteArray) {
        incomingChannel.trySend(bytes)
    }

    fun setConnected(value: Boolean) {
        connectedState.value = value
    }
}

private class FakeConnector(private val failuresBeforeSuccess: Int) : BluetoothConnector {
    var attempts = 0
    var active: FakeTransport? = null
    override suspend fun pairedDevices(): List<PairedDevice> =
        listOf(PairedDevice("Soundcore Liberty 4 Pro", "00:11:22:33:44:55", true))

    override suspend fun connect(device: PairedDevice): SoundcoreTransport {
        attempts += 1
        if (attempts <= failuresBeforeSuccess) throw IOException("fail")
        return FakeTransport().also { active = it }
    }
}

private class HangConnector : BluetoothConnector {
    override suspend fun pairedDevices() = emptyList<PairedDevice>()
    override suspend fun connect(device: PairedDevice): SoundcoreTransport {
        suspendCancellableCoroutine<Nothing> { }
    }
}

private fun statePacket(ambient: Int, slider: Int): ByteArray {
    val body = KNOWN_STATE_BODY.copyOf()
    body[A3954StateLayout.SOUND_MODE] = ambient.toByte()
    body[A3954StateLayout.SOUND_MODE + 1] = slider.toByte()
    return SoundcorePacketCodec.encodeInbound(ExistingSoundcoreProtocolAdapter.REQUEST_STATE, body)
}

@Suppress("unused")
private val keepDeferred = CompletableDeferred<Unit>()
