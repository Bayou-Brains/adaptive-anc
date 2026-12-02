/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 *
 * In-memory ring buffer. Entries are also mirrored to logcat by [LogSink]
 * when the app supplies one. Raw audio, serial numbers, and packet bodies
 * are not written here.
 */
package dev.bayoubrains.adaptiveanc.data

import dev.bayoubrains.adaptiveanc.engine.MonotonicClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

data class DiagnosticEvent(
    val monotonicMs: Long,
    val epochMs: Long,
    val level: LogLevel,
    val category: String,
    val message: String,
)

fun interface LogSink {
    fun write(level: LogLevel, tag: String, message: String)
}

class DiagnosticsLog(
    private val clock: MonotonicClock,
    private val epochClock: () -> Long = System::currentTimeMillis,
    private val capacity: Int = 400,
    private val sink: LogSink = LogSink { _, _, _ -> },
) {
    private val eventsState = MutableStateFlow<List<DiagnosticEvent>>(emptyList())
    val events: StateFlow<List<DiagnosticEvent>> = eventsState.asStateFlow()

    fun log(category: String, message: String) = write(LogLevel.INFO, category, message)

    fun debug(category: String, message: String) = write(LogLevel.DEBUG, category, message)

    fun info(category: String, message: String) = write(LogLevel.INFO, category, message)

    fun warn(category: String, message: String) = write(LogLevel.WARN, category, message)

    fun error(category: String, message: String) = write(LogLevel.ERROR, category, message)

    fun exportText(): String = eventsState.value.joinToString(separator = "\n") { event ->
        "${timestamp(event.epochMs)} ${event.level} ${event.category} ${event.message}"
    }

    fun clear() {
        eventsState.value = emptyList()
    }

    private fun write(level: LogLevel, category: String, message: String) {
        val event = DiagnosticEvent(
            monotonicMs = clock.nowMs(),
            epochMs = epochClock(),
            level = level,
            category = category,
            message = message,
        )
        eventsState.update { current -> (current + event).takeLast(capacity) }
        sink.write(level, category, message)
    }

    companion object {
        fun timestamp(epochMs: Long): String =
            SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(epochMs))
    }
}
