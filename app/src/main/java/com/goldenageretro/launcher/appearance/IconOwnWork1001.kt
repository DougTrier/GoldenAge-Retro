/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.annotation.MainThread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Bounded app-owned work, serialized before I/O dispatch rather than parking an I/O thread per view. */
internal object IconOwnWork1001 {
    private const val CAPACITY = 8
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val serial = Mutex()
    private var admitted = 0

    @MainThread fun admit1001(work: suspend () -> Unit): Boolean {
        if (admitted >= CAPACITY) return false
        admitted++
        scope.launch {
            try { serial.withLock { work() } }
            finally { admitted-- }
        }
        return true
    }
}
