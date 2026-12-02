/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.bluetooth

import dev.bayoubrains.adaptiveanc.protocol.A3954Snapshot
import dev.bayoubrains.adaptiveanc.protocol.A3954SoundMode
import dev.bayoubrains.adaptiveanc.protocol.DesiredMode
import dev.bayoubrains.adaptiveanc.protocol.ExistingSoundcoreProtocolAdapter
import dev.bayoubrains.adaptiveanc.protocol.InboundFramer
import dev.bayoubrains.adaptiveanc.protocol.ParsedInbound
import dev.bayoubrains.adaptiveanc.protocol.SoundcorePacketCodec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

enum class CommandOutcome {
    CONFIRMED,
    ACKNOWLEDGED_UNCONFIRMED,

    /** The `06 81` frame was written and the socket stayed open, but no ack arrived. */
    OPTIMISTIC,
    SUPPRESSED_DUPLICATE,
    DISCONNECTED,
    TIMED_OUT,
    NOT_CONFIRMED,
    FAILED,
    WRITE_FAILED,
    ;

    /** The earbuds are treated as being in the requested mode. */
    fun applied(): Boolean = this == CONFIRMED ||
        this == ACKNOWLEDGED_UNCONFIRMED ||
        this == OPTIMISTIC ||
        this == SUPPRESSED_DUPLICATE
}

data class ManualChange(
    val mode: A3954SoundMode,
)

/**
 * Reads and writes Liberty 4 Pro sound mode and battery through
 * [ExistingSoundcoreProtocolAdapter]. Commands are serialized. A request that
 * matches the last confirmed selection is not written. After a set, the
 * controller waits briefly for an ack. A Liberty 4 Pro often applies `06 81`
 * without sending that ack. A write that finishes on an open socket is then
 * treated as the new mode so automation does not send it again. `01 01` is
 * still used when the earbuds answer it.
 *
 * Unsolicited `06 01` packets are manual changes from the earbuds, the case,
 * or another phone app such as the official Soundcore app. This controller
 * does not try to lock the other app out; it yields and reports the change.
 */
class EarbudController(
    private val protocol: ExistingSoundcoreProtocolAdapter = ExistingSoundcoreProtocolAdapter(),
    private val queue: BluetoothCommandQueue = BluetoothCommandQueue(),
    private val ackTimeoutMs: Long = 1_500,
    private val soundModeAckTimeoutMs: Long = 400,
    private val trace: (String) -> Unit = {},
) {
    private val snapshotState = MutableStateFlow<A3954Snapshot?>(null)
    val snapshot: StateFlow<A3954Snapshot?> = snapshotState.asStateFlow()

    private val manualState = MutableSharedFlow<ManualChange>(extraBufferCapacity = 16)
    val manualChanges: SharedFlow<ManualChange> = manualState.asSharedFlow()

    private var transport: SoundcoreTransport? = null
    private var reader: Job? = null
    private val framer = InboundFramer()
    private val waiters = HashMap<dev.bayoubrains.adaptiveanc.protocol.Command, CompletableDeferred<ParsedInbound>>()
    private var writeInFlight = false
    private var lastUnexpectedRxMs = 0L

    fun attach(next: SoundcoreTransport, scope: CoroutineScope) {
        detach()
        transport = next
        reader = scope.launch {
            next.incoming.collect { chunk ->
                noteUnexpectedRx(chunk)
                framer.push(chunk).forEach { handle(it) }
            }
        }
    }

    fun detach() {
        reader?.cancel()
        reader = null
        transport = null
        waiters.values.forEach { it.cancel() }
        waiters.clear()
    }

    fun confirmedMode(): A3954SoundMode? = snapshotState.value?.soundMode

    fun linkConnected(): Boolean = transport?.connected?.value == true

    suspend fun refreshState(): CommandOutcome = queue.submit { readState() }

    suspend fun setDesired(desired: DesiredMode, force: Boolean = false): CommandOutcome =
        queue.submit {
            val preserved = snapshotState.value?.soundMode
            val mode = A3954SoundMode.fromDesired(desired, preserved)
            if (!force && preserved != null && preserved.sameSelection(mode)) {
                trace("TX suppressed duplicate ${mode.displayLabel()}")
                return@submit CommandOutcome.SUPPRESSED_DUPLICATE
            }
            trace("TX set ${mode.displayLabel()}")
            val link = transport
            if (link == null || !link.connected.value) return@submit CommandOutcome.DISCONNECTED
            val bytes = protocol.setSoundMode(mode)
            when (val waited = writeAndWait(link, bytes, ExistingSoundcoreProtocolAdapter.SET_SOUND_MODE, soundModeAckTimeoutMs)) {
                WriteWait.Failed -> {
                    return@submit if (link.connected.value) CommandOutcome.WRITE_FAILED else CommandOutcome.DISCONNECTED
                }
                WriteWait.NoReply -> {
                    if (!link.connected.value) return@submit CommandOutcome.DISCONNECTED
                    rememberSentMode(mode)
                    trace("optimistic ${mode.displayLabel()} (no ack, socket still open)")
                    return@submit CommandOutcome.OPTIMISTIC
                }
                is WriteWait.Reply -> {
                    val ack = waited.parsed
                    if (ack !is ParsedInbound.Ack && ack !is ParsedInbound.SoundModeUpdate) {
                        return@submit CommandOutcome.FAILED
                    }
                    when (val state = readState()) {
                        CommandOutcome.CONFIRMED -> {
                            val confirmed = snapshotState.value?.soundMode
                            if (confirmed != null && confirmed.sameSelection(mode)) {
                                trace("RX confirmed ${confirmed.displayLabel()}")
                                CommandOutcome.CONFIRMED
                            } else if (confirmed != null) {
                                trace("RX state differs: ${confirmed.displayLabel()}")
                                manualState.tryEmit(ManualChange(confirmed))
                                CommandOutcome.NOT_CONFIRMED
                            } else {
                                rememberSentMode(mode)
                                CommandOutcome.ACKNOWLEDGED_UNCONFIRMED
                            }
                        }
                        else -> {
                            if (link.connected.value && snapshotState.value?.soundMode?.sameSelection(mode) != true) {
                                rememberSentMode(mode)
                            }
                            if (link.connected.value) CommandOutcome.ACKNOWLEDGED_UNCONFIRMED else CommandOutcome.DISCONNECTED
                        }
                    }
                }
            }
        }

    private suspend fun readState(): CommandOutcome {
        val link = transport
        if (link == null || !link.connected.value) return CommandOutcome.DISCONNECTED
        return when (
            val waited = writeAndWait(
                link,
                protocol.requestState(),
                ExistingSoundcoreProtocolAdapter.REQUEST_STATE,
                ackTimeoutMs,
            )
        ) {
            WriteWait.Failed -> if (link.connected.value) CommandOutcome.WRITE_FAILED else CommandOutcome.DISCONNECTED
            WriteWait.NoReply -> if (link.connected.value) CommandOutcome.TIMED_OUT else CommandOutcome.DISCONNECTED
            is WriteWait.Reply -> if (waited.parsed is ParsedInbound.State) {
                CommandOutcome.CONFIRMED
            } else {
                CommandOutcome.FAILED
            }
        }
    }

    private suspend fun writeAndWait(
        link: SoundcoreTransport,
        bytes: ByteArray,
        command: dev.bayoubrains.adaptiveanc.protocol.Command,
        timeoutMs: Long,
    ): WriteWait {
        if (!link.connected.value) return WriteWait.Failed
        val deferred = CompletableDeferred<ParsedInbound>()
        waiters[command] = deferred
        writeInFlight = true
        try {
            if (command == ExistingSoundcoreProtocolAdapter.REQUEST_STATE ||
                command == ExistingSoundcoreProtocolAdapter.SET_SOUND_MODE
            ) {
                trace("TX ${command} ${bytes.toHex()}")
            }
            try {
                link.write(bytes)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return WriteWait.Failed
            }
            return try {
                WriteWait.Reply(withTimeout(timeoutMs) { deferred.await() })
            } catch (_: TimeoutCancellationException) {
                if (link.connected.value) WriteWait.NoReply else WriteWait.Failed
            }
        } finally {
            writeInFlight = false
            if (waiters[command] === deferred) waiters.remove(command)
        }
    }

    private fun rememberSentMode(mode: A3954SoundMode) {
        val base = snapshotState.value ?: emptySnapshot()
        snapshotState.value = base.copy(soundMode = mode)
    }

    private fun noteUnexpectedRx(chunk: ByteArray) {
        if (chunk.isEmpty() || SoundcorePacketCodec.startsWithInboundPrefix(chunk)) return
        val now = System.currentTimeMillis()
        if (now - lastUnexpectedRxMs < 2_000) return
        lastUnexpectedRxMs = now
        trace("RX unexpected header ${chunk.size} bytes ${chunk.take(16).toByteArray().toHex()}")
    }

    private fun handle(packet: dev.bayoubrains.adaptiveanc.protocol.InboundPacket) {
        val soundSummary = if (
            packet.command == ExistingSoundcoreProtocolAdapter.SOUND_MODE_NOTIFY ||
            packet.command == ExistingSoundcoreProtocolAdapter.SET_SOUND_MODE
        ) {
            " body=${packet.body.take(4).toByteArray().toHex()}"
        } else {
            ""
        }
        trace("RX ${packet.command} len=${packet.body.size}$soundSummary")
        val parsed = protocol.parseInbound(packet)
        when (parsed) {
            is ParsedInbound.State -> {
                val previous = snapshotState.value?.soundMode
                snapshotState.value = parsed.snapshot
                val updated = parsed.snapshot.soundMode
                if (!writeInFlight && updated != null && previous != null && !previous.sameSelection(updated)) {
                    manualState.tryEmit(ManualChange(updated))
                }
            }
            is ParsedInbound.SoundModeUpdate -> {
                val previous = snapshotState.value
                val base = previous ?: emptySnapshot()
                snapshotState.value = base.copy(soundMode = parsed.mode)
                if (!writeInFlight && previous?.soundMode != null && !previous.soundMode.sameSelection(parsed.mode)) {
                    manualState.tryEmit(ManualChange(parsed.mode))
                }
            }
            is ParsedInbound.BatteryLevels -> {
                val base = snapshotState.value ?: return
                snapshotState.value = base.copy(
                    battery = base.battery.copy(leftPercent = parsed.left, rightPercent = parsed.right),
                )
            }
            is ParsedInbound.BatteryCharging -> {
                val base = snapshotState.value ?: return
                snapshotState.value = base.copy(
                    battery = base.battery.copy(leftCharging = parsed.left, rightCharging = parsed.right),
                )
            }
            is ParsedInbound.Ack, is ParsedInbound.Ignored, is ParsedInbound.Unsupported -> Unit
        }
        waiters.remove(packet.command)?.complete(parsed)
    }

    private fun emptySnapshot() = A3954Snapshot(
        serialNumber = null,
        isA3954Serial = false,
        battery = dev.bayoubrains.adaptiveanc.protocol.BatteryReport(null, null, null, null, null, null),
        soundMode = null,
    )
}

private sealed interface WriteWait {
    data class Reply(val parsed: ParsedInbound) : WriteWait
    data object NoReply : WriteWait
    data object Failed : WriteWait
}

private fun ByteArray.toHex(): String = joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
