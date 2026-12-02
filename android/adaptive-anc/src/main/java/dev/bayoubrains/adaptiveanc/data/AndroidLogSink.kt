/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.data

import android.util.Log

/** Mirrors in-app diagnostics to `adb logcat -s AdaptiveANC`. */
class AndroidLogSink : LogSink {
    override fun write(level: LogLevel, tag: String, message: String) {
        val line = "$tag $message"
        when (level) {
            LogLevel.DEBUG -> Log.d(LOGCAT_TAG, line)
            LogLevel.INFO -> Log.i(LOGCAT_TAG, line)
            LogLevel.WARN -> Log.w(LOGCAT_TAG, line)
            LogLevel.ERROR -> Log.e(LOGCAT_TAG, line)
        }
    }

    companion object {
        const val LOGCAT_TAG = "AdaptiveANC"
    }
}
