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

internal data class ManualFollowView(val id: Any = Any(), val desired: Boolean = false, val saved: Boolean? = null,
    val effective: Boolean = false, val loaded: Boolean = false, val pending: Boolean = false,
    val failed: Boolean = false, val recovered: Boolean = false, val retained: Boolean = false,
    val unreadable: Boolean = false, val clearFailed: Boolean = false) {
    val hasLiveEdit: Boolean get() = (pending || failed) && !recovered
    val unretainedFailure: Boolean get() = failed && !retained && !unreadable && !clearFailed
}

/** One app-owned field holder: removing a view never cancels an accepted edit. */
internal class ManualFollowSelection private constructor(private val files: ManualFollowStorage) {
    private val initial = ManualFollowStorage.cached(files.key)
    private val snapshots = MutableStateFlow(initial?.let { fromStored(it, Any()) } ?: ManualFollowView())
    val state = snapshots.asStateFlow()
    private val serial = Mutex()
    @Volatile private var latest: Any = snapshots.value.id
    private var started = false
    private var write: Job? = null

    @MainThread fun load() {
        if (started) return
        started = true
        refresh(latest)
    }

    @MainThread fun toggle(id: Any, save: (Boolean) -> Boolean): Boolean? {
        val before = snapshots.value
        if (id !== latest || !before.loaded || before.unreadable) return null
        val desired = !before.desired
        submit(desired, save)
        return desired
    }

    @MainThread fun retry(id: Any, save: (Boolean) -> Boolean): Boolean? {
        val before = snapshots.value
        if (id !== latest) return null
        return if (before.unreadable) { refresh(latest); null }
        else { submit(before.desired, save); before.desired }
    }

    @MainThread private fun submit(desired: Boolean, save: (Boolean) -> Boolean) {
        val id = Any()
        latest = id
        val stamp = ManualFollowStorage.stamp()
        snapshots.value = snapshots.value.copy(id = id, desired = desired, effective = desired,
            pending = true, failed = false, recovered = false, clearFailed = false)
        write?.cancel()
        write = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            serial.withLock {
                val result = withContext(Dispatchers.IO) {
                    files.attempt(desired, { latest === id && ManualFollowStorage.stamp() === stamp }, save)
                }
                if (latest === id && ManualFollowStorage.stamp() === stamp) {
                    snapshots.value = snapshots.value.copy(saved = if (result.kept) desired else snapshots.value.saved,
                        pending = false, failed = !result.kept || !result.retired,
                        retained = !result.kept && result.retained, clearFailed = result.kept && !result.retired)
                }
            }
        }
    }

    @MainThread fun useSaved(id: Any) {
        if (id !== latest) return
        val next = Any()
        latest = next
        val stamp = ManualFollowStorage.stamp()
        snapshots.value = snapshots.value.copy(id = next, pending = true)
        write?.cancel()
        write = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            serial.withLock {
                val result = withContext(Dispatchers.IO) {
                    files.useSaved { latest === next && ManualFollowStorage.stamp() === stamp }
                }
                if (latest === next && ManualFollowStorage.stamp() === stamp && result != null) {
                    snapshots.value = fromStored(result.first, next).copy(pending = false,
                        clearFailed = !result.second, failed = !result.second || result.first.saved == null)
                }
            }
        }
    }

    private fun refresh(id: Any, preserveLive: Boolean = false) {
        val stamp = ManualFollowStorage.stamp()
        val before = snapshots.value
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val stored = withContext(Dispatchers.IO) { files.snapshot() }
            if (latest === id && ManualFollowStorage.stamp() === stamp) {
                val restored = fromStored(stored, id)
                snapshots.value = if (preserveLive && before.hasLiveEdit) {
                    restored.copy(desired = before.desired, effective = before.effective, failed = true)
                } else restored
            }
        }
    }

    private fun invalidate(): Any = Any().also { latest = it }

    companion object {
        private val opening = Any()
        private var shared: ManualFollowSelection? = null
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        private fun fromStored(stored: ManualFollowStored, id: Any) = ManualFollowView(id = id,
            desired = stored.draft ?: stored.saved ?: false, saved = stored.saved, effective = stored.saved ?: false,
            loaded = true, failed = stored.unreadable || (stored.draft != null && stored.draft != stored.saved),
            recovered = stored.draft != null, retained = stored.draft != null, unreadable = stored.unreadable)

        fun open(context: Context): ManualFollowSelection = synchronized(opening) {
            val files = ManualFollowStorage(context)
            val known = shared
            if (known != null) {
                check(known.files.key == files.key)
                known
            } else ManualFollowSelection(files).also { shared = it }
        }

        fun peek(key: String): Boolean? = synchronized(opening) {
            shared?.takeIf { it.files.key == key }?.snapshots?.value?.effective
        }

        fun invalidated(key: String) {
            val known = synchronized(opening) { shared?.takeIf { it.files.key == key } } ?: return
            known.invalidate()
        }

        fun changed(key: String, preserveLive: Boolean = false) {
            val known = synchronized(opening) { shared?.takeIf { it.files.key == key } } ?: return
            val id = known.invalidate()
            scope.launch(start = CoroutineStart.UNDISPATCHED) { known.refresh(id, preserveLive) }
        }
    }
}
