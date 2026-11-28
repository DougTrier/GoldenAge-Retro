/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hardware

import androidx.annotation.MainThread
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class VariantSelectionState(val value: String? = null, val pending: Boolean = false,
    val failed: Boolean = false)

/** One app-owned profile presentation: a view's removal never cancels its accepted edit. */
internal class DeviceVariantSelection(private val profileId: String, private val store: DeviceVariantChoice,
    private val io: CoroutineDispatcher) {
    private val snapshots = MutableStateFlow(VariantSelectionState())
    val state = snapshots.asStateFlow()
    private val writing = Mutex()
    @Volatile private var latest: Any? = null
    private var started = false
    private var write: Job? = null

    /** Called from a committed composition, once per holder; a late read never replaces an admitted intent. */
    @MainThread fun load() {
        if (started) return
        started = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val value = withContext(io) { store.read(profileId) }
            if (latest == null) snapshots.value = VariantSelectionState(value)
        }
    }

    /** Admit on the UI thread before I/O dispatch; superseded waits are cancelled without abandoning newer work. */
    @MainThread fun choose(value: String) {
        val intent = Any()
        latest = intent
        snapshots.value = VariantSelectionState(value, pending = true)
        write?.cancel()
        write = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            writing.withLock {
                val saved = withContext(io) {
                    store.writeWhileCurrent(profileId, value) { latest === intent }
                }
                if (latest === intent) snapshots.value = VariantSelectionState(value, failed = saved != true)
            }
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }
}
