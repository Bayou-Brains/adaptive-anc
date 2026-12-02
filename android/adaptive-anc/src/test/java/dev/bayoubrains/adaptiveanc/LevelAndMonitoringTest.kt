/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc

import dev.bayoubrains.adaptiveanc.noise.NoiseMath
import dev.bayoubrains.adaptiveanc.protocol.ExistingSoundcoreProtocolAdapter
import dev.bayoubrains.adaptiveanc.session.MonitoringRunState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SplScaleTest {
    @Test
    fun quietNormalLoudAndSilenceStayInRange() {
        val quiet = square(58)
        val normal = square(583)
        val loud = square(3277)
        val silence = DoubleArray(480) { 0.0 }

        val quietReading = NoiseMath.levelsFromUnitSamples(quiet)
        val normalReading = NoiseMath.levelsFromUnitSamples(normal)
        val loudReading = NoiseMath.levelsFromUnitSamples(loud)
        val silentReading = NoiseMath.levelsFromUnitSamples(silence)

        assertEquals(39.0, quietReading.estimatedDba, 1.5)
        assertEquals(59.0, normalReading.estimatedDba, 1.5)
        assertEquals(74.0, loudReading.estimatedDba, 1.5)
        assertEquals(0.0, silentReading.estimatedDba, 0.001)
        assertEquals(-100.0, silentReading.peakDbfs, 0.001)

        for (reading in listOf(quietReading, normalReading, loudReading, silentReading)) {
            assertTrue(reading.estimatedDba in 0.0..130.0)
            assertTrue(reading.peakDbfs in -100.0..0.0)
            assertTrue(reading.rmsDbfs in -100.0..0.0)
        }
    }

    @Test
    fun denormalPeakCannotBecomeThousandsOfDecibels() {
        assertEquals(-100.0, NoiseMath.dbfs(1e-300), 0.001)
        assertEquals(-100.0, NoiseMath.dbfs(0.0), 0.001)
        assertEquals(-100.0, NoiseMath.dbfs(Double.NaN), 0.001)
        assertEquals(0.0, NoiseMath.dbfs(4.0), 0.001)
        assertEquals(39.0, NoiseMath.estimatedSplDba(-55.0, 0.0), 0.001)
        assertEquals(74.0, NoiseMath.estimatedSplDba(-20.0, 0.0), 0.001)
        assertEquals(0.0, NoiseMath.estimatedSplDba(-100.0, 0.0), 0.001)
        assertEquals(130.0, NoiseMath.estimatedSplDba(0.0, 80.0), 0.001)
    }

    @Test
    fun sixteenBitSamplesNormalizeBy32768() {
        val full = NoiseMath.shortToUnit(Short.MAX_VALUE)
        assertEquals(32767.0 / 32768.0, full, 0.0000001)
        val reading = NoiseMath.levelsFromUnitSamples(doubleArrayOf(full, -full))
        assertTrue(reading.peakDbfs > -1.0)
        assertTrue(reading.estimatedDba in 90.0..130.0)
    }

    private fun square(peak: Int, count: Int = 1_000): DoubleArray {
        val unit = peak / NoiseMath.FULL_SCALE
        return DoubleArray(count) { index -> if (index % 2 == 0) unit else -unit }
    }
}

class MonitoringRunStateTest {
    @Test
    fun pauseResumeAndStop() {
        val state = MonitoringRunState()
        assertEquals(MonitoringRunState.Phase.IDLE, state.phase)
        assertEquals(MonitoringRunState.Phase.IDLE, state.onPause())
        assertEquals(MonitoringRunState.Phase.RUNNING, state.onStart())
        assertEquals(MonitoringRunState.Phase.PAUSED, state.onPause())
        assertEquals(MonitoringRunState.Phase.PAUSED, state.onPause())
        assertEquals(MonitoringRunState.Phase.RUNNING, state.onResume())
        assertEquals(MonitoringRunState.Phase.STOPPED, state.onStop())
        assertEquals(MonitoringRunState.Phase.STOPPED, state.onPause())
        assertEquals(MonitoringRunState.Phase.STOPPED, state.onResume())
        assertEquals(MonitoringRunState.Phase.RUNNING, state.onStart())
    }
}

class RfcommCandidateTest {
    @Test
    fun vendorUuidComesBeforeFakerAndStandardSpp() {
        val order = ExistingSoundcoreProtocolAdapter.rfcommUuidOrder(
            listOf(
                ExistingSoundcoreProtocolAdapter.STANDARD_SPP_UUID,
                "0cf12d31-fac3-4553-bd80-d6832e7abcde",
                "0000110a-0000-1000-8000-00805f9b34fb",
            ),
        )
        assertEquals(
            listOf(
                "0cf12d31-fac3-4553-bd80-d6832e7abcde",
                ExistingSoundcoreProtocolAdapter.STANDARD_SPP_UUID,
                ExistingSoundcoreProtocolAdapter.A3954_FAKER_VENDOR_UUID,
            ),
            order,
        )
    }

    @Test
    fun advertisedSppIsTriedBeforeTheUnadvertisedVendorUuid() {
        val order = ExistingSoundcoreProtocolAdapter.rfcommUuidOrder(
            listOf(ExistingSoundcoreProtocolAdapter.STANDARD_SPP_UUID),
        )
        assertEquals(
            listOf(
                ExistingSoundcoreProtocolAdapter.STANDARD_SPP_UUID,
                ExistingSoundcoreProtocolAdapter.A3954_FAKER_VENDOR_UUID,
            ),
            order,
        )
    }
}
