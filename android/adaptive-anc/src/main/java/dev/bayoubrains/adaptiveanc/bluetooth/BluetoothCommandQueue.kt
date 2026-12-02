/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.bluetooth

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One Soundcore command at a time. OpenSCQ30's packet IO also waits for the
 * matching response before the next write is useful; overlapping writes on
 * one RFCOMM socket corrupt framing.
 */
class BluetoothCommandQueue {
    private val mutex = Mutex()

    suspend fun <T> submit(block: suspend () -> T): T = mutex.withLock { block() }
}
