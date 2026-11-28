/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal sealed interface TransferDiscardState {
    data object Idle : TransferDiscardState
    data class Working(val request: Any) : TransferDiscardState
    data class Done(val request: Any, val removed: Int) : TransferDiscardState
    data class Failed(val request: Any) : TransferDiscardState
}

/** Explicit discard owner, independent of the screen that observes its result. */
internal class TransferDiscardWork {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutable = MutableStateFlow<TransferDiscardState>(TransferDiscardState.Idle)
    val state = mutable.asStateFlow()

    @Synchronized fun start(remove: () -> Int): Boolean {
        if (mutable.value is TransferDiscardState.Working) return false
        val request = Any()
        val running = TransferDiscardState.Working(request)
        mutable.value = running
        scope.launch {
            val result = try { TransferDiscardState.Done(request, remove()) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { TransferDiscardState.Failed(request) }
            synchronized(this@TransferDiscardWork) {
                if (mutable.value === running) mutable.value = result
            }
        }
        return true
    }
}
