/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc

import dev.bayoubrains.adaptiveanc.noise.AWeightingFilter
import dev.bayoubrains.adaptiveanc.noise.NoiseCalibrationManager
import dev.bayoubrains.adaptiveanc.noise.NoiseMath
import dev.bayoubrains.adaptiveanc.protocol.A3954SoundMode
import dev.bayoubrains.adaptiveanc.protocol.A3954StateLayout
import dev.bayoubrains.adaptiveanc.protocol.AmbientKind
import dev.bayoubrains.adaptiveanc.protocol.DesiredMode
import dev.bayoubrains.adaptiveanc.protocol.ExistingSoundcoreProtocolAdapter
import dev.bayoubrains.adaptiveanc.protocol.InboundFramer
import dev.bayoubrains.adaptiveanc.protocol.SoundcorePacketCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class ProtocolAdapterTest {
    private val adapter = ExistingSoundcoreProtocolAdapter()

    @Test
    fun requestStateMatchesTheOpenScq30GoldenPacket() {
        assertArrayEquals(
            ExistingSoundcoreProtocolAdapter.REQUEST_STATE_GOLDEN,
            adapter.requestState(),
        )
    }

    @Test
    fun soundModeBytesFollowTheVerifiedSlider() {
        assertBody(DesiredMode.Anc(6), 0, 7)
        assertBody(DesiredMode.Anc(7), 0, 8)
        assertBody(DesiredMode.Anc(8), 0, 9)
        assertBody(DesiredMode.Anc(9), 0, 10)
        assertBody(DesiredMode.Anc(10), 0, 11)
        assertBody(DesiredMode.Transparency(1), 1, 5)
        assertBody(DesiredMode.Transparency(2), 1, 4)
        assertBody(DesiredMode.Transparency(3), 1, 3)
        assertBody(DesiredMode.Transparency(4), 1, 2)
        assertBody(DesiredMode.Transparency(5), 1, 1)
        assertBody(DesiredMode.Normal, 2, 6)
    }

    @Test
    fun preservedWindAndAirplaneBytesAreCopied() {
        val preserved = A3954SoundMode.fromBody(byteArrayOf(2, 6, 1, 0x01))!!
        val encoded = A3954SoundMode.fromDesired(DesiredMode.Anc(10), preserved).toBody()
        assertEquals(1, encoded[2].toInt() and 0xFF)
        assertEquals(0x01, encoded[3].toInt() and 0xFF)
    }

    @Test
    fun checksumWrapsTheWayOpenScq30Does() {
        assertEquals(0, SoundcorePacketCodec.checksum(byteArrayOf()))
        assertEquals(3, SoundcorePacketCodec.checksum(byteArrayOf(1, 2)))
        assertEquals(1, SoundcorePacketCodec.checksum(byteArrayOf(0xFF.toByte(), 2)))
    }

    @Test
    fun knownStateFixtureParsesBatteryAndNormalMode() {
        val snapshot = A3954StateLayout.parse(KNOWN_STATE_BODY)
        assertEquals(99, snapshot.battery.leftPercent)
        assertEquals(100, snapshot.battery.rightPercent)
        assertEquals(false, snapshot.battery.leftCharging)
        assertEquals(10, snapshot.battery.caseLevelOutOf10)
        assertEquals(100, snapshot.battery.casePercent)
        assertEquals("3954DE77518A9DF4", snapshot.serialNumber)
        assertTrue(snapshot.isA3954Serial)
        assertEquals(AmbientKind.NORMAL, snapshot.soundMode?.ambient)
        assertEquals(6, snapshot.soundMode?.slider)
        assertEquals(DesiredMode.Normal, snapshot.soundMode?.desiredOrNull())
    }

    @Test
    fun framerAcceptsASplitPacketAndDropsABadChecksum() {
        val packet = SoundcorePacketCodec.encodeInbound(
            ExistingSoundcoreProtocolAdapter.SOUND_MODE_NOTIFY,
            byteArrayOf(0, 11, 0, 0),
        )
        val framer = InboundFramer()
        assertTrue(framer.push(packet.copyOfRange(0, 4)).isEmpty())
        val parsed = framer.push(packet.copyOfRange(4, packet.size))
        assertEquals(1, parsed.size)
        assertEquals(DesiredMode.Anc(10), A3954SoundMode.fromBody(parsed[0].body)?.desiredOrNull())

        val broken = packet.copyOf()
        broken[broken.lastIndex] = (broken[broken.lastIndex].toInt() xor 0xFF).toByte()
        assertTrue(InboundFramer().push(broken).isEmpty())
    }

    @Test
    fun mismatchedSliderDoesNotInventALevel() {
        val mode = A3954SoundMode.fromBody(byteArrayOf(0, 3, 0, 0))
        assertEquals(AmbientKind.NOISE_CANCELING, mode?.ambient)
        assertNull(mode?.ancLevel)
        assertNull(mode?.desiredOrNull())
    }

    @Test
    fun liberty4ProNameRecognition() {
        assertTrue(ExistingSoundcoreProtocolAdapter.looksLikeLiberty4ProName("Soundcore Liberty 4 Pro"))
        assertTrue(ExistingSoundcoreProtocolAdapter.looksLikeLiberty4ProName("A3954"))
        assertTrue(!ExistingSoundcoreProtocolAdapter.looksLikeLiberty4ProName("Soundcore Liberty 4"))
        assertTrue(
            ExistingSoundcoreProtocolAdapter.isVendorRfcommUuid(
                ExistingSoundcoreProtocolAdapter.A3954_FAKER_VENDOR_UUID,
            ),
        )
    }

    private fun assertBody(desired: DesiredMode, ambient: Int, slider: Int) {
        val body = A3954SoundMode.fromDesired(desired, null).toBody()
        assertEquals(ambient, body[0].toInt() and 0xFF)
        assertEquals(slider, body[1].toInt() and 0xFF)
        val parsed = A3954SoundMode.fromBody(body)
        assertEquals(desired, parsed?.desiredOrNull())
    }
}

class NoiseMathTest {
    @Test
    fun calibrationOffsetShiftsTheEstimate() {
        val manager = NoiseCalibrationManager()
        val offset = manager.calibrate(meterDba = 75.0, measuredUncalibratedDba = 60.0)
        assertEquals(15.0, offset, 0.0001)
        assertEquals(75.0, manager.estimatedDba(60.0), 0.0001)
        assertTrue(manager.isCalibrated)
        manager.clear()
        assertEquals(0.0, manager.offsetDb, 0.0001)
        assertEquals(60.0, NoiseMath.applyOffset(60.0, 0.0), 0.0001)
    }

    @Test
    fun leqOfASteadyLevelIsThatLevel() {
        val leq = NoiseMath.leq(doubleArrayOf(70.0, 70.0, 70.0))
        assertEquals(70.0, leq, 0.01)
    }

    @Test
    fun aWeightingMatchesIecAt100HzAnd1kHz() {
        val at1k = weightedGainDb(1000.0)
        val at100 = weightedGainDb(100.0)
        assertEquals(0.0, at1k, 0.6)
        assertEquals(-19.1, at100 - 0.0, 1.0)
        // Relative to 1 kHz, which is the normalization point.
        assertEquals(-19.1, at100 - at1k, 0.6)
    }

    private fun weightedGainDb(frequency: Double): Double {
        val rate = 48_000
        val count = rate
        val filter = AWeightingFilter.design(rate)
        var inEnergy = 0.0
        var outEnergy = 0.0
        val skip = rate / 5
        for (i in 0 until count) {
            val input = sin(2.0 * PI * frequency * i / rate)
            val output = filter.process(input)
            if (i >= skip) {
                inEnergy += input * input
                outEnergy += output * output
            }
        }
        val used = (count - skip).toDouble()
        return 20.0 * log10(sqrt(outEnergy / used) / sqrt(inEnergy / used))
    }
}

/** Body of the fixture in lib/src/devices/soundcore/a3954.rs parses_known_packet. */
internal val KNOWN_STATE_BODY = byteArrayOf(
    0, 1, 99, 100, 0, 0, 48, 51, 46, 50, 57, 48, 51, 46, 50, 57, 51, 57, 53,
    52, 68, 69, 55, 55, 53, 49, 56, 65, 57, 68, 70, 52, 48, 50, 46, 53, 56, 9,
    0xF4.toByte(), 0x9D.toByte(), 0x8A.toByte(), 0x53, 0x2B, 0xBA.toByte(), 254.toByte(), 254.toByte(),
    120, 120, 120, 120, 120, 120, 120, 120, 120, 120, 255.toByte(), 255.toByte(), 255.toByte(),
    255.toByte(), 255.toByte(), 255.toByte(), 255.toByte(), 255.toByte(), 255.toByte(), 255.toByte(), 0, 1,
    145.toByte(), 147.toByte(), 139.toByte(), 141.toByte(), 122, 111, 105, 100, 60, 60,
    145.toByte(), 147.toByte(), 139.toByte(), 141.toByte(), 122, 111, 105, 100, 60, 60, 0, 0, 0, 0, 1,
    145.toByte(), 147.toByte(), 139.toByte(), 130.toByte(), 122, 133.toByte(), 133.toByte(), 114, 60, 60,
    145.toByte(), 147.toByte(), 139.toByte(), 130.toByte(), 122, 133.toByte(), 133.toByte(), 114, 60, 60, 0, 0, 10,
    0x66, 0x66, 0x32, 0x33, 0xFF.toByte(), 0xFF.toByte(), 0x44, 0x44, 0x33, 2, 6, 0, 0, 255.toByte(), 1,
    255.toByte(), 0, 0, 0, 0, 94, 1, 110, 1, 0, 0, 0, 1, 0, 1, 95, 0, 0, 1, 0, 0, 0, 0,
    110, 1, 0, 1, 0, 0, 255.toByte(), 0, 0, 17, 17,
)

@Suppress("unused")
private val keepAbs = abs(0)
