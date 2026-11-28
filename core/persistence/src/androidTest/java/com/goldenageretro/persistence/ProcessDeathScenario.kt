/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID

/** Test-only, fixed semantic expectations; does not snapshot production output to create its oracle. */
internal enum class DeathFamily {
    Scalar, Undo, ApplyPreset, PresetUpdate, DraftStore, DraftAccept, NavigationPut, NavigationForget;

    fun cuts(): List<String> = listOf("BeforeBegin", "AfterPreconditions",
        if (this in setOf(Scalar, Undo, ApplyPreset, DraftAccept)) "AfterFieldWrite" else "AfterRecordWrite",
        "AfterReceiptWrite", "BeforeCommit", "AfterCommitBeforeReply", "AfterDurableReply") + when (this) {
        PresetUpdate, DraftStore -> listOf("AfterRetainedRemoval")
        DraftAccept -> listOf("AfterDraftDelete")
        else -> emptyList()
    }
}

internal class ProcessDeathScenario(val family: DeathFamily, private val session: UUID,
    private val generation: UUID, private val epoch: Long) {
    private val keys = listOf(SettingKey.ReducedMotion, SettingKey.UiSound)
    private fun id(role: String) = UUID.nameUUIDFromBytes("$session/$role".toByteArray(Charsets.UTF_8))
    val operationId: UUID get() = id("subject")
    private val isNavigation get() = family in setOf(DeathFamily.NavigationPut, DeathFamily.NavigationForget)
    private fun edit(role: String, revision: Long, motion: Boolean) = EditCommand(generation, epoch, id(role), keys[0].owner,
        listOf(FieldEdit(keys[0], revision, motion), FieldEdit(keys[1], revision, !motion)))
    private fun expectations(revision: Long) = keys.map { PresetFieldExpectation(it, revision) }
    private fun preset(role: String, action: PresetAction, revision: Long, fieldRevision: Long = 0, name: String? = null) =
        PresetCommand(generation, epoch, id(role), id("preset"), action, revision, name,
            if (action in setOf(PresetAction.Create, PresetAction.Update)) expectations(fieldRevision) else emptyList())
    private fun draft(role: String, expected: Long, raw: String, base: Long = 1, draftRole: String = "draft") =
        StoreDraftCommand(generation, epoch, id(role), id(draftRole), expected,
            DraftContent(id("workspace"), DraftKind.IncompleteInput, keys.map { DraftField(it, base, raw, DraftProblem.Incomplete) }))
    private fun slot(secondary: Boolean = false) = NavigationSlot(id("workspace"),
        if (secondary) NavigationSurface.Secondary else NavigationSurface.Primary, CheckpointKind.Manual)
    private fun pane(query: String) = PaneNavigation(ManualLocation(NavigationToken("manual.home"), 1, query))
    private fun navigation(role: String, expected: Long, query: String, navEpoch: Long = 1, secondary: Boolean = false) =
        NavigationCommand(generation, navEpoch, id(role), slot(secondary), expected, NavigationAction.Put, NavigationCodec.encode(pane(query)))
    private fun undo() = ScopedUndoCommand(generation, epoch, operationId, id("changed"), 2, keys)
    private fun apply() = ApplyPresetCommand(generation, epoch, operationId, id("preset"), 2, id("preset"), expectations(3))
    private fun accept() = FinishDraftCommand(generation, epoch, operationId, id("draft"), id("workspace"), 2, keys,
        FinishDraftAction.AcceptInput, listOf(DraftValue(keys[0], FieldValue.BooleanValue(true)), DraftValue(keys[1], FieldValue.BooleanValue(false))))
    private fun navSubject() = if (family == DeathFamily.NavigationForget)
        NavigationCommand(generation, 1, operationId, slot(), 1, NavigationAction.Forget)
        else navigation("subject", 1, "after")

    val revision: Long get() = when (family) {
        DeathFamily.Scalar -> 2
        DeathFamily.Undo, DeathFamily.DraftStore, DeathFamily.DraftAccept,
        DeathFamily.NavigationPut, DeathFamily.NavigationForget -> 3
        DeathFamily.ApplyPreset -> 4
        DeathFamily.PresetUpdate -> 6
    }
    val digest: String get() = when (family) {
        DeathFamily.Scalar -> edit("subject", 1, true).canonicalDigest()
        DeathFamily.Undo -> undo().digest()
        DeathFamily.ApplyPreset -> apply().digest()
        DeathFamily.PresetUpdate -> preset("subject", PresetAction.Update, 4, 5).digest()
        DeathFamily.DraftStore -> draft("subject", 2, "after").digest()
        DeathFamily.DraftAccept -> accept().digest()
        DeathFamily.NavigationPut, DeathFamily.NavigationForget -> navSubject().digest()
    }

    suspend fun prepare(store: DurableStore) {
        check(store.edit(edit("baseline", 0, false)) == EditResult.Durable(id("baseline"), 1))
        when (family) {
            DeathFamily.Scalar -> Unit
            DeathFamily.Undo -> check(store.edit(edit("changed", 1, true)) == EditResult.Durable(id("changed"), 2))
            DeathFamily.ApplyPreset, DeathFamily.PresetUpdate -> {
                check(store.changePreset(preset("preset", PresetAction.Create, 0, 1, "Original")) == PresetResult.Durable(id("preset"), 2))
                check(store.edit(edit("changed", 1, true)) == EditResult.Durable(id("changed"), 3))
                if (family == DeathFamily.PresetUpdate) {
                    check(store.changePreset(preset("old-update", PresetAction.Update, 2, 3)) == PresetResult.Durable(id("old-update"), 4))
                    check(store.edit(edit("changed-again", 3, false)) == EditResult.Durable(id("changed-again"), 5))
                }
            }
            DeathFamily.DraftStore, DeathFamily.DraftAccept ->
                check(store.storeDraft(draft("draft", 0, "before")) == DraftResult.Durable(id("draft"), 2))
            DeathFamily.NavigationPut, DeathFamily.NavigationForget -> {
                check(store.checkpoint(navigation("first", 0, "before")) == NavigationResult.Durable(id("first"), 1))
                check(store.checkpoint(navigation("second", 0, "other", secondary = true)) == NavigationResult.Durable(id("second"), 2))
            }
        }
        verify(store, 0)
    }

    suspend fun execute(store: DurableStore) {
        when (family) {
            DeathFamily.Scalar -> check(store.edit(edit("subject", 1, true)) == EditResult.Durable(operationId, revision))
            DeathFamily.Undo -> check(store.scopedUndo(undo()) == EditResult.Durable(operationId, revision))
            DeathFamily.ApplyPreset -> check(store.applyPreset(apply()) == EditResult.Durable(operationId, revision))
            DeathFamily.PresetUpdate -> check(store.changePreset(preset("subject", PresetAction.Update, 4, 5)) == PresetResult.Durable(operationId, revision))
            DeathFamily.DraftStore -> check(store.storeDraft(draft("subject", 2, "after")) == DraftResult.Durable(operationId, revision))
            DeathFamily.DraftAccept -> check(store.finishDraft(accept()) == DraftResult.Durable(operationId, revision))
            DeathFamily.NavigationPut, DeathFamily.NavigationForget -> check(store.checkpoint(navSubject()) == NavigationResult.Durable(operationId, revision))
        }
    }

    suspend fun advance(store: DurableStore) {
        when (family) {
            DeathFamily.Scalar, DeathFamily.Undo, DeathFamily.ApplyPreset, DeathFamily.DraftAccept -> {
                val motion = family in setOf(DeathFamily.Undo, DeathFamily.ApplyPreset)
                check(store.edit(edit("newer", revision, motion)) == EditResult.Durable(id("newer"), revision + 1))
                if (family == DeathFamily.DraftAccept)
                    check(store.storeDraft(draft("new-draft", 0, "later", 4, "new-draft")) == DraftResult.Durable(id("new-draft"), 5))
            }
            DeathFamily.PresetUpdate -> check(store.changePreset(preset("newer", PresetAction.Rename, 6, name = "Later")) == PresetResult.Durable(id("newer"), 7))
            DeathFamily.DraftStore -> check(store.storeDraft(draft("newer", 3, "later")) == DraftResult.Durable(id("newer"), 4))
            DeathFamily.NavigationPut, DeathFamily.NavigationForget -> check(store.checkpoint(navigation("newer",
                if (family == DeathFamily.NavigationForget) 0 else 3, "later",
                if (family == DeathFamily.NavigationForget) 2 else 1)) == NavigationResult.Durable(id("newer"), 4))
        }
        verify(store, 2)
    }

    /** stage0 baseline, stage1 subject committed, stage2 later intent. */
    suspend fun verify(store: DurableStore, stage: Int) {
        check(stage in 0..2)
        val after = stage > 0; val later = stage == 2
        val snapshot = store.snapshot()
        check(snapshot.generation == generation && snapshot.epoch == epoch)
        val globalRevision = when {
            isNavigation -> 1L
            family == DeathFamily.DraftAccept && later -> 5L
            else -> revision - 1 + stage
        }
        check(snapshot.revision == globalRevision)
        val fieldRevision = when (family) {
            DeathFamily.PresetUpdate -> 5L
            DeathFamily.DraftStore -> 1L
            DeathFamily.DraftAccept -> if (!after) 1L else if (later) 4L else 3L
            DeathFamily.NavigationPut, DeathFamily.NavigationForget -> 1L
            else -> globalRevision
        }
        val motion = when (family) {
            DeathFamily.Scalar, DeathFamily.DraftAccept -> stage == 1
            DeathFamily.Undo, DeathFamily.ApplyPreset -> stage != 1
            else -> false
        }
        check(snapshot.fields.getValue(keys[0]) == FieldState(motion, fieldRevision))
        check(snapshot.fields.getValue(keys[1]) == FieldState(!motion, fieldRevision))
        for (key in SettingKey.entries - keys.toSet()) check(snapshot.fields.getValue(key) == FieldState(null, 0))
        val expectedUndo = buildSet {
            add(id("baseline"))
            if (family in setOf(DeathFamily.ApplyPreset, DeathFamily.PresetUpdate) || (family == DeathFamily.Undo && !after)) add(id("changed"))
            if (family == DeathFamily.PresetUpdate) add(id("changed-again"))
            if (after && family in setOf(DeathFamily.Scalar, DeathFamily.Undo, DeathFamily.ApplyPreset, DeathFamily.DraftAccept)) add(operationId)
            if (later && family in setOf(DeathFamily.Scalar, DeathFamily.Undo, DeathFamily.ApplyPreset, DeathFamily.DraftAccept)) add(id("newer"))
        }
        check(store.undoHistory().map { it.operationId }.toSet() == expectedUndo)
        val receipt = store.assetTransaction {
            if (!isNavigation) OperationReceipts.find(this, operationId)
            else usePrepared("SELECT digest, epoch, revision FROM navigation_receipt WHERE operationId = ?") {
                it.bindText(1, operationId.toString()); if (!it.step()) null else KnownReceipt(it.getText(0), it.getLong(1), it.getLong(2))
            }
        }
        check(receipt == if (after) KnownReceipt(digest, if (isNavigation) 1 else epoch, revision) else null)
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM operation_receipt") { check(it.step() && it.getLong(0) == globalRevision) }
            usePrepared("SELECT COUNT(*) FROM navigation_receipt") { check(it.step() && it.getLong(0) == if (isNavigation) 2L + stage else 0L) }
        }
        verifyPreset(store, stage)
        verifyDraft(store, stage)
        if (isNavigation) {
            val expectedEpoch = if (family == DeathFamily.NavigationForget && after) 2L else 1L
            check(store.navigationStatus() == NavigationStatus(generation, 2L + stage, expectedEpoch))
            val primary = store.navigation(slot())
            if (family == DeathFamily.NavigationForget && stage == 1) check(primary.revision == null && primary.decoded == null)
            else {
                check(primary.revision == if (!after) 1L else 2L + stage)
                check(primary.decoded == NavigationDecoded.State(pane(listOf("before", "after", "later")[stage])))
            }
            val secondary = store.navigation(slot(true))
            check(secondary.revision == 2L && secondary.decoded == NavigationDecoded.State(pane("other")))
            check(store.navigationSlots().size == if (family == DeathFamily.NavigationForget && stage == 1) 1 else 2)
        } else check(store.navigationSlots().isEmpty())
    }

    private suspend fun verifyPreset(store: DurableStore, stage: Int) {
        if (family !in setOf(DeathFamily.ApplyPreset, DeathFamily.PresetUpdate)) { check(store.namedPresets().isEmpty()); return }
        val preset = requireNotNull(store.namedPreset(id("preset")))
        check(store.namedPresets().size == 1)
        if (family == DeathFamily.ApplyPreset) {
            check(preset.name == "Original" && preset.revision == 2L && preset.previous == null)
            check(preset.current == expectedSnapshot("preset", 1, false))
        } else {
            check(preset.name == if (stage == 2) "Later" else "Original")
            check(preset.revision == listOf(4L, 6L, 7L)[stage])
            check(preset.current == if (stage == 0) expectedSnapshot("old-update", 3, true) else expectedSnapshot("subject", 5, false))
            check(preset.previous == if (stage == 0) expectedSnapshot("preset", 1, false) else expectedSnapshot("old-update", 3, true))
        }
    }
    private fun expectedSnapshot(role: String, fieldRevision: Long, motion: Boolean) = NamedSnapshot(id(role), fieldRevision,
        mapOf(keys[0] to FieldState(motion, fieldRevision), keys[1] to FieldState(!motion, fieldRevision)))
    private suspend fun verifyDraft(store: DurableStore, stage: Int) {
        val drafts = store.drafts()
        if (family !in setOf(DeathFamily.DraftStore, DeathFamily.DraftAccept)) { check(drafts.isEmpty()); return }
        if (family == DeathFamily.DraftAccept && stage == 1) { check(drafts.isEmpty()); return }
        val laterAccepted = family == DeathFamily.DraftAccept && stage == 2
        val expected = if (laterAccepted) draft("new-draft", 0, "later", 4, "new-draft")
            else draft("draft", 0, if (family == DeathFamily.DraftStore) listOf("before", "after", "later")[stage] else "before")
        val actual = drafts.single()
        check(actual.id == expected.draftId && actual.content == expected.content && actual.conflicts.isEmpty() && actual.inspectionOnly)
        check(actual.revision == if (laterAccepted) 5L else 2L + stage)
    }
}
