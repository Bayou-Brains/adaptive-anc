/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc

import dev.bayoubrains.adaptiveanc.engine.AdaptiveAncEngine
import dev.bayoubrains.adaptiveanc.engine.BandAction
import dev.bayoubrains.adaptiveanc.engine.EngineConfig
import dev.bayoubrains.adaptiveanc.engine.EngineStatus
import dev.bayoubrains.adaptiveanc.engine.ManualMonotonicClock
import dev.bayoubrains.adaptiveanc.engine.NoiseSample
import dev.bayoubrains.adaptiveanc.engine.OverrideBehavior
import dev.bayoubrains.adaptiveanc.engine.ProgressiveBand
import dev.bayoubrains.adaptiveanc.protocol.DesiredMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveAncEngineTest {
    private val clock = ManualMonotonicClock()
    private val engine = AdaptiveAncEngine(clock)

    @Test
    fun activationWaitsForTheDelayThenRequestsAnc() {
        val config = base(activationDelayMs = 250, deactivationDelayMs = 3_000)
        engine.noteApplied(DesiredMode.Normal, 0)
        val early = engine.evaluate(sample(80.0, 0), 0, DesiredMode.Normal, config)
        assertEquals(EngineStatus.WAITING_DELAY, early.status)
        assertNull(early.target)
        val ready = engine.evaluate(sample(80.0, 250), 250, DesiredMode.Normal, config)
        assertEquals(EngineStatus.APPLY, ready.status)
        assertEquals(DesiredMode.Anc(10), ready.target)
    }

    @Test
    fun deactivationWaitsThenRequestsQuietMode() {
        val config = base(deactivationDelayMs = 3_000)
        engine.noteApplied(DesiredMode.Anc(10), 0)
        val early = engine.evaluate(sample(50.0, 0), 0, DesiredMode.Anc(10), config)
        assertEquals(EngineStatus.WAITING_DELAY, early.status)
        val ready = engine.evaluate(sample(50.0, 3_000), 3_000, DesiredMode.Anc(10), config)
        assertEquals(DesiredMode.Transparency(3), ready.target)
    }

    @Test
    fun hysteresisKeepsTheCurrentModeBetweenThresholds() {
        val config = base()
        engine.noteApplied(DesiredMode.Anc(10), 0)
        val decision = engine.evaluate(sample(70.0, 5_000), 5_000, DesiredMode.Anc(10), config)
        assertEquals(EngineStatus.HOLDING, decision.status)
        assertNull(decision.target)
    }

    @Test
    fun pendingTimerResetsWhenTheConditionClears() {
        val config = base(activationDelayMs = 250, minimumSwitchIntervalMs = 0)
        engine.noteApplied(DesiredMode.Normal, 0)
        engine.evaluate(sample(80.0, 0), 0, DesiredMode.Normal, config)
        engine.evaluate(sample(50.0, 200), 200, DesiredMode.Normal, config)
        val stillWaiting = engine.evaluate(sample(80.0, 400), 400, DesiredMode.Normal, config)
        assertEquals(EngineStatus.WAITING_DELAY, stillWaiting.status)
        // Loud became true again at t=400, so the 250 ms delay is due at t=650.
        val due = engine.evaluate(sample(80.0, 650), 650, DesiredMode.Normal, config)
        assertEquals(EngineStatus.APPLY, due.status)
    }

    @Test
    fun progressiveBandAndHysteresis() {
        val config = base(activationDelayMs = 0, deactivationDelayMs = 0, minimumSwitchIntervalMs = 0)
            .copy(progressiveEnabled = true, progressiveHysteresisDb = 2.0)
        val up = engine.evaluate(sample(82.0, 0), 0, null, config)
        assertEquals(DesiredMode.Anc(8), up.target)
        engine.noteApplied(DesiredMode.Anc(8), 0, config.progressiveBands)
        val held = engine.evaluate(sample(79.0, 10), 10, DesiredMode.Anc(8), config)
        assertNull(held.target)
        val down = engine.evaluate(sample(77.0, 20), 20, DesiredMode.Anc(8), config)
        assertEquals(DesiredMode.Anc(7), down.target)
    }

    @Test
    fun invalidThresholdsAreRejected() {
        assertNotNull(
            EngineConfig(ancActivationThresholdDba = 70, ancDeactivationThresholdDba = 70).validationError(),
        )
        assertNotNull(EngineConfig(ancLevel = 5).validationError())
        assertNotNull(EngineConfig(ancLevel = 11).validationError())
        assertNotNull(EngineConfig(transparencyLevel = 0).validationError())
        assertNotNull(EngineConfig(ancActivationThresholdDba = 40).validationError())
        val overlap = listOf(
            ProgressiveBand(0, 50, BandAction.Normal),
            ProgressiveBand(40, 80, BandAction.Anc(6)),
        )
        assertNotNull(EngineConfig.progressiveError(overlap))
        val decision = engine.evaluate(
            sample(90.0, 0),
            0,
            DesiredMode.Normal,
            EngineConfig(ancActivationThresholdDba = 60, ancDeactivationThresholdDba = 70),
        )
        assertEquals(EngineStatus.INVALID_CONFIG, decision.status)
        assertNull(decision.target)
    }

    @Test
    fun minimumSwitchIntervalBlocksASecondChange() {
        val config = base(activationDelayMs = 0, deactivationDelayMs = 0, minimumSwitchIntervalMs = 2_000)
        engine.noteApplied(DesiredMode.Anc(10), 0)
        val blocked = engine.evaluate(sample(40.0, 100), 100, DesiredMode.Anc(10), config)
        assertEquals(EngineStatus.WAITING_INTERVAL, blocked.status)
        val allowed = engine.evaluate(sample(40.0, 2_000), 2_000, DesiredMode.Anc(10), config)
        assertEquals(EngineStatus.APPLY, allowed.status)
    }

    @Test
    fun staleOrMissingMicrophoneSuspendsWithoutATarget() {
        val config = base(staleAfterMs = 5_000)
        engine.noteApplied(DesiredMode.Anc(8), 0)
        val stale = engine.evaluate(sample(95.0, 0), 5_001, DesiredMode.Anc(8), config)
        assertEquals(EngineStatus.SUSPENDED_MIC, stale.status)
        assertNull(stale.target)
        val missing = engine.evaluate(null, 100, DesiredMode.Anc(8), config)
        assertEquals(EngineStatus.SUSPENDED_MIC, missing.status)
        assertNull(missing.target)
    }

    @Test
    fun manualOverridePausesUntilResumeOrDelay() {
        val paused = base()
        engine.noteUserOverride(0, paused)
        val held = engine.evaluate(sample(95.0, 500), 500, DesiredMode.Normal, paused)
        assertEquals(EngineStatus.SUSPENDED_OVERRIDE, held.status)
        engine.resumeAutomation()
        val config = base(activationDelayMs = 0, minimumSwitchIntervalMs = 0)
        val after = engine.evaluate(sample(95.0, 600), 600, DesiredMode.Normal, config)
        assertEquals(DesiredMode.Anc(10), after.target)

        val timed = base(activationDelayMs = 0, minimumSwitchIntervalMs = 0)
            .copy(overrideBehavior = OverrideBehavior.RESUME_AFTER_DELAY, overrideResumeDelayMs = 1_000)
        engine.noteUserOverride(0, timed)
        assertEquals(
            EngineStatus.SUSPENDED_OVERRIDE,
            engine.evaluate(sample(95.0, 500), 500, DesiredMode.Normal, timed).status,
        )
        assertEquals(
            EngineStatus.APPLY,
            engine.evaluate(sample(95.0, 1_000), 1_000, DesiredMode.Normal, timed).status,
        )
    }

    private fun base(
        activationDelayMs: Long = 250,
        deactivationDelayMs: Long = 3_000,
        minimumSwitchIntervalMs: Long = 0,
        staleAfterMs: Long = 5_000,
    ) = EngineConfig(
        activationDelayMs = activationDelayMs,
        deactivationDelayMs = deactivationDelayMs,
        minimumSwitchIntervalMs = minimumSwitchIntervalMs,
        staleAfterMs = staleAfterMs,
    )

    private fun sample(dba: Double, at: Long) = NoiseSample(dba, at)
}

class EngineConfigRangeTest {
    @Test
    fun defaultsMatchTheRequestedStartingPoint() {
        val config = EngineConfig()
        assertEquals(75, config.ancActivationThresholdDba)
        assertEquals(65, config.ancDeactivationThresholdDba)
        assertEquals(10, config.ancLevel)
        assertEquals(3, config.transparencyLevel)
        assertEquals(250, config.activationDelayMs)
        assertEquals(3_000, config.deactivationDelayMs)
        assertTrue(config.validationError() == null)
    }
}
