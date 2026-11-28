/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.ComponentName
import android.content.Context
import androidx.annotation.MainThread
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Application-owned desired state. A view can leave without canceling its accepted edit or losing its failure. */
internal class IconOwnHolder1001(private val component: ComponentName,
    private val retain: (IconOwnHolder1001, Boolean) -> Unit) {
    private val snapshots = MutableStateFlow(IconOwnView1001())
    val state = snapshots.asStateFlow()
    private var storage: IconOwnStorage1001? = null
    private var loading = false
    private var refreshQueued = false

    private fun publish1001(view: IconOwnView1001) {
        snapshots.value = view
        retain(this, view.hasIntent || view.pending)
    }

    @MainThread fun load1001(context: Context) {
        if (loading || snapshots.value.pending) { refreshQueued = true; return }
        loading = true
        refreshQueued = false
        val id = snapshots.value.id
        val admitted = IconOwnWork1001.admit1001 {
            try { read1001(context, id) }
            catch (_: IOException) { unavailable1001(id) }
            catch (_: SecurityException) { unavailable1001(id) }
            finally {
                loading = false
                if (refreshQueued && !snapshots.value.pending) load1001(context)
            }
        }
        if (!admitted) {
            loading = false
            publish1001(snapshots.value.copy(id = Any(), available = true, busy = true, failed = true))
        }
    }

    private suspend fun read1001(context: Context, id: Any) {
        val read = withContext(Dispatchers.IO) {
            val files = storage ?: IconOwnStorage1001(context.applicationContext.filesDir, component)
            Triple(files, files.snapshot1001(context), IconPacks.chosen(context) != null)
        }
        if (snapshots.value.id !== id) return
        storage = read.first
        val before = snapshots.value
        val after = mergeOwnView1001(before, read.second, read.third).copy(id = before.id)
        publish1001(if (after == before) before else after.copy(id = Any()))
    }

    private fun unavailable1001(id: Any) {
        if (snapshots.value.id !== id) return
        publish1001(snapshots.value.copy(id = Any(), available = true, failed = true, unreadable = true))
    }

    @MainThread fun choose1001(context: Context, lease: IconOwnLease1001, id: Any): Boolean {
        val before = admitted1001(lease, id)?.takeUnless { it.unreadable } ?: return false
        val desired = if (before.hasIntent) before.desired else before.saved != true
        val retry = before.operation.takeIf { before.hasIntent && !before.recovered && !before.conflict }
        return start1001(context, before, desired, false) { files, next ->
            files.attempt1001(context, desired, before.stamp, { snapshots.value.id === next }, retry)
        }
    }

    @MainThread fun discard1001(context: Context, lease: IconOwnLease1001, id: Any): Boolean {
        val before = admitted1001(lease, id) ?: return false
        return start1001(context, before, before.desired, true) { files, next ->
            files.discard1001(context, before.stamp, before.operation) { snapshots.value.id === next }
        }
    }

    private fun admitted1001(lease: IconOwnLease1001, id: Any): IconOwnView1001? = snapshots.value.takeIf {
        lease.active && it.id === id && it.loaded && !it.pending && storage != null
    }

    private fun start1001(context: Context, before: IconOwnView1001, desired: Boolean, discard: Boolean,
        write: (IconOwnStorage1001, Any) -> OwnIconAttempt1001): Boolean {
        val files = storage ?: return false
        val next = Any()
        val hasIntent = !discard || before.hasIntent
        publish1001(before.copy(id = next, desired = desired, hasIntent = hasIntent, pending = true,
            failed = false, busy = false))
        val admitted = IconOwnWork1001.admit1001 {
            val result = withContext(Dispatchers.IO) { write(files, next) }
            finish1001(context, next, desired, discard, result)
        }
        if (!admitted) publish1001(snapshots.value.copy(id = Any(), pending = false, failed = true,
            retained = before.retained && before.hasIntent, busy = true))
        return admitted
    }

    private fun finish1001(context: Context, id: Any, desired: Boolean, discard: Boolean,
        result: OwnIconAttempt1001) {
        val before = snapshots.value
        if (before.id !== id) return
        val after = finishOwnView1001(before, desired, discard, result)
        publish1001(after)
        val discarded = discard && !after.hasIntent
        if (after.conflict || discarded || refreshQueued) load1001(context)
    }
}
