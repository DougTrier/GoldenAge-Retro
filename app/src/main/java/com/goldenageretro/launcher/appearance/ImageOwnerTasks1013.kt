/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Main-thread scope admission; accepted jobs drain through their resource-finally before shutdown. */
internal class ImageOwnerTasks1013(dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var closing = false
    private var pending = 0
    val active: Boolean get() = scope.isActive

    fun launch(block: suspend () -> Unit): Boolean {
        if (closing) return false
        pending++
        scope.launch {
            try { block() }
            finally {
                pending--
                if (closing && pending == 0) scope.cancel()
            }
        }
        return true
    }

    fun stopAfterAcceptedJobs() {
        closing = true
        if (pending == 0) scope.cancel()
    }
}
