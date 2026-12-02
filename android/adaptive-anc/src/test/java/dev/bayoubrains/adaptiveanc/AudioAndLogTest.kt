/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc

import dev.bayoubrains.adaptiveanc.data.DiagnosticsLog
import dev.bayoubrains.adaptiveanc.data.LogLevel
import dev.bayoubrains.adaptiveanc.engine.ManualMonotonicClock
import dev.bayoubrains.adaptiveanc.noise.AudioSourcePlanner
import dev.bayoubrains.adaptiveanc.noise.CaptureInput
import dev.bayoubrains.adaptiveanc.noise.MicSourcePreference
import dev.bayoubrains.adaptiveanc.noise.ProbeVerdict
import dev.bayoubrains.adaptiveanc.noise.SilenceProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSourcePlannerTest {
    @Test
    fun autoSkipsUnprocessedWhenTheDeviceDoesNotSupportIt() {
        val plan = AudioSourcePlanner.candidates(MicSourcePreference.AUTO, unprocessedSupported = false)
        assertFalse(plan.any { it.input == CaptureInput.UNPROCESSED })
        assertEquals(CaptureInput.VOICE_RECOGNITION, plan.first().input)
        assertEquals(48_000, plan.first().sampleRate)
        assertTrue(plan.any { it.input == CaptureInput.MIC && it.sampleRate == 44_100 })
        assertEquals(CaptureInput.DEFAULT, plan.last().input)
    }

    @Test
    fun autoTriesUnprocessedFirstOnlyWhenSupported() {
        val plan = AudioSourcePlanner.candidates(MicSourcePreference.AUTO, unprocessedSupported = true)
        assertEquals(CaptureInput.UNPROCESSED, plan.first().input)
        assertEquals(48_000, plan.first().sampleRate)
        assertEquals(CaptureInput.UNPROCESSED, plan[1].input)
        assertEquals(44_100, plan[1].sampleRate)
    }

    @Test
    fun explicitMicPreferenceStartsWithMicAndStillHasFallbacks() {
        val plan = AudioSourcePlanner.candidates(MicSourcePreference.MIC, unprocessedSupported = true)
        assertEquals(CaptureInput.MIC, plan.first().input)
        assertTrue(plan.any { it.input == CaptureInput.VOICE_RECOGNITION })
        assertTrue(plan.any { it.input == CaptureInput.DEFAULT })
    }

    @Test
    fun requestedUnprocessedIsOmittedWhenUnsupported() {
        val plan = AudioSourcePlanner.candidates(MicSourcePreference.UNPROCESSED, unprocessedSupported = false)
        assertFalse(plan.any { it.input == CaptureInput.UNPROCESSED })
        assertEquals(CaptureInput.VOICE_RECOGNITION, plan.first().input)
    }
}

class SilenceProbeTest {
    @Test
    fun allZeroReadsBecomeDeadAfterTheStallWindow() {
        val probe = SilenceProbe(stallWindowMs = 1_750)
        val silent = ShortArray(8)
        assertEquals(ProbeVerdict.KEEP_WAITING, probe.onRead(8, silent, 0))
        assertEquals(ProbeVerdict.KEEP_WAITING, probe.onRead(8, silent, 1_000))
        assertEquals(ProbeVerdict.DEAD, probe.onRead(8, silent, 1_750))
    }

    @Test
    fun aNonZeroSampleMarksTheSourceLive() {
        val probe = SilenceProbe()
        val samples = shortArrayOf(0, 0, 12, 0)
        assertEquals(ProbeVerdict.LIVE, probe.onRead(samples.size, samples, 10))
    }

    @Test
    fun repeatedReadErrorsFallBackBeforeTheWindowEnds() {
        val probe = SilenceProbe(errorsBeforeFallback = 3)
        assertEquals(ProbeVerdict.KEEP_WAITING, probe.onRead(-1, ShortArray(0), 0))
        assertEquals(ProbeVerdict.KEEP_WAITING, probe.onRead(-6, ShortArray(0), 20))
        assertEquals(ProbeVerdict.DEAD, probe.onRead(-1, ShortArray(0), 40))
    }

    @Test
    fun anEmptyReadStaysWaitingUntilTheWindowElapses() {
        val probe = SilenceProbe(stallWindowMs = 1_500)
        assertEquals(ProbeVerdict.KEEP_WAITING, probe.onRead(0, ShortArray(0), 0))
        assertEquals(ProbeVerdict.DEAD, probe.onRead(0, ShortArray(0), 1_500))
    }
}

class DiagnosticsLogTest {
    @Test
    fun ringBufferDropsTheOldestEntriesAndExportsText() {
        val clock = ManualMonotonicClock()
        val mirrored = mutableListOf<String>()
        val log = DiagnosticsLog(
            clock = clock,
            epochClock = { 1_700_000_000_000L + clock.nowMs() },
            capacity = 3,
            sink = { level, tag, message -> mirrored += "$level $tag $message" },
        )
        log.debug("mic", "one")
        clock.advance(1)
        log.info("mic", "two")
        clock.advance(1)
        log.warn("bt", "three")
        clock.advance(1)
        log.error("service", "four")
        val events = log.events.value
        assertEquals(listOf("two", "three", "four"), events.map { it.message })
        assertEquals(LogLevel.ERROR, events.last().level)
        assertTrue(log.exportText().contains("ERROR service four"))
        assertEquals(4, mirrored.size)
        assertTrue(mirrored.last().startsWith("ERROR service four"))
        log.clear()
        assertTrue(log.events.value.isEmpty())
    }
}
