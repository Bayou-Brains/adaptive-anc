/*
 * Adaptive ANC for Soundcore Liberty 4 Pro (A3954)
 * Copyright (C) 2026 Bayou-Brains
 *
 * Packet framing and checksum are a direct reading of OpenSCQ30
 * lib/src/devices/soundcore/common/packet.rs and checksum.rs
 * Copyright (C) Oppzippy and contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.bayoubrains.adaptiveanc.protocol

/**
 * Classic Soundcore RFCOMM framing used by OpenSCQ30.
 *
 * Outbound prefix `08 EE 00 00 00`, inbound prefix `09 FF 00 00 01`,
 * then a 2-byte command, a little-endian total length, the body, and a
 * one-byte wrapping sum of every preceding byte. A3954 uses [ChecksumKind.SUFFIX]
 * (the library default). No other checksum is implemented here.
 */
object SoundcorePacketCodec {
    val outboundPrefix = byteArrayOf(0x08, 0xEE.toByte(), 0x00, 0x00, 0x00)
    val inboundPrefix = byteArrayOf(0x09, 0xFF.toByte(), 0x00, 0x00, 0x01)

    /** True when [bytes] begins with the inbound `09 FF` header, or a prefix of it. */
    fun startsWithInboundPrefix(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        val compared = minOf(bytes.size, inboundPrefix.size)
        for (index in 0 until compared) {
            if (bytes[index] != inboundPrefix[index]) return false
        }
        return true
    }

    const val HEADER_SIZE = 9 // direction(5) + command(2) + length(2)
    const val CHECKSUM_SIZE = 1

    fun checksum(bytes: ByteArray, length: Int = bytes.size): Int {
        var sum = 0
        for (i in 0 until length) {
            sum = (sum + (bytes[i].toInt() and 0xFF)) and 0xFF
        }
        return sum
    }

    fun encodeOutbound(command: Command, body: ByteArray): ByteArray {
        val length = HEADER_SIZE + body.size + CHECKSUM_SIZE
        val out = ByteArray(length)
        outboundPrefix.copyInto(out)
        out[5] = command.group.toByte()
        out[6] = command.id.toByte()
        out[7] = (length and 0xFF).toByte()
        out[8] = ((length ushr 8) and 0xFF).toByte()
        body.copyInto(out, destinationOffset = HEADER_SIZE)
        out[length - 1] = checksum(out, length - 1).toByte()
        return out
    }

    /** Test helper and inbound-builder. Devices send this shape; we only parse it. */
    fun encodeInbound(command: Command, body: ByteArray): ByteArray {
        val length = HEADER_SIZE + body.size + CHECKSUM_SIZE
        val out = ByteArray(length)
        inboundPrefix.copyInto(out)
        out[5] = command.group.toByte()
        out[6] = command.id.toByte()
        out[7] = (length and 0xFF).toByte()
        out[8] = ((length ushr 8) and 0xFF).toByte()
        body.copyInto(out, destinationOffset = HEADER_SIZE)
        out[length - 1] = checksum(out, length - 1).toByte()
        return out
    }
}

data class Command(val group: Int, val id: Int) {
    init {
        require(group in 0..255 && id in 0..255)
    }

    override fun toString(): String = "%02X %02X".format(group, id)
}

data class InboundPacket(val command: Command, val body: ByteArray) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is InboundPacket) return false
        return command == other.command && body.contentEquals(other.body)
    }

    override fun hashCode(): Int = 31 * command.hashCode() + body.contentHashCode()
}

/**
 * Incremental parser matching OpenSCQ30's packet handler: incomplete input waits,
 * a hard parse error clears the buffer rather than inventing a resync checksum.
 * Bytes before a valid inbound prefix are discarded one at a time.
 */
class InboundFramer {
    private val buffer = ArrayList<Byte>(256)

    fun push(chunk: ByteArray): List<InboundPacket> {
        chunk.forEach { buffer.add(it) }
        val parsed = ArrayList<InboundPacket>()
        while (true) {
            val start = indexOfPrefix()
            if (start < 0) {
                // Keep a short tail in case the prefix is split across reads.
                if (buffer.size > 4) {
                    val keep = buffer.takeLast(4)
                    buffer.clear()
                    buffer.addAll(keep)
                }
                break
            }
            if (start > 0) {
                repeat(start) { buffer.removeAt(0) }
            }
            if (buffer.size < SoundcorePacketCodec.HEADER_SIZE) break
            val length = (buffer[7].toInt() and 0xFF) or ((buffer[8].toInt() and 0xFF) shl 8)
            if (length < SoundcorePacketCodec.HEADER_SIZE + SoundcorePacketCodec.CHECKSUM_SIZE || length > 1024) {
                buffer.clear()
                break
            }
            if (buffer.size < length) break
            val raw = ByteArray(length) { buffer[it].toInt().toByte() }
            val expected = SoundcorePacketCodec.checksum(raw, length - 1)
            val actual = raw[length - 1].toInt() and 0xFF
            if (expected != actual) {
                buffer.clear()
                break
            }
            val command = Command(raw[5].toInt() and 0xFF, raw[6].toInt() and 0xFF)
            val body = raw.copyOfRange(SoundcorePacketCodec.HEADER_SIZE, length - 1)
            parsed.add(InboundPacket(command, body))
            repeat(length) { buffer.removeAt(0) }
        }
        return parsed
    }

    private fun indexOfPrefix(): Int {
        val prefix = SoundcorePacketCodec.inboundPrefix
        if (buffer.size < prefix.size) return -1
        for (i in 0..buffer.size - prefix.size) {
            var match = true
            for (j in prefix.indices) {
                if (buffer[i + j] != prefix[j]) {
                    match = false
                    break
                }
            }
            if (match) return i
        }
        return -1
    }
}
