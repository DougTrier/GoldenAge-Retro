/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * The systems switched off the Random game's reels, for one editor (IMPLEMENTATION-BASELINE-682; INV-585), on the
 * shared single-field protocol ([SingleFieldEditor]) that [CoverStyleEditor] uses too. Opening only reads: the durable
 * set and any unresolved draft, which is shown for inspection and never executed. [switch] is the ordinary edit: the
 * new set is shown pending at once, submitted with no Save step, and [ReelSystemsStatus.Kept] only on the store's own
 * receipt for that exact operation. A switch made while another is still pending builds on the shown set and waits on
 * that write's actual revision, so quick switches never lose one. A failed or uncertain choice stays visible; where it
 * can be retried it is also retained as a setting draft ([DraftKind.SettingPreview]) so it survives process death, and
 * when even that is refused nothing claims it was retained. [retry] resubmits exactly the shown operation (same
 * identity, same expected revision), so it resolves an uncertain outcome through its receipt and can never overwrite a
 * newer revision. [useCurrent] is the explicit disposition that drops the unsaved intent and its draft and shows the
 * current durable value; nothing reverts automatically. [close] detaches only this editor: the shared store, queue and
 * any admitted work carry on.
 */
class ReelSystemsEditor private constructor(private val field: SingleFieldEditor<ReelSystemsView>) {
    /** What to show; observing it is optional and never needed for a choice to be written. */
    val state: StateFlow<ReelSystemsView> = field.state

    /**
     * Switches [system] on or off the reels: the shown set with [system] added or removed, shown pending and submitted as
     * an ordinary edit; the store's receipt alone makes it Kept. A system the shipped table does not know is refused.
     */
    suspend fun switch(system: String, on: Boolean) = field.edit { desired ->
        // The shown (desired) set, not the durable one: a quick second switch builds on the first.
        val shownOff = offOf(desired)
        FieldValue.SystemSet.of(if (on) shownOff - system else shownOff + system)?.takeIf { it.systems != shownOff }
    }

    /**
     * Resubmits exactly the shown failed operation, or, for an inspected draft with no newer local choice, applies the
     * draft's own preview at its own base revision. Either can only conflict with a newer revision, never overwrite it.
     */
    suspend fun retry() = field.retry()

    /**
     * The explicit disposition of an unsaved choice: its retained draft is discarded and the current durable value is
     * read and shown as Kept. Refused while a write is pending; a refused discard keeps the draft and says why.
     */
    suspend fun useCurrent() = field.useCurrent()

    /** Refuses new choices from this editor; admitted ones still finish on the store, which stays open. */
    fun close() = field.close()

    companion object {
        private const val STORE_NAME = "goldenage-retro.db"
        private val KEY = SettingKey.ReelSystemsOff

        /** The fixed draft workspace for this one global field; it names no screen, file or user content. */
        internal val DRAFT_WORKSPACE: UUID =
            UUID.nameUUIDFromBytes("goldenage-retro/random.reelSystemsOff/drafts".toByteArray(Charsets.UTF_8))

        private val SLOT = FieldSlot(KEY, DRAFT_WORKSPACE, DraftKind.SettingPreview)

        /** Whether [system] can be switched off: only systems the shipped platform table knows. */
        fun switchable(system: String): Boolean = FieldValue.SystemSet.of(setOf(system)) != null

        /** An editor on the app's shared store; read-only until [switch], [retry] or [useCurrent]. */
        suspend fun open(context: Context): ReelSystemsOpen =
            SingleFieldEditor.guarded(ReelSystemsOpen.Unavailable) {
                opened(DurableStore.open(context.applicationContext, STORE_NAME), null)
            }

        internal suspend fun forTesting(store: DurableStore, queue: EditQueue? = null): ReelSystemsOpen =
            SingleFieldEditor.guarded(ReelSystemsOpen.Unavailable) { opened(store, queue) }

        /**
         * The verified durable set of switched-off systems while collected: one removable user_field observer, whose
         * hints only trigger an exact read; an unset value is no system switched off. Emits null when the store or
         * value is unavailable, and ends when its database closes. No polling and no write.
         */
        fun observe(context: Context): Flow<Set<String>?> =
            SingleFieldEditor.observing(KEY, { DurableStore.open(context.applicationContext, STORE_NAME) }, ::offOf)

        internal fun observe(store: DurableStore): Flow<Set<String>?> =
            SingleFieldEditor.observing(KEY, { store }, ::offOf)

        private suspend fun opened(store: DurableStore, queue: EditQueue?): ReelSystemsOpen {
            val edits = queue ?: store.edits()
            val snapshot = store.snapshot()
            val drafts = store.drafts(DRAFT_WORKSPACE).filter(SLOT::owns)
            val field = SingleFieldEditor(store, edits, snapshot, drafts, SLOT, ::viewOf)
            return ReelSystemsOpen.Opened(ReelSystemsEditor(field))
        }

        private fun viewOf(desired: FieldValue, durable: FieldValue, status: FieldStatus, failure: FieldFailure?,
            sequence: Long) =
            ReelSystemsView(offOf(desired), offOf(durable), statusOf(status), failure?.let(::failureOf), sequence)

        /** Unset is no system switched off, in presentation only; it is never written as a choice. */
        private fun offOf(value: FieldValue): Set<String> = (value as? FieldValue.SystemSet)?.systems ?: emptySet()

        private fun statusOf(status: FieldStatus): ReelSystemsStatus = when (status) {
            FieldStatus.Kept -> ReelSystemsStatus.Kept
            FieldStatus.Pending -> ReelSystemsStatus.Pending
            FieldStatus.Failed -> ReelSystemsStatus.Failed
        }

        private fun failureOf(failure: FieldFailure): ReelSystemsFailure = when (failure) {
            FieldFailure.Unavailable -> ReelSystemsFailure.Unavailable
            FieldFailure.Conflict -> ReelSystemsFailure.Conflict
            FieldFailure.Busy -> ReelSystemsFailure.Busy
            FieldFailure.Unknown -> ReelSystemsFailure.Unknown
            FieldFailure.Closed -> ReelSystemsFailure.Closed
            FieldFailure.Invalid -> ReelSystemsFailure.Invalid
        }
    }
}
