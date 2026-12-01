/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 *
 * In-memory only. Entries name commands and outcomes. They do not store
 * serial numbers, raw microphone audio, or full state packets.
 */
package dev.bayoubrains.adaptiveanc.data

import dev.bayoubrains.adaptiveanc.engine.MonotonicClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class DiagnosticEvent(
    val monotonicMs: Long,
    val epochMs: Long,
    val category: String,
    val message: String,
)

class DiagnosticsLog(
    private val clock: MonotonicClock,
    private val epochClock: () -> Long = System::currentTimeMillis,
    private val capacity: Int = 400,
) {
    private val eventsState = MutableStateFlow<List<DiagnosticEvent>>(emptyList())
    val events: StateFlow<List<DiagnosticEvent>> = eventsState.asStateFlow()

    fun log(category: String, message: String) {
        val event = DiagnosticEvent(clock.nowMs(), epochClock(), category, message)
        val next = (eventsState.value + event).takeLast(capacity)
        eventsState.value = next
    }

    fun clear() {
        eventsState.value = emptyList()
    }
}
