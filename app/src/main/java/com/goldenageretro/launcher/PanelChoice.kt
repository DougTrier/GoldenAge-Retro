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
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class LibraryPanel { ContinuePlaying, RecentlyAdded, ClockAndBattery, Achievements }

internal data class PendingPanels(val id: String, val base: String?, val selected: Set<LibraryPanel>)
internal data class StoredPanels(val saved: Set<LibraryPanel>?, val draft: PendingPanels?, val unreadable: Boolean,
    val epoch: Any)
internal data class PanelAttempt(val kept: Boolean = false, val retained: Boolean = false,
    val retired: Boolean = false, val conflict: Boolean = false, val operation: PendingPanels? = null)

/** One fixed field, its inspection-only intent and serialized verified file publication (baseline818). */
internal class PanelChoice(context: Context) {
    private val files = PanelChoiceFiles(context.applicationContext.filesDir)
    val key: String = context.applicationContext.filesDir.absolutePath
    private val owner = synchronized(owners) { owners.getOrPut(key) { Owner() } }
    val changes = owner.changes.asStateFlow()

    fun read(): Set<LibraryPanel> = synchronized(owner) { files.saved()?.let(PanelChoiceCodec::decode) ?: emptySet() }
    fun backupValue(): String? = synchronized(owner) { files.saved() }
    fun snapshot(): StoredPanels = synchronized(owner) { files.snapshot(owner.epoch) }
    fun current(epoch: Any): Boolean = owner.epoch === epoch

    /** Only a current explicit confirmation may reset unreadable Saved choices; retain all old entries. */
    fun reset(epoch: Any): Pair<StoredPanels, Boolean> = synchronized(owner) {
        val before = files.snapshot(owner.epoch)
        if (owner.epoch !== epoch || before.saved != null) return@synchronized before to false
        owner.epoch = Any()
        val reset = PanelChoiceRecovery(File(key)).reset()
        owner.changes.value = Any()
        files.snapshot(owner.epoch) to reset
    }

    /** Direct saves/restores are new explicit operations and invalidate old UI submissions before I/O. */
    fun save(on: Set<LibraryPanel>): Boolean = synchronized(owner) {
        owner.epoch = Any()
        val result = fresh(on) { true }
        owner.changes.value = Any()
        result.kept && result.retired
    }

    fun attempt(on: Set<LibraryPanel>, current: () -> Boolean): PanelAttempt = synchronized(owner) {
        val result = fresh(on, current)
        owner.changes.value = Any()
        result
    }

    fun retry(operation: PendingPanels, current: () -> Boolean): PanelAttempt = synchronized(owner) {
        val result = guardedPanels(operation) {
            if (!current()) return@guardedPanels PanelAttempt(conflict = true, operation = operation)
            val pending = files.pending()
            val raw = files.saved()
            val sameOperation = pending == null || pending == operation
            val sameBasis = PanelChoiceCodec.basis(raw) == operation.base
            val ownPublished = pending == operation && raw == PanelChoiceCodec.encode(operation.selected)
            if (!sameOperation || (!sameBasis && !ownPublished)) {
                return@guardedPanels PanelAttempt(conflict = true, operation = operation)
            }
            commit(operation, current)
        }
        owner.changes.value = Any()
        result
    }

    /** Explicit disposition never deletes a newer operation belonging to another submission. */
    fun useSaved(operation: PendingPanels?, epoch: Any): Pair<StoredPanels, Boolean> = synchronized(owner) {
        val before = files.snapshot(owner.epoch)
        val allowed = before.saved != null && when {
            before.unreadable -> owner.epoch === epoch
            before.draft == null -> true
            else -> before.draft == operation
        }
        val cleared = allowed && files.clearPending()
        owner.changes.value = Any()
        files.snapshot(owner.epoch) to cleared
    }

    private fun fresh(on: Set<LibraryPanel>, current: () -> Boolean): PanelAttempt = guardedPanels(null) {
        if (!current()) return@guardedPanels PanelAttempt(conflict = true)
        val raw = files.saved()
        // Refuse unreadable retained intent; only an explicit disposition may remove it.
        files.pending()
        val operation = PendingPanels(UUID.randomUUID().toString(), PanelChoiceCodec.basis(raw), on.toSet())
        commit(operation, current)
    }

    private fun commit(operation: PendingPanels, current: () -> Boolean): PanelAttempt = guardedPanels(operation) {
        if (!current()) return@guardedPanels PanelAttempt(conflict = true, operation = operation)
        val retained = files.write(PENDING, PanelChoiceCodec.draftBytes(operation))
        if (!retained || !current()) {
            return@guardedPanels PanelAttempt(retained = retained, operation = operation)
        }
        val kept = files.write(SAVED, PanelChoiceCodec.encode(operation.selected))
        val retired = kept && files.pending() == operation && files.clearPending()
        PanelAttempt(kept, retained && !retired, retired, operation = operation)
    }

    private class Owner {
        @Volatile var epoch: Any = Any()
        val changes = MutableStateFlow(Any())
    }

    companion object {
        const val SAVED = "panels-choice"
        const val PENDING = "panels-choice.pending"
        private val owners = mutableMapOf<String, Owner>()

        fun decode(raw: String): Set<LibraryPanel> = PanelChoiceCodec.decode(raw)
    }
}

private fun guardedPanels(operation: PendingPanels?, action: () -> PanelAttempt): PanelAttempt = try {
    action()
} catch (_: IOException) { PanelAttempt(operation = operation) }
  catch (_: SecurityException) { PanelAttempt(operation = operation) }
