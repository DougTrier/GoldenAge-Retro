/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DraftsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private val workspace = UUID.randomUUID()
    private val key = SettingKey.ManualFollow
    @Before fun setup() = runBlocking {
        name = "persistence-test-drafts-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name); store.snapshot(); Unit
    }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }
    private suspend fun input(raw: String = "未完 Español 🎮", keys: List<SettingKey> = listOf(key)): StoreDraftCommand {
        val s = store.snapshot(); val id = UUID.randomUUID()
        return StoreDraftCommand(s.generation, s.epoch, id, id, 0, DraftContent(workspace, DraftKind.IncompleteInput,
            keys.map { DraftField(it, s.fields.getValue(it).revision, raw, DraftProblem.Incomplete) }))
    }
    private suspend fun kept(command: StoreDraftCommand): EditorDraft {
        assertTrue(store.storeDraft(command) is DraftResult.Durable)
        return requireNotNull(store.draft(command.draftId))
    }
    private suspend fun finish(draft: EditorDraft, action: FinishDraftAction,
        values: List<DraftValue> = emptyList()): FinishDraftCommand {
        val s = store.snapshot()
        return FinishDraftCommand(s.generation, s.epoch, UUID.randomUUID(), draft.id, draft.content.workspaceId,
            draft.revision, draft.content.fields.map { it.key }, action, values)
    }
    private suspend fun edit(selected: SettingKey = key, value: FieldValue = FieldValue.BooleanValue(true)) {
        val s = store.snapshot()
        assertTrue(store.edit(EditCommand(s.generation, s.epoch, UUID.randomUUID(), selected.owner,
            listOf(FieldEdit(selected, s.fields.getValue(selected).revision, value)))) is EditResult.Durable)
    }
    private suspend fun raw(block: (SQLiteConnection) -> Unit) {
        store.close()
        try { BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use {
            it.execSQL("PRAGMA foreign_keys = ON"); block(it)
        } } finally { store = DurableStore.open(context, name) }
    }
    private suspend fun artwork(seed: Int): Triple<AssetImportRequest, UUID, File> {
        val s = store.snapshot(); val request = AssetImportRequest(s.generation, UUID.randomUUID(), 32, s.epoch)
        val imports = store.assets(); imports.stage(request, ByteArrayInputStream(ByteArray(32) { seed.toByte() }))
        val registered = imports.register(request)
        val root = DatabaseGenerations.directory(context, name)
        return Triple(request, registered.assetId!!, File(context.noBackupFilesDir,
            "assets-${root.name.removePrefix("database-")}/objects/${registered.content!!.sha256}/original.blob"))
    }
    private suspend fun preview(asset: Triple<AssetImportRequest, UUID, File>, keys: List<SettingKey> = listOf(SettingKey.Wallpaper)): StoreDraftCommand {
        val s = store.snapshot(); val id = UUID.randomUUID()
        return StoreDraftCommand(s.generation, s.epoch, id, id, 0, DraftContent(workspace, DraftKind.AppearancePreview,
            keys.map { DraftField(it, s.fields.getValue(it).revision, preview = FieldValue.Asset(asset.second)) }),
            imports = keys.associateWith { asset.first.operationId })
    }
    private fun <C, R> ticket(admission: CommandAdmission<C, R>): CommandTicket<C, R> = when (admission) {
        is CommandAdmission.Accepted -> admission.ticket
        is CommandAdmission.Rejected -> error("Rejected: ${admission.reason}")
    }

    @Test fun incompleteInputSurvivesReopenWithoutBecomingASetting() = runBlocking {
        val before = store.snapshot(); val draft = kept(input("line\n日本語\u0000tail 🎮"))
        assertEquals(before.fields, store.snapshot().fields); assertTrue(store.undoHistory().isEmpty())
        edit(SettingKey.UiSound, FieldValue.BooleanValue(false))
        store.close(); store = DurableStore.open(context, name)
        assertEquals(draft, store.draft(draft.id)); assertTrue(store.draft(draft.id)!!.inspectionOnly)
        assertEquals("line\n日本語\u0000tail 🎮", store.draft(draft.id)!!.content.fields.single().raw)
        assertEquals(FieldState(null, 0), store.snapshot().fields[key])
        assertEquals(listOf(draft), store.drafts(workspace)); assertTrue(store.drafts(UUID.randomUUID()).isEmpty())
    }

    @Test fun unfinishedEditsKeepOriginalBaseUntilExplicitReviewedRebase() = runBlocking {
        val create = input(); val draft = kept(create)
        edit()
        val current = store.snapshot(); assertEquals(setOf(key), store.draft(draft.id)!!.conflicts)
        val update = create.copy(operationId = UUID.randomUUID(), expectedRevision = draft.revision,
            content = draft.content.copy(fields = listOf(draft.content.fields.single().copy(raw = "more input"))))
        val changed = kept(update)
        assertEquals(setOf(key), changed.conflicts); assertEquals(current.fields, store.snapshot().fields)
        val completion = finish(changed, FinishDraftAction.AcceptInput, listOf(DraftValue(key, FieldValue.BooleanValue(false))))
        assertTrue((store.finishDraft(completion) as DraftResult.EditRejected).reason is EditResult.Conflict)
        assertEquals(changed, store.draft(draft.id))
        val rebase = update.copy(operationId = UUID.randomUUID(), expectedRevision = changed.revision,
            content = changed.content.copy(fields = changed.content.fields.map { it.copy(baseRevision = current.fields.getValue(it.key).revision) }))
        assertEquals(DraftResult.Invalid, store.storeDraft(rebase))
        val rebased = kept(rebase.copy(rebase = true)); assertTrue(rebased.conflicts.isEmpty())
        assertTrue(store.finishDraft(finish(rebased, FinishDraftAction.AcceptInput,
            listOf(DraftValue(key, FieldValue.BooleanValue(false))))) is DraftResult.Durable)
        assertNull(store.draft(draft.id)); assertEquals(FieldValue.BooleanValue(false), store.snapshot().fields.getValue(key).value)
    }

    @Test fun staleDraftScopeAndCreationPreconditionsNeverLoseInput() = runBlocking {
        val stale = input(); edit(); assertTrue(store.storeDraft(stale) is DraftResult.CurrentChanged)
        val create = input(); val draft = kept(create); val before = store.snapshot()
        val update = create.copy(operationId = UUID.randomUUID(), expectedRevision = draft.revision)
        assertEquals(DraftResult.Invalid, store.storeDraft(update.copy(content = draft.content.copy(workspaceId = UUID.randomUUID()))))
        assertEquals(DraftResult.Invalid, store.storeDraft(update.copy(content = draft.content.copy(fields = listOf(
            DraftField(SettingKey.UiSound, 0, "partial", DraftProblem.InvalidFormat))))))
        assertTrue(store.storeDraft(update.copy(expectedRevision = draft.revision + 1)) is DraftResult.Conflict)
        val discard = finish(draft, FinishDraftAction.Discard)
        assertEquals(DraftResult.Invalid, store.finishDraft(discard.copy(workspaceId = UUID.randomUUID())))
        assertEquals(DraftResult.Invalid, store.finishDraft(discard.copy(fields = listOf(SettingKey.UiSound))))
        assertEquals(before, store.snapshot()); assertEquals(draft, store.draft(draft.id))
    }

    @Test fun acceptedInputCommitsWholeScopeWithUndoAndNoSaveBoundary() = runBlocking {
        val draft = kept(input(keys = listOf(key, SettingKey.ReducedMotion)))
        val command = finish(draft, FinishDraftAction.AcceptInput, listOf(
            DraftValue(key, FieldValue.BooleanValue(false)), DraftValue(SettingKey.ReducedMotion, FieldValue.Unset)))
        val result = store.finishDraft(command) as DraftResult.Durable
        assertNull(store.draft(draft.id)); assertEquals(FieldState(false, result.revision), store.snapshot().fields[key])
        assertEquals(FieldState(null, result.revision), store.snapshot().fields[SettingKey.ReducedMotion])
        val s = store.snapshot(); val undo = store.undoHistory().single()
        assertEquals(command.fields.toSet(), undo.fields)
        assertTrue(store.scopedUndo(ScopedUndoCommand(s.generation, s.epoch, UUID.randomUUID(), command.operationId,
            result.revision, command.fields)) is EditResult.Durable)
        assertEquals(FieldValue.Unset, store.snapshot().fields.getValue(key).value)
    }

    @Test fun previewHandoffUseAndUndoProtectAssetsWithoutAutoActivation() = runBlocking {
        val art = artwork(8); val before = store.snapshot().fields
        val draft = kept(preview(art, listOf(SettingKey.Wallpaper, SettingKey.ManualCover)))
        val imports = store.assets(); assertTrue(imports.inspect().isEmpty())
        assertEquals(2L, imports.protection(art.second).references[AssetOwnerKind.Draft])
        assertEquals(before, store.snapshot().fields)
        store.close(); store = DurableStore.open(context, name)
        assertTrue(store.draft(draft.id)!!.inspectionOnly); assertEquals(before, store.snapshot().fields)
        val use = finish(draft, FinishDraftAction.UsePreview); val result = store.finishDraft(use) as DraftResult.Durable
        assertNull(store.draft(draft.id)); assertNull(store.assets().protection(art.second).references[AssetOwnerKind.Draft])
        assertEquals(2L, store.assets().protection(art.second).references[AssetOwnerKind.Current])
        val s = store.snapshot()
        assertTrue(store.scopedUndo(ScopedUndoCommand(s.generation, s.epoch, UUID.randomUUID(), use.operationId,
            result.revision, use.fields)) is EditResult.Durable)
        assertEquals(2L, store.assets().protection(art.second).references[AssetOwnerKind.Undo])
        assertArrayEquals(ByteArray(32) { 8 }, art.third.readBytes())
    }

    @Test fun previewUpdateAndDiscardReleaseOnlyTheirOwnReferences() = runBlocking {
        val a = artwork(1); val create = preview(a); val first = kept(create)
        val independent = kept(preview(a).copy(imports = emptyMap()))
        val b = artwork(2)
        val changed = kept(create.copy(operationId = UUID.randomUUID(), expectedRevision = first.revision,
            content = first.content.copy(fields = listOf(DraftField(SettingKey.Wallpaper, 0, preview = FieldValue.Asset(b.second)))),
            imports = mapOf(SettingKey.Wallpaper to b.first.operationId)))
        assertEquals(1L, store.assets().protection(a.second).references[AssetOwnerKind.Draft])
        val before = store.snapshot().fields
        assertTrue(store.finishDraft(finish(changed, FinishDraftAction.Discard)) is DraftResult.Durable)
        assertNull(store.assets().protection(b.second).references[AssetOwnerKind.Draft])
        assertEquals(independent, store.draft(independent.id)); assertEquals(before, store.snapshot().fields)
        assertArrayEquals(ByteArray(32) { 1 }, a.third.readBytes()); assertArrayEquals(ByteArray(32) { 2 }, b.third.readBytes())
    }

    @Test fun draftCapacityNeverEvictsExistingWorkAndExplicitDiscardFreesOneSlot() = runBlocking {
        val retained = (1..32).map { kept(input("draft $it")) }
        val extra = input(); assertEquals(DraftResult.Capacity, store.storeDraft(extra))
        assertEquals(retained.toSet(), store.drafts().toSet())
        assertTrue(store.finishDraft(finish(retained.first(), FinishDraftAction.Discard)) is DraftResult.Durable)
        assertTrue(store.storeDraft(extra) is DraftResult.Durable); assertEquals(32, store.drafts().size)
        assertEquals(retained.drop(1).toSet(), store.drafts().filter { it.id != extra.draftId }.toSet())
    }

    @Test fun exactByteBudgetIncludesMetadataAndNeverTruncatesUnicodeOrInput() = runBlocking {
        val command = input("")
        val available = 16 * 1024 - command.content.encoded(command.draftId, 0).size
        val bounded = command.copy(content = command.content.copy(fields = listOf(command.content.fields.single().copy(raw = "x".repeat(available)))))
        val kept = kept(bounded); assertEquals(16 * 1024, kept.content.encoded(kept.id, kept.revision).size)
        assertEquals(available, store.draft(kept.id)!!.content.fields.single().raw!!.length)
        val larger = bounded.copy(operationId = UUID.randomUUID(), expectedRevision = kept.revision,
            content = bounded.content.copy(fields = listOf(bounded.content.fields.single().copy(raw = "x".repeat(available + 1)))))
        assertEquals(DraftResult.Invalid, store.storeDraft(larger))
        assertEquals(DraftResult.Invalid, store.storeDraft(input("🎮".repeat(available / 4 + 1))))
        assertEquals(DraftResult.Invalid, store.storeDraft(input("\uD800")))
        assertEquals(kept, store.draft(kept.id))
    }

    @Test fun wrongKindsTypesAndFinishScopesAreRejectedWithoutMutation() = runBlocking {
        val create = input(); val draft = kept(create); val before = store.snapshot()
        val preview = create.copy(content = DraftContent(workspace, DraftKind.AppearancePreview,
            listOf(DraftField(key, 0, preview = FieldValue.BooleanValue(true)))))
        assertEquals(DraftResult.Invalid, store.storeDraft(preview))
        assertEquals(DraftResult.Invalid, store.finishDraft(finish(draft, FinishDraftAction.UsePreview)))
        val completed = finish(draft, FinishDraftAction.AcceptInput, listOf(DraftValue(key, FieldValue.BooleanValue(true))))
        assertEquals(DraftResult.Invalid, store.finishDraft(completed.copy(values = emptyList())))
        assertEquals(DraftResult.Invalid, store.finishDraft(completed.copy(values = listOf(DraftValue(key, FieldValue.Asset(UUID.randomUUID()))))))
        assertEquals(DraftResult.Invalid, store.finishDraft(completed.copy(fields = completed.fields + key)))
        assertEquals(before, store.snapshot()); assertEquals(draft, store.draft(draft.id))
    }

    @Test fun receiptRetriesAfterUpdateDiscardAndLaterEditsNeverReplay() = runBlocking {
        val create = input(); val created = store.storeDraft(create); val draft = store.draft(create.draftId)!!
        val update = create.copy(operationId = UUID.randomUUID(), expectedRevision = draft.revision,
            content = draft.content.copy(fields = listOf(draft.content.fields.single().copy(raw = "new"))))
        val updated = store.storeDraft(update); val discard = finish(store.draft(draft.id)!!, FinishDraftAction.Discard)
        val discarded = store.finishDraft(discard); edit(); val before = store.snapshot()
        assertEquals(created, store.storeDraft(create)); assertEquals(updated, store.storeDraft(update))
        assertEquals(discarded, store.finishDraft(discard)); assertNull(store.draft(draft.id)); assertEquals(before, store.snapshot())
        assertEquals(DraftResult.OperationIdReused, store.storeDraft(update.copy(rebase = true)))
        raw { it.execSQL("UPDATE store_meta SET receiptCount = 50000 WHERE id = 1") }
        assertEquals(DraftResult.OutcomeExpired, store.storeDraft(input()))
        assertEquals(DraftResult.OutcomeExpired, store.storeDraft(create)); assertNull(store.draft(draft.id))
    }

    @Test fun sqlFailureRollsBackDraftReplacementReferencesAndCompletedFieldWrite() = runBlocking {
        val a = artwork(3); val command = preview(a); val draft = kept(command)
        val b = artwork(4); val before = store.snapshot()
        val replacement = command.copy(operationId = UUID.randomUUID(), expectedRevision = draft.revision,
            content = draft.content.copy(fields = listOf(DraftField(SettingKey.Wallpaper, 0, preview = FieldValue.Asset(b.second)))),
            imports = mapOf(SettingKey.Wallpaper to b.first.operationId))
        raw { it.execSQL("CREATE TRIGGER reject_draft BEFORE INSERT ON operation_receipt BEGIN SELECT RAISE(ABORT, 'fixture failure'); END") }
        assertEquals(DraftResult.OutcomeUnknown, store.storeDraft(replacement))
        assertEquals(before, store.snapshot()); assertEquals(draft, store.draft(draft.id))
        assertEquals(1L, store.assets().protection(a.second).references[AssetOwnerKind.Draft])
        assertEquals(1L, store.assets().protection(b.second).imports)
        raw { it.execSQL("DROP TRIGGER reject_draft") }
        val updated = kept(replacement); val use = finish(updated, FinishDraftAction.UsePreview)
        val preUse = store.snapshot(); val history = store.undoHistory()
        raw { it.execSQL("CREATE TRIGGER reject_removal BEFORE DELETE ON editor_draft BEGIN SELECT RAISE(ABORT, 'fixture failure'); END") }
        assertEquals(DraftResult.OutcomeUnknown, store.finishDraft(use))
        assertEquals(preUse, store.snapshot()); assertEquals(history, store.undoHistory()); assertEquals(updated, store.draft(draft.id))
        raw { it.execSQL("DROP TRIGGER reject_removal") }
        assertTrue(store.finishDraft(use) is DraftResult.Durable)
    }

    @Test fun recoveryRetainsDraftsAndAssetsForInspectionWithoutApplyingThem() = runBlocking {
        val incomplete = kept(input("NUL\u0000suffix")); val art = artwork(5); val command = preview(art); val trial = kept(command)
        val before = store.snapshot().fields
        val source = store.inspectRecovery().candidates.single(); store.recover(source, UUID.randomUUID())
        assertEquals(before, store.snapshot().fields); assertEquals(incomplete, store.draft(incomplete.id))
        assertEquals(trial, store.draft(trial.id)); assertTrue(store.draft(trial.id)!!.inspectionOnly)
        assertEquals(1L, store.assets().protection(art.second).references[AssetOwnerKind.Draft])
        assertEquals(DraftResult.WrongGeneration, store.storeDraft(command))
        assertTrue(store.finishDraft(finish(store.draft(trial.id)!!, FinishDraftAction.Discard)) is DraftResult.Durable)
        assertEquals(before, store.snapshot().fields); assertArrayEquals(ByteArray(32) { 5 }, art.third.readBytes())
    }

    @Test fun draftFingerprintIncludesBytesAfterNulAndPreservesEarlierVersionFingerprint() = runBlocking {
        val draft = kept(input("a\u0000b"))
        store.close(); val file = DatabaseGenerations.activeFile(context, name)
        val old = DatabaseGenerations.fingerprint(file, 6); val fingerprint = DatabaseGenerations.fingerprint(file, 7)
        store = DurableStore.open(context, name)
        raw { it.prepare("UPDATE editor_draft_field SET raw = ? WHERE draftId = ?").use { sql ->
            sql.bindText(1, "a\u0000c"); sql.bindText(2, draft.id.toString()); sql.step()
        } }
        assertEquals(old, DatabaseGenerations.fingerprint(file, 6))
        assertNotEquals(fingerprint, DatabaseGenerations.fingerprint(file, 7))
        assertEquals("a\u0000c", store.draft(draft.id)!!.content.fields.single().raw)
    }

    @Test fun queuedDraftCompletionIsCallerIndependentAndCanSupplyNextFieldRevision() = runBlocking {
        withTimeout(10_000) {
            val s = store.snapshot(); val command = input(); val origin = UUID.randomUUID()
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val q = EditQueue(s, store::edit, store::snapshot, store::changePreset, store::applyPreset, store::scopedUndo,
                { entered.complete(Unit); release.await(); store.storeDraft(it) }, store::finishDraft)
            try {
                val fields = command.content.fields.toMutableList()
                val captured = ticket(q.submit(command.copy(content = command.content.copy(fields = fields)), origin)); entered.await()
                fields.clear()
                val finish = FinishDraftCommand(s.generation, s.epoch, UUID.randomUUID(), command.draftId, workspace,
                    s.revision + 1, listOf(key), FinishDraftAction.AcceptInput, listOf(DraftValue(key, FieldValue.BooleanValue(false))))
                val completed = ticket(q.submit(finish, origin))
                val dependent = EditPlan(s.generation, s.epoch, UUID.randomUUID(), origin, key.owner,
                    listOf(PlannedField(key, RevisionCondition.After(completed), true)))
                assertEquals(EditAdmission.Rejected(EditResult.InvalidCommand), q.submit(dependent.copy(changes = listOf(
                    PlannedField(key, RevisionCondition.After(captured), true)))))
                val next = (q.submit(dependent) as EditAdmission.Accepted).ticket
                val waiter = launch { captured.await(); completed.await() }; waiter.cancelAndJoin()
                release.complete(Unit); q.close()
                assertTrue(captured.await().result is DraftResult.Durable); assertTrue(completed.await().result is DraftResult.Durable)
                assertTrue(next.await().result is EditResult.Durable)
                assertEquals(store.snapshot(), q.current.value.snapshot); assertEquals(FieldValue.BooleanValue(true), store.snapshot().fields.getValue(key).value)
                assertNull(store.draft(command.draftId))
            } finally { release.complete(Unit); q.close() }
        }
    }

    @Test fun everyStoreOwnedQueueRouteWaitsForHeldWriterWithoutTransientBusy() = runBlocking {
        withTimeout(15_000) {
            val q = store.edits(); val origin = UUID.randomUUID()
            repeat(6) { mode ->
                val draft = kept(input(keys = listOf(SettingKey.UiSound)))
                val before = store.snapshot(); val namedId = UUID.randomUUID()
                assertTrue(store.changePreset(PresetCommand(before.generation, before.epoch, namedId, namedId,
                    PresetAction.Create, 0, "Snapshot", listOf(PresetFieldExpectation(key, before.fields.getValue(key).revision)))) is PresetResult.Durable)
                edit(); val s = store.snapshot(); val history = store.undoHistory().first()
                val preset = store.namedPreset(namedId)!!; val create = input(keys = listOf(SettingKey.ReducedMotion))
                val complete = finish(draft, FinishDraftAction.AcceptInput, listOf(DraftValue(SettingKey.UiSound, FieldValue.BooleanValue(false))))
                val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
                val blocker = async { store.assetTransaction { entered.complete(Unit); release.await() } }
                entered.await()
                try {
                    assertEquals(DraftResult.Busy, store.storeDraft(create))
                    val await: suspend () -> Any = when (mode) {
                        0 -> {
                            val t = (q.submit(EditPlan(s.generation, s.epoch, UUID.randomUUID(), origin, key.owner,
                                listOf(PlannedField(key, RevisionCondition.At(s.fields.getValue(key).revision), false)))) as EditAdmission.Accepted).ticket
                            ({ t.await().result })
                        }
                        1 -> {
                            val id = UUID.randomUUID()
                            val t = ticket(q.submit(PresetCommand(s.generation, s.epoch, id, id, PresetAction.Create, 0,
                                "Queued", listOf(PresetFieldExpectation(key, s.fields.getValue(key).revision))), origin))
                            ({ t.await().result })
                        }
                        2 -> {
                            val t = ticket(q.submit(ApplyPresetCommand(s.generation, s.epoch, UUID.randomUUID(), namedId,
                                preset.revision, preset.current.id, listOf(PresetFieldExpectation(key, s.fields.getValue(key).revision))), origin))
                            ({ t.await().result })
                        }
                        3 -> {
                            val t = ticket(q.submit(ScopedUndoCommand(s.generation, s.epoch, UUID.randomUUID(), history.operationId,
                                history.revision, history.fields.toList()), origin))
                            ({ t.await().result })
                        }
                        4 -> { val t = ticket(q.submit(create, origin)); ({ t.await().result }) }
                        else -> { val t = ticket(q.submit(complete, origin)); ({ t.await().result }) }
                    }
                    assertNull("Route $mode must wait for the held transaction", withTimeoutOrNull(150) { await() })
                    release.complete(Unit); blocker.await()
                    val result = await()
                    assertTrue("Route $mode: $result", result is EditResult.Durable || result is PresetResult.Durable || result is DraftResult.Durable)
                } finally { release.complete(Unit); blocker.await() }
            }
        }
    }

    @Test fun draftQueueSharesCapacityAndClosedAndRecoveryRefusalsAreExplicit() = runBlocking {
        withTimeout(10_000) {
            val command = input(); val saved = kept(command); val discard = finish(saved, FinishDraftAction.Discard)
            val s = store.snapshot(); val origin = UUID.randomUUID()
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val q = EditQueue(s, store::edit, store::snapshot, store::changePreset, store::applyPreset, store::scopedUndo,
                { entered.complete(Unit); release.await(); store.storeDraft(it) }, store::finishDraft)
            try {
                val first = ticket(q.submit(input(), origin)); entered.await()
                repeat(127) { ticket(q.submit(input(), origin)) }
                assertEquals(CommandAdmission.Rejected(DraftResult.Busy), q.submit(input(), origin))
                assertEquals(CommandAdmission.Rejected(DraftResult.Busy), q.submit(discard, origin))
                release.complete(Unit); q.close(); assertTrue(first.await().result is DraftResult.Durable)
                assertEquals(32, store.drafts().size)
                assertEquals(CommandAdmission.Rejected(DraftResult.Closed), q.submit(command, origin))
                assertEquals(CommandAdmission.Rejected(DraftResult.Closed), q.submit(discard, origin))
            } finally { release.complete(Unit); q.close() }
            store.inspectRecovery()
            assertEquals(DraftResult.RecoveryRequired, store.storeDraft(command))
            assertEquals(DraftResult.RecoveryRequired, store.finishDraft(discard))
            store.close()
            assertEquals(DraftResult.Closed, store.storeDraft(command)); assertEquals(DraftResult.Closed, store.finishDraft(discard))
        }
    }
}
