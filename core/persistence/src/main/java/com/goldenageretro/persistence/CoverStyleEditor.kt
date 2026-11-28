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
 * The global cover-style choice for one editor (IMPLEMENTATION-BASELINE-283; INV-89–96), on the shared single-field
 * protocol ([SingleFieldEditor]). Opening only reads: the durable value and any unresolved cover-style draft, which is
 * shown for inspection and never executed. [select] is the ordinary edit: shown pending at once, submitted with no Save
 * step, and [CoverStyleStatus.Kept] only on the store's own receipt for that exact operation. A failed or uncertain
 * choice stays visible; where it can be retried it is also retained as an appearance draft so it survives process
 * death, and when even that is refused nothing claims it was retained. [retry] resubmits exactly the shown operation
 * (same identity, same expected revision), so it resolves an uncertain outcome through its receipt and can never
 * overwrite a newer revision. [useCurrent] is the explicit disposition that drops the unsaved intent and its draft and
 * shows the current durable value; nothing reverts automatically. [close] detaches only this editor: the shared store,
 * queue and any admitted work carry on.
 */
class CoverStyleEditor private constructor(private val field: SingleFieldEditor<CoverStyleView>) {
    /** What to show; observing it is optional and never needed for a choice to be written. */
    val state: StateFlow<CoverStyleView> = field.state

    /** Shows [style] pending and submits it as an ordinary edit; the store's receipt alone makes it Kept. */
    suspend fun select(style: CoverStyle) = field.edit { FieldValue.CoverStyleValue(style) }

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
        private val KEY = SettingKey.CoverStyle

        /** The fixed draft workspace for this one global field; it names no screen, file or user content. */
        internal val DRAFT_WORKSPACE: UUID =
            UUID.nameUUIDFromBytes("goldenage-retro/appearance.coverStyle/drafts".toByteArray(Charsets.UTF_8))

        private val SLOT = FieldSlot(KEY, DRAFT_WORKSPACE, DraftKind.AppearancePreview)

        /** An editor on the app's shared store; read-only until [select], [retry] or [useCurrent]. */
        suspend fun open(context: Context): CoverStyleOpen =
            SingleFieldEditor.guarded(CoverStyleOpen.Unavailable) {
                opened(DurableStore.open(context.applicationContext, STORE_NAME), null)
            }

        internal suspend fun forTesting(store: DurableStore, queue: EditQueue? = null): CoverStyleOpen =
            SingleFieldEditor.guarded(CoverStyleOpen.Unavailable) { opened(store, queue) }

        /**
         * The verified durable style while collected: one removable user_field observer, whose hints only trigger an
         * exact read; an unset value is the bundled [CoverStyle.Flat]. Emits null when the store or value is
         * unavailable, and ends when its database closes. No polling and no write.
         */
        fun observe(context: Context): Flow<CoverStyle?> =
            SingleFieldEditor.observing(KEY, { DurableStore.open(context.applicationContext, STORE_NAME) }, ::styleOf)

        internal fun observe(store: DurableStore): Flow<CoverStyle?> =
            SingleFieldEditor.observing(KEY, { store }, ::styleOf)

        private suspend fun opened(store: DurableStore, queue: EditQueue?): CoverStyleOpen {
            val edits = queue ?: store.edits()
            val snapshot = store.snapshot()
            val drafts = store.drafts(DRAFT_WORKSPACE).filter(SLOT::owns)
            val field = SingleFieldEditor(store, edits, snapshot, drafts, SLOT, ::viewOf)
            return CoverStyleOpen.Opened(CoverStyleEditor(field))
        }

        private fun viewOf(desired: FieldValue, durable: FieldValue, status: FieldStatus, failure: FieldFailure?,
            sequence: Long) =
            CoverStyleView(styleOf(desired), styleOf(durable), statusOf(status), failure?.let(::failureOf), sequence)

        /** Unset is the bundled flat default in presentation only; it is never written as a choice. */
        private fun styleOf(value: FieldValue): CoverStyle = (value as? FieldValue.CoverStyleValue)?.style ?: CoverStyle.Flat

        private fun statusOf(status: FieldStatus): CoverStyleStatus = when (status) {
            FieldStatus.Kept -> CoverStyleStatus.Kept
            FieldStatus.Pending -> CoverStyleStatus.Pending
            FieldStatus.Failed -> CoverStyleStatus.Failed
        }

        private fun failureOf(failure: FieldFailure): CoverStyleFailure = when (failure) {
            FieldFailure.Unavailable -> CoverStyleFailure.Unavailable
            FieldFailure.Conflict -> CoverStyleFailure.Conflict
            FieldFailure.Busy -> CoverStyleFailure.Busy
            FieldFailure.Unknown -> CoverStyleFailure.Unknown
            FieldFailure.Closed -> CoverStyleFailure.Closed
            FieldFailure.Invalid -> CoverStyleFailure.Invalid
        }
    }
}
