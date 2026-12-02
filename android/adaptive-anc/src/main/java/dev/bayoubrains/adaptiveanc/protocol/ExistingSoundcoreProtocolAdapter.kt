/*
 * Adaptive ANC for Soundcore Liberty 4 Pro (A3954)
 * Copyright (C) 2026 Bayou-Brains
 *
 * Commands below are the ones OpenSCQ30 actually sends for A3954.
 * Nothing else is encoded.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.bayoubrains.adaptiveanc.protocol

/**
 * Kotlin view of the A3954 commands implemented in OpenSCQ30.
 *
 * Transport is classic Bluetooth RFCOMM, not BLE
 * (`lib/src/devices/soundcore.rs`, and the "don't connect over BLE" fix).
 * Service selection prefers a vendor UUID matching
 * `0cf12d31-fac3-4553-bd80-d6832e7*****` and falls back to the standard SPP
 * UUID `00001101-0000-1000-8000-00805f9b34fb`. The A3954 device faker records
 * `0cf12d31-fac3-4553-bd80-d6832e7b3954`.
 *
 * Commands:
 * - `01 01` request state, empty body. Golden outbound bytes are
 *   `08 EE 00 00 00 01 01 0A 00 02` (`request_state.rs`).
 * - `06 81` set sound modes, 4-byte body (`sound_modes_v2/state_modifier.rs`).
 *   OpenSCQ30 skips the write when the struct already matches.
 * - Inbound `06 01` replaces the sound-mode struct (`packet_handler.rs`).
 *   That is how earbud and case button changes are observed.
 * - Inbound `01 03` updates left/right battery percents.
 * - Inbound `01 04` updates left/right charging flags.
 * - The command ACK is an inbound packet with the same command and, for a
 *   plain ack, an empty body (`Packet::ack`).
 */
class ExistingSoundcoreProtocolAdapter {
    fun requestState(): ByteArray =
        SoundcorePacketCodec.encodeOutbound(REQUEST_STATE, byteArrayOf())

    fun setSoundMode(mode: A3954SoundMode): ByteArray =
        SoundcorePacketCodec.encodeOutbound(SET_SOUND_MODE, mode.toBody())

    fun parseInbound(packet: InboundPacket): ParsedInbound = when (packet.command) {
        REQUEST_STATE -> {
            if (packet.body.size >= A3954StateLayout.MIN_BODY) {
                ParsedInbound.State(A3954StateLayout.parse(packet.body))
            } else if (packet.body.isEmpty()) {
                ParsedInbound.Ack(packet.command)
            } else {
                ParsedInbound.Unsupported(packet.command, "state body is ${packet.body.size} bytes")
            }
        }
        SET_SOUND_MODE -> ParsedInbound.Ack(packet.command)
        SOUND_MODE_NOTIFY -> {
            val mode = A3954SoundMode.fromBody(packet.body)
            if (mode == null) {
                ParsedInbound.Unsupported(packet.command, "sound mode body is ${packet.body.size} bytes")
            } else {
                ParsedInbound.SoundModeUpdate(mode)
            }
        }
        BATTERY_LEVEL -> {
            if (packet.body.size >= 2) {
                ParsedInbound.BatteryLevels(
                    left = (packet.body[0].toInt() and 0xFF).takeIf { it in 0..100 },
                    right = (packet.body[1].toInt() and 0xFF).takeIf { it in 0..100 },
                )
            } else {
                ParsedInbound.Unsupported(packet.command, "battery level body is short")
            }
        }
        BATTERY_CHARGING -> {
            if (packet.body.size >= 2) {
                ParsedInbound.BatteryCharging(
                    left = (packet.body[0].toInt() and 0xFF) == 1,
                    right = (packet.body[1].toInt() and 0xFF) == 1,
                )
            } else {
                ParsedInbound.Unsupported(packet.command, "battery charging body is short")
            }
        }
        else -> ParsedInbound.Ignored(packet.command)
    }

    companion object {
        val REQUEST_STATE = Command(0x01, 0x01)
        val SET_SOUND_MODE = Command(0x06, 0x81)
        val SOUND_MODE_NOTIFY = Command(0x06, 0x01)
        val BATTERY_LEVEL = Command(0x01, 0x03)
        val BATTERY_CHARGING = Command(0x01, 0x04)

        val STANDARD_SPP_UUID: String = "00001101-0000-1000-8000-00805f9b34fb"
        val A3954_FAKER_VENDOR_UUID: String = "0cf12d31-fac3-4553-bd80-d6832e7b3954"

        /**
         * UUIDs the phone already reported, then unadvertised fallbacks.
         * An advertised `0cf12d31` vendor UUID comes first. If the phone only
         * reported standard SPP, that is tried before the faker UUID.
         * The connector tries a secure socket and then an insecure socket for each entry.
         */
        fun rfcommUuidOrder(advertised: List<String>): List<String> {
            val vendor = advertised.filter { isVendorRfcommUuid(it) }
            val spp = advertised.filter { it.equals(STANDARD_SPP_UUID, ignoreCase = true) }
            val fallbacks = listOf(A3954_FAKER_VENDOR_UUID, STANDARD_SPP_UUID)
            return (vendor + spp + fallbacks).distinctBy { it.lowercase() }
        }

        /** Vendor UUID mask from `lib/src/devices/soundcore.rs`: last 20 bits vary. */
        fun isVendorRfcommUuid(uuid: String): Boolean {
            val normalized = uuid.lowercase()
            return normalized.startsWith("0cf12d31-fac3-4553-bd80-d6832e7")
        }

        fun looksLikeLiberty4ProName(name: String?): Boolean {
            if (name.isNullOrBlank()) return false
            val folded = name.lowercase().replace(Regex("\\s+"), " ").trim()
            return folded.contains("liberty 4 pro") ||
                folded.contains("liberty4pro") ||
                folded.contains("a3954")
        }

        /** Dashboard list: Liberty 4 Pro, or any bonded device whose name contains Soundcore. */
        fun matchesSoundcoreName(name: String?): Boolean {
            if (name.isNullOrBlank()) return false
            return looksLikeLiberty4ProName(name) || name.lowercase().contains("soundcore")
        }

        val REQUEST_STATE_GOLDEN = byteArrayOf(
            0x08, 0xEE.toByte(), 0x00, 0x00, 0x00, 0x01, 0x01, 0x0A, 0x00, 0x02,
        )
    }
}

sealed interface ParsedInbound {
    data class State(val snapshot: A3954Snapshot) : ParsedInbound
    data class SoundModeUpdate(val mode: A3954SoundMode) : ParsedInbound
    data class BatteryLevels(val left: Int?, val right: Int?) : ParsedInbound
    data class BatteryCharging(val left: Boolean, val right: Boolean) : ParsedInbound
    data class Ack(val command: Command) : ParsedInbound
    data class Ignored(val command: Command) : ParsedInbound
    data class Unsupported(val command: Command, val detail: String) : ParsedInbound
}
