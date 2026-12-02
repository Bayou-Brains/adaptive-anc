/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc

import android.app.Application
import dev.bayoubrains.adaptiveanc.bluetooth.AndroidBluetoothConnector
import dev.bayoubrains.adaptiveanc.bluetooth.BluetoothConnectionManager
import dev.bayoubrains.adaptiveanc.bluetooth.EarbudController
import dev.bayoubrains.adaptiveanc.data.AndroidLogSink
import dev.bayoubrains.adaptiveanc.data.DataStoreSettingsRepository
import dev.bayoubrains.adaptiveanc.data.DiagnosticsLog
import dev.bayoubrains.adaptiveanc.data.ProfileRepository
import dev.bayoubrains.adaptiveanc.data.RoomNoiseHistoryRepository
import dev.bayoubrains.adaptiveanc.engine.AdaptiveAncEngine
import dev.bayoubrains.adaptiveanc.engine.SystemMonotonicClock
import dev.bayoubrains.adaptiveanc.session.MonitoringSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class AdaptiveAncApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

class AppContainer(application: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val clock = SystemMonotonicClock()
    val diagnostics = DiagnosticsLog(clock, sink = AndroidLogSink())
    val settings = DataStoreSettingsRepository(application)
    val profiles = ProfileRepository(
        loadText = { profileFile(application).takeIf { it.exists() }?.readText() },
        saveText = { text -> profileFile(application).writeText(text) },
    )
    val history = RoomNoiseHistoryRepository(application)
    val bluetooth = BluetoothConnectionManager(
        connector = AndroidBluetoothConnector(application) { message ->
            diagnostics.debug("bluetooth", message)
        },
        scope = scope,
    )
    val earbuds = EarbudController(trace = { message -> diagnostics.debug("bt", message) })
    val engine = AdaptiveAncEngine(clock)
    val session = MonitoringSession(
        context = application,
        scope = scope,
        clock = clock,
        engine = engine,
        earbuds = earbuds,
        settings = settings,
        history = history,
        diagnostics = diagnostics,
    )

    init {
        scope.launch {
            bluetooth.transport.collect { transport ->
                if (transport == null) {
                    earbuds.detach()
                } else {
                    earbuds.attach(transport, scope)
                    diagnostics.log("bluetooth", "RFCOMM link open")
                    earbuds.refreshState()
                }
            }
        }
        scope.launch {
            earbuds.manualChanges.collect { change ->
                val config = settings.current().config
                engine.noteUserOverride(clock.nowMs(), config)
                diagnostics.log("manual", "Device changed mode to ${change.mode.displayLabel()}")
            }
        }
        scope.launch {
            bluetooth.status.collect { status ->
                diagnostics.log("bluetooth", status.toString())
            }
        }
    }

    private fun profileFile(application: Application) = File(application.filesDir, "profiles.json")
}
