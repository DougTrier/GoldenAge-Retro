/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import androidx.annotation.MainThread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class PanelChoiceView(val id: Any = Any(), val epoch: Any? = null,
    val desired: Set<LibraryPanel> = emptySet(), val saved: Set<LibraryPanel>? = null,
    val loaded: Boolean = false, val pending: Boolean = false, val failed: Boolean = false,
    val recovered: Boolean = false, val retained: Boolean = false, val unreadable: Boolean = false,
    val conflict: Boolean = false, val operation: PendingPanels? = null, val edited: Boolean = false,
    val clearFailed: Boolean = false, val recoveryDone: Boolean = false, val recoveryFailed: Boolean = false) {
    val knownDesired: Boolean get() = edited || recovered
    val reviewDesired: Boolean get() = !unreadable || saved != null || knownDesired
    val recoverable: Boolean get() = unreadable && saved == null
}

/** One app-owned editor per trusted root; accepted writes outlive views and failed intent never becomes effective. */
internal class PanelChoiceEditor private constructor(private val files: PanelChoice) {
    private val serial = Mutex()
    private val snapshots = MutableStateFlow(PanelChoiceView())
    val state = snapshots.asStateFlow()
    @Volatile private var latest: Any = snapshots.value.id
    private var resetting = false

    init {
        scope.launch {
            files.changes.collect {
                val before = snapshots.value
                if (!resetting && (!before.loaded || before.epoch?.let(files::current) != true)) {
                    refresh(before, preserve = before.edited && (before.pending || before.failed))
                }
            }
        }
    }

    @MainThread fun toggle(id: Any, panel: LibraryPanel) {
        val before = snapshots.value
        if (id !== latest) return
        if (!before.loaded || before.unreadable || before.conflict) return
        val desired = if (panel in before.desired) before.desired - panel else before.desired + panel
        submit(before, desired, null)
    }

    @MainThread fun retry(id: Any) {
        val before = snapshots.value
        if (id !== latest) return
        if (!before.loaded || before.pending || before.conflict) return
        if (before.unreadable) refresh(before, preserve = before.edited)
        else submit(before, before.desired, before.operation)
    }

    @MainThread fun reset(id: Any) {
        val before = snapshots.value
        if (id !== latest || before.pending || !before.recoverable) return
        val epoch = before.epoch ?: return
        val next = Any()
        latest = next
        resetting = true
        snapshots.value = before.copy(id = next, pending = true, recoveryFailed = false)
        scope.launch {
            serial.withLock {
                val (stored, reset) = withContext(Dispatchers.IO) { files.reset(epoch) }
                finishReset(before, stored, reset, next)
            }
        }
    }

    private fun finishReset(before: PanelChoiceView, stored: StoredPanels, reset: Boolean, next: Any) {
        resetting = false
        if (latest !== next) return
        if (!files.current(stored.epoch)) {
            refresh(before, preserve = false)
            return
        }
        val restored = fromStored(stored, next)
        val known = !reset && stored.saved == null && before.knownDesired
        snapshots.value = restored.copy(recoveryDone = reset, recoveryFailed = !reset,
            failed = !reset || stored.unreadable, desired = if (known) before.desired else restored.desired,
            edited = known, operation = if (known) before.operation else restored.operation)
    }

    private fun submit(before: PanelChoiceView, desired: Set<LibraryPanel>, operation: PendingPanels?) {
        val id = Any()
        latest = id
        val epoch = before.epoch ?: return
        snapshots.value = before.copy(id = id, desired = desired, pending = true, failed = false,
            recovered = false, edited = true, clearFailed = false)
        scope.launch {
            serial.withLock {
                val result = withContext(Dispatchers.IO) {
                    val current = { latest === id && files.current(epoch) }
                    if (operation == null) files.attempt(desired, current) else files.retry(operation, current)
                }
                val stored = withContext(Dispatchers.IO) { files.snapshot() }
                if (latest === id && files.current(epoch)) {
                    snapshots.value = snapshots.value.copy(saved = stored.saved, pending = false,
                        failed = !result.kept || !result.retired || result.conflict,
                        retained = result.retained, unreadable = stored.unreadable,
                        conflict = result.conflict, operation = result.operation,
                        clearFailed = result.kept && !result.retired)
                }
            }
        }
    }

    @MainThread fun useSaved(id: Any) {
        val before = snapshots.value
        if (id !== latest || before.pending || before.saved == null) return
        val next = Any()
        latest = next
        val epoch = before.epoch ?: return
        snapshots.value = before.copy(id = next, pending = true)
        scope.launch {
            serial.withLock {
                val (stored, cleared) = withContext(Dispatchers.IO) { files.useSaved(before.operation, epoch) }
                if (latest === next) snapshots.value = fromStored(stored, next)
                    .copy(failed = !cleared || stored.unreadable, clearFailed = !cleared && stored.saved != null)
            }
        }
    }

    private fun refresh(before: PanelChoiceView, preserve: Boolean) {
        val id = Any()
        latest = id
        scope.launch {
            val stored = withContext(Dispatchers.IO) { files.snapshot() }
            if (latest === id && files.current(stored.epoch)) {
                val restored = fromStored(stored, id)
                snapshots.value = if (preserve) restored.copy(desired = before.desired, failed = true,
                    conflict = before.epoch != null && before.epoch !== stored.epoch,
                    operation = before.operation, recovered = false, edited = true) else restored
            }
        }
    }

    private fun fromStored(stored: StoredPanels, id: Any) = PanelChoiceView(id = id, epoch = stored.epoch,
        desired = stored.draft?.selected ?: stored.saved ?: emptySet(), saved = stored.saved, loaded = true,
        failed = stored.unreadable || stored.draft != null, recovered = stored.draft != null,
        retained = stored.draft != null, unreadable = stored.unreadable, operation = stored.draft)

    companion object {
        private val editors = mutableMapOf<String, PanelChoiceEditor>()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        fun open(context: Context): PanelChoiceEditor = synchronized(editors) {
            val files = PanelChoice(context)
            editors.getOrPut(files.key) { PanelChoiceEditor(files) }
        }
    }
}
