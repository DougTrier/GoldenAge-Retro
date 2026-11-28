/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The cover-style choice on a real, disposable store (IMPLEMENTATION-BASELINE-283; INV-89–96). Each test owns a randomly
 * named database deleted afterwards. Where an outcome must be uncertain, a test queue wraps the real store's own edit
 * entry and withholds only its reply (optionally without writing), exactly as a lost reply or an unwritten command
 * would look; every write, receipt, draft and read is the real store's.
 */
@RunWith(AndroidJUnit4::class)
class CoverStyleEditorTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private val extraQueues = mutableListOf<EditQueue>()
    private val key = SettingKey.CoverStyle

    @Before fun setup() = runBlocking {
        name = "persistence-test-cover-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name); store.snapshot(); Unit
    }

    @After fun cleanup() = runBlocking {
        extraQueues.forEach { it.close() }
        store.close()
        check(name.startsWith("persistence-test-"))
        deleteTestDatabase(context, name)
        Unit
    }

    private suspend fun opened(queue: EditQueue? = null): CoverStyleEditor =
        (CoverStyleEditor.forTesting(store, queue) as CoverStyleOpen.Opened).editor

    private suspend fun CoverStyleEditor.settled(): CoverStyleView =
        withTimeout(10_000) { state.first { it.status != CoverStyleStatus.Pending } }

    /** Keep the existing visible-value assertions independent of the newly added publication sequence. */
    private fun assertView(expected: CoverStyleView, actual: CoverStyleView) {
        assertTrue(actual.occurrence >= 0)
        assertEquals(expected.copy(occurrence = actual.occurrence), actual)
    }

    private suspend fun stored(): FieldState = store.snapshot().fields.getValue(key)

    private suspend fun coverDrafts(): List<EditorDraft> = store.drafts(CoverStyleEditor.DRAFT_WORKSPACE)

    private suspend fun reopen() {
        extraQueues.forEach { it.close() }; extraQueues.clear()
        store.close(); store = DurableStore.open(context, name)
    }

    /**
     * A queue on this store whose first [lost] commits lose their reply: with [write] the real store commits first (a
     * lost reply), without it nothing is written (an unwritten command). Every later commit is the store's own reply.
     */
    private suspend fun losing(lost: Int, write: Boolean): EditQueue {
        var remaining = lost // Only the queue's single worker touches this.
        return EditQueue(store.snapshot(), { command ->
            if (remaining > 0) {
                remaining--
                if (write) store.edit(command)
                EditResult.OutcomeUnknown
            } else store.edit(command)
        }, store::snapshot, { store.changePreset(it) }, { store.applyPreset(it) }, { store.scopedUndo(it) },
            { store.storeDraft(it) }, { store.finishDraft(it) }).also { extraQueues += it }
    }

    private fun style(value: CoverStyle) = FieldValue.CoverStyleValue(value)

    /** A collector held across Pending→Kept must receive the new instance even when all displayed values match. */
    @Test fun aFastEqualValuedSaveDoesNotStrandTheRenderedOccurrence() = runBlocking {
        val editor = opened()
        val release = CompletableDeferred<Unit>()
        val observed = Channel<CoverStyleView>(Channel.UNLIMITED)
        var first = true
        val watcher = CoroutineScope(Dispatchers.Default).launch(start = CoroutineStart.UNDISPATCHED) {
            editor.state.collect {
                observed.send(it)
                if (first) { first = false; release.await() }
            }
        }
        try {
            val initial = withTimeout(10_000) { observed.receive() }
            editor.select(CoverStyle.Flat)
            val latest = editor.settled()
            assertEquals(initial.copy(occurrence = latest.occurrence), latest)
            assertTrue(latest.occurrence > initial.occurrence)
            release.complete(Unit)
            assertTrue(withTimeout(10_000) { observed.receive() } === latest)
        } finally {
            release.complete(Unit)
            watcher.cancelAndJoin()
            editor.close()
        }
    }

    @Test fun onlyTheThreeExactWiresAreStyles() {
        assertEquals(listOf("flat", "box3d", "physical"), CoverStyle.entries.map { it.wire })
        CoverStyle.entries.forEach { assertEquals(it, CoverStyle.fromWire(it.wire)) }
        listOf("Flat", "FLAT", " flat", "flat ", "box3D", "3d", "box", "cartridge", "disc", "", "null").forEach {
            assertNull(it, CoverStyle.fromWire(it))
        }
        assertEquals("appearance.coverStyle", key.wire)
        assertEquals("appearance", key.owner)
        assertEquals("cover-style", key.type)
        assertEquals(1, SettingKey.entries.count { it.type == "cover-style" })
    }

    /** Strict values: every style and unset decode exactly; anything else is refused, never converted. */
    @Test fun storedValuesDecodeStrictly() {
        CoverStyle.entries.forEach {
            assertEquals(style(it), key.decode(it.wire))
            assertEquals(it.wire, style(it).encoded())
        }
        assertEquals(FieldValue.Unset, key.decode(null))
        listOf("Box3d", "gold", "", "1", UUID.randomUUID().toString()).forEach { raw ->
            try { key.decode(raw); fail(raw) } catch (_: IllegalStateException) { }
        }
        assertTrue(key.accepts(FieldValue.Unset))
        assertTrue(key.accepts(style(CoverStyle.Physical)))
        assertFalse(key.accepts(FieldValue.BooleanValue(true)))
        assertFalse(key.accepts(FieldValue.Asset(UUID.randomUUID())))
        assertFalse("other keys refuse a style", SettingKey.Wallpaper.accepts(style(CoverStyle.Flat)))
        assertFalse(SettingKey.ManualFollow.accepts(style(CoverStyle.Flat)))
    }

    /** The version-1 command bytes for every older value, written independently here, are unchanged. */
    private fun legacyDigest(command: EditCommand): String {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            fun text(value: String) { val encoded = value.toByteArray(Charsets.UTF_8); output.writeInt(encoded.size); output.write(encoded) }
            output.writeInt(1); text(command.generation.toString()); output.writeLong(command.epoch)
            text(command.operationId.toString()); text(command.owner); text(command.action.wire); text("global")
            output.writeInt(command.changes.size)
            command.changes.sortedBy { it.key.wire }.forEach {
                text(it.key.wire); output.writeLong(it.expectedRevision); text(it.key.type)
                when (val value = it.value) {
                    FieldValue.Unset -> output.writeByte(0)
                    is FieldValue.BooleanValue -> output.writeByte(if (value.value) 2 else 1)
                    is FieldValue.Asset -> {
                        output.writeByte(3); text(value.id.toString()); output.writeBoolean(it.importOperationId != null)
                        it.importOperationId?.let { id -> text(id.toString()) }
                    }
                    is FieldValue.CoverStyleValue, is FieldValue.SystemSet -> error("Not a legacy value")
                }
            }
        }
        return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    @Test fun olderDigestEncodingsAreUnchangedAndStylesAreDistinct() {
        val generation = UUID.randomUUID()
        val operation = UUID.randomUUID()
        fun command(owner: String, vararg changes: FieldEdit) = EditCommand(generation, 1, operation, owner, changes.toList())
        val asset = UUID.randomUUID()
        listOf(
            command("manual", FieldEdit(SettingKey.ManualFollow, 3, false)),
            command("manual", FieldEdit(SettingKey.ManualFollow, 3, true)),
            command("manual", FieldEdit(SettingKey.ManualFollow, 3, null)),
            command("settings", FieldEdit(SettingKey.UiSound, 0, true), FieldEdit(SettingKey.ReducedMotion, 9, false)),
            command("appearance", FieldEdit(SettingKey.Wallpaper, 2, FieldValue.Asset(asset))),
            command("appearance", FieldEdit(SettingKey.Wallpaper, 2, FieldValue.Asset(asset), UUID.randomUUID())),
            command("appearance", FieldEdit(SettingKey.ManualCover, 0, FieldValue.Unset)),
            command("appearance", FieldEdit(key, 0, FieldValue.Unset)),
        ).forEach { assertEquals(legacyDigest(it), it.canonicalDigest()) }
        val digests = CoverStyle.entries.map { command("appearance", FieldEdit(key, 4, style(it))).canonicalDigest() } +
            command("appearance", FieldEdit(key, 4, FieldValue.Unset)).canonicalDigest()
        assertEquals("each style and unset is its own command", digests.size, digests.toSet().size)
        assertEquals("the same style is the same command", digests[1],
            command("appearance", FieldEdit(key, 4, style(CoverStyle.Box3d))).canonicalDigest())
    }

    @Test fun theSettingBelongsToAppearanceNavigation() {
        SettingsLocation(SettingsSection.Appearance, field = key, focus = SettingsFocus.Control)
        try { SettingsLocation(SettingsSection.Accessibility, field = key); fail() } catch (_: IllegalArgumentException) { }
    }

    /** Unset shows the bundled flat default as Kept, from an exact read; opening writes nothing. */
    @Test fun openingIsReadOnlyAndUnsetIsFlatInPresentationOnly() = runBlocking {
        val before = store.snapshot()
        val editor = opened()
        assertView(CoverStyleView(CoverStyle.Flat, CoverStyle.Flat, CoverStyleStatus.Kept, null), editor.state.value)
        assertEquals(before.revision, store.snapshot().revision)
        assertEquals(FieldState(FieldValue.Unset, 0), stored())
        assertTrue(coverDrafts().isEmpty())
        editor.close()
    }

    /** No Save step: a selection is persisted on its own and Kept only from the store's receipt. */
    @Test fun aSelectionPersistsWithoutSaveAndSurvivesReopen() = runBlocking {
        val editor = opened()
        editor.select(CoverStyle.Box3d)
        val shown = editor.state.value
        assertEquals(CoverStyle.Box3d, shown.desired)
        // Kept only once the store's receipt exists; otherwise the choice is shown pending.
        if (shown.status == CoverStyleStatus.Kept) assertEquals(style(CoverStyle.Box3d), stored().value)
        else assertEquals(CoverStyleStatus.Pending, shown.status)
        assertView(CoverStyleView(CoverStyle.Box3d, CoverStyle.Box3d, CoverStyleStatus.Kept, null), editor.settled())
        val durable = stored()
        assertEquals(style(CoverStyle.Box3d), durable.value)
        assertTrue(durable.revision > 0)
        editor.close()
        reopen()
        assertEquals(durable, stored())
        assertView(CoverStyleView(CoverStyle.Box3d, CoverStyle.Box3d, CoverStyleStatus.Kept, null), opened().state.value)
    }

    @Test fun successiveSelectionsFromOneEditorChainWithoutConflict() = runBlocking {
        val editor = opened()
        editor.select(CoverStyle.Physical)
        editor.select(CoverStyle.Box3d)
        editor.select(CoverStyle.Flat)
        assertView(CoverStyleView(CoverStyle.Flat, CoverStyle.Flat, CoverStyleStatus.Kept, null), editor.settled())
        assertEquals(style(CoverStyle.Flat), stored().value)
        assertEquals("three ordered commits, the last an explicit flat choice rather than unset", 3L, stored().revision)
    }

    /** Forced red: a second editor's stale choice, and its retry, can never overwrite the newer one. */
    @Test fun concurrentEditorsCannotOverwriteANewerChoice() = runBlocking {
        val first = opened()
        val second = opened()
        first.select(CoverStyle.Box3d)
        assertEquals(CoverStyleStatus.Kept, first.settled().status)
        second.select(CoverStyle.Physical)
        assertView(CoverStyleView(CoverStyle.Physical, CoverStyle.Box3d, CoverStyleStatus.Failed, CoverStyleFailure.Conflict),
            second.settled())
        assertEquals(style(CoverStyle.Box3d), stored().value)
        second.retry()
        assertEquals(CoverStyleFailure.Conflict, second.settled().failure)
        assertEquals("an exact retry never targets the fresh revision", style(CoverStyle.Box3d), stored().value)
        assertTrue("a conflict is not retained as a draft", coverDrafts().isEmpty())
        second.select(CoverStyle.Physical)
        assertView(CoverStyleView(CoverStyle.Physical, CoverStyle.Physical, CoverStyleStatus.Kept, null), second.settled())
        assertEquals(style(CoverStyle.Physical), stored().value)
    }

    /** A lost reply stays Failed (never Kept without a receipt); the exact retry is answered by the original receipt. */
    @Test fun aLostReplyIsResolvedByTheExactReceiptWithoutWritingAgain() = runBlocking {
        val editor = opened(losing(lost = 1, write = true))
        editor.select(CoverStyle.Physical)
        val failed = editor.settled()
        assertEquals(CoverStyleStatus.Failed, failed.status)
        assertEquals(CoverStyleFailure.Unknown, failed.failure)
        assertEquals(CoverStyle.Physical, failed.desired)
        val written = stored()
        assertEquals(style(CoverStyle.Physical), written.value)
        val revision = store.snapshot().revision
        editor.retry()
        assertView(CoverStyleView(CoverStyle.Physical, CoverStyle.Physical, CoverStyleStatus.Kept, null), editor.settled())
        assertEquals("answered by the receipt, not a second write", revision, store.snapshot().revision)
        assertEquals(written, stored())
        assertTrue(coverDrafts().isEmpty())
    }

    /** An unwritten failure is retained as a draft; reopening inspects it without executing it; retry applies it. */
    @Test fun anUnwrittenChoiceIsRetainedAndReopenedForInspectionOnly() = runBlocking {
        val editor = opened(losing(lost = 1, write = false))
        editor.select(CoverStyle.Box3d)
        assertView(CoverStyleView(CoverStyle.Box3d, CoverStyle.Flat, CoverStyleStatus.Failed, CoverStyleFailure.Unknown),
            editor.settled())
        assertEquals(FieldState(FieldValue.Unset, 0), stored())
        val draft = coverDrafts().single()
        assertEquals(DraftKind.AppearancePreview, draft.content.kind)
        assertEquals(listOf(DraftField(key, 0, preview = style(CoverStyle.Box3d))), draft.content.fields)
        assertTrue(draft.inspectionOnly)
        editor.close()
        reopen()
        val before = store.snapshot().revision
        val recovered = opened()
        assertView(CoverStyleView(CoverStyle.Box3d, CoverStyle.Flat, CoverStyleStatus.Failed, CoverStyleFailure.Unknown),
            recovered.state.value)
        assertEquals("opening does not execute the draft", before, store.snapshot().revision)
        assertEquals(FieldState(FieldValue.Unset, 0), stored())
        assertEquals(draft.id, coverDrafts().single().id)
        recovered.retry()
        assertView(CoverStyleView(CoverStyle.Box3d, CoverStyle.Box3d, CoverStyleStatus.Kept, null), recovered.settled())
        assertEquals(style(CoverStyle.Box3d), stored().value)
        assertTrue(coverDrafts().isEmpty())
    }

    /** Use current is the explicit disposition: the draft is discarded and the durable value shown, unchanged. */
    @Test fun useCurrentExplicitlyDisposesARecoveredDraft() = runBlocking {
        val editor = opened(losing(lost = 1, write = false))
        editor.select(CoverStyle.Physical)
        editor.settled()
        editor.close()
        reopen()
        val recovered = opened()
        assertEquals(CoverStyleStatus.Failed, recovered.state.value.status)
        recovered.useCurrent()
        assertView(CoverStyleView(CoverStyle.Flat, CoverStyle.Flat, CoverStyleStatus.Kept, null), recovered.state.value)
        assertTrue(coverDrafts().isEmpty())
        assertEquals(FieldState(FieldValue.Unset, 0), stored())
        reopen()
        assertEquals(CoverStyleStatus.Kept, opened().state.value.status)
    }

    /** Forced red: a recovered draft older than the durable choice shows a conflict and cannot overwrite it. */
    @Test fun aRecoveredDraftCannotOverwriteANewerChoice() = runBlocking {
        val other = opened()
        val failing = opened(losing(lost = 1, write = false))
        failing.select(CoverStyle.Box3d)
        failing.settled()
        assertEquals(1, coverDrafts().size)
        other.select(CoverStyle.Physical)
        assertEquals(CoverStyleStatus.Kept, other.settled().status)
        val recovered = opened()
        assertView(CoverStyleView(CoverStyle.Box3d, CoverStyle.Physical, CoverStyleStatus.Failed, CoverStyleFailure.Conflict),
            recovered.state.value)
        recovered.retry()
        assertEquals(CoverStyleFailure.Conflict, recovered.settled().failure)
        assertEquals(style(CoverStyle.Physical), stored().value)
        recovered.useCurrent()
        assertView(CoverStyleView(CoverStyle.Physical, CoverStyle.Physical, CoverStyleStatus.Kept, null), recovered.state.value)
        assertTrue(coverDrafts().isEmpty())
    }

    /** When even draft retention is refused (draft capacity), nothing claims it was retained. */
    @Test fun aRefusedRetentionIsNotReportedAsRetained() = runBlocking {
        repeat(32) {
            val snapshot = store.snapshot()
            val id = UUID.randomUUID()
            val content = DraftContent(UUID.randomUUID(), DraftKind.IncompleteInput, listOf(DraftField(SettingKey.ManualFollow,
                snapshot.fields.getValue(SettingKey.ManualFollow).revision, raw = "x", problem = DraftProblem.Incomplete)))
            assertTrue(store.storeDraft(StoreDraftCommand(snapshot.generation, snapshot.epoch, id, id, 0, content)) is DraftResult.Durable)
        }
        val editor = opened(losing(lost = 1, write = false))
        editor.select(CoverStyle.Box3d)
        assertView(CoverStyleView(CoverStyle.Box3d, CoverStyle.Flat, CoverStyleStatus.Failed, CoverStyleFailure.Unknown),
            editor.settled())
        assertTrue(coverDrafts().isEmpty())
        editor.close()
        assertEquals("no retained intent is invented", CoverStyleStatus.Kept, opened().state.value.status)
    }

    /** A busy queue refuses admission truthfully; the exact retry is admitted once it drains. */
    @Test fun aBusyAdmissionFailsAndTheExactRetrySucceeds() = runBlocking {
        val queue = store.edits()
        val editor = opened()
        store.holdWriterForTesting()
        val origin = UUID.randomUUID()
        val tickets = mutableListOf<EditTicket>()
        try {
            // The queue's last observation: a store read would wait on the writer this test holds.
            val snapshot = queue.current.value.snapshot
            while (true) {
                val admission = queue.submit(EditPlan(snapshot.generation, snapshot.epoch, UUID.randomUUID(), origin, "manual",
                    listOf(PlannedField(SettingKey.ManualFollow, RevisionCondition.At(0), false))))
                if (admission is EditAdmission.Accepted) tickets += admission.ticket else break
            }
            editor.select(CoverStyle.Physical)
            assertView(CoverStyleView(CoverStyle.Physical, CoverStyle.Flat, CoverStyleStatus.Failed, CoverStyleFailure.Busy),
                editor.state.value)
        } finally {
            store.releaseWriterForTesting()
        }
        withTimeout(30_000) { tickets.forEach { it.await() } }
        assertEquals(FieldState(FieldValue.Unset, 0), stored())
        editor.retry()
        assertView(CoverStyleView(CoverStyle.Physical, CoverStyle.Physical, CoverStyleStatus.Kept, null), editor.settled())
        assertEquals(style(CoverStyle.Physical), stored().value)
    }

    /** Closing an editor never closes the shared store or cancels its admitted write. */
    @Test fun closingDetachesOnlyThisEditor() = runBlocking {
        val editor = opened()
        editor.select(CoverStyle.Box3d)
        editor.close()
        withTimeout(10_000) { CoverStyleEditor.observe(store).first { it == CoverStyle.Box3d } }
        editor.select(CoverStyle.Physical)
        assertEquals(style(CoverStyle.Box3d), stored().value)
        assertView(CoverStyleView(CoverStyle.Box3d, CoverStyle.Box3d, CoverStyleStatus.Kept, null), opened().state.value)
    }

    /** Undo through the existing journal restores the previous style; an editor opened before it conflicts. */
    @Test fun undoRestoresThePreviousStyleThroughTheExistingJournal() = runBlocking {
        val editor = opened()
        editor.select(CoverStyle.Box3d)
        editor.settled()
        val stale = opened()
        val snapshot = store.snapshot()
        val change = EditCommand(snapshot.generation, snapshot.epoch, UUID.randomUUID(), "appearance",
            listOf(FieldEdit(key, snapshot.fields.getValue(key).revision, style(CoverStyle.Physical))))
        assertTrue(store.edit(change) is EditResult.Durable)
        val current = store.snapshot()
        assertTrue(store.edit(EditCommand(current.generation, current.epoch, UUID.randomUUID(), "appearance", emptyList(),
            EditAction.Undo, change.operationId)) is EditResult.Durable)
        assertEquals(style(CoverStyle.Box3d), stored().value)
        assertEquals(CoverStyle.Box3d, opened().state.value.durable)
        stale.select(CoverStyle.Flat)
        assertEquals(CoverStyleFailure.Conflict, stale.settled().failure)
        assertEquals(style(CoverStyle.Box3d), stored().value)
    }

    /** A named preset captures the durable style exactly, through reopen. */
    @Test fun aPresetCapturesTheDurableStyleExactly() = runBlocking {
        val editor = opened()
        editor.select(CoverStyle.Physical)
        editor.settled()
        val snapshot = store.snapshot()
        val id = UUID.randomUUID()
        assertTrue(store.changePreset(PresetCommand(snapshot.generation, snapshot.epoch, id, id, PresetAction.Create, 0,
            "Shelf look", listOf(PresetFieldExpectation(key, snapshot.fields.getValue(key).revision)))) is PresetResult.Durable)
        val preset = requireNotNull(store.namedPreset(id))
        assertEquals(mapOf(key to snapshot.fields.getValue(key)), preset.current.fields)
        reopen()
        assertEquals(preset, store.namedPreset(id))
        assertEquals(style(CoverStyle.Physical), stored().value)
    }

    /** Observation emits only verified durable styles while collected, and null when unavailable. */
    @Test fun observationEmitsOnlyVerifiedDurableStyles() = runBlocking {
        val seen = Channel<CoverStyle?>(Channel.UNLIMITED)
        val collector = CoroutineScope(Dispatchers.Default).launch { CoverStyleEditor.observe(store).collect { seen.send(it) } }
        try {
            assertEquals("unset is the flat default", CoverStyle.Flat, withTimeout(10_000) { seen.receive() })
            val editor = opened()
            editor.select(CoverStyle.Physical)
            editor.settled()
            var latest: CoverStyle? = null
            withTimeout(10_000) { while (latest != CoverStyle.Physical) latest = seen.receive() }
            assertEquals(style(CoverStyle.Physical), stored().value)
        } finally {
            collector.cancelAndJoin()
        }
        store.snapshot() // The store stays open after its observer is removed.
        store.close()
        assertNull(withTimeout(10_000) { CoverStyleEditor.observe(store).first() })
        store = DurableStore.open(context, name)
    }

    /** A stored value outside the domain is unavailable, never converted to a style and never rewritten. */
    @Test fun anInvalidStoredValueIsUnavailableAndUntouched() = runBlocking {
        store.close()
        BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use { connection ->
            connection.prepare("INSERT INTO user_field(fieldKey, scope, type, value, revision) VALUES ('appearance.coverStyle', 'global', 'cover-style', 'gold', 0)")
                .use { it.step() }
        }
        store = DurableStore.open(context, name)
        assertEquals(CoverStyleOpen.Unavailable, CoverStyleEditor.forTesting(store))
        assertNull(withTimeout(10_000) { CoverStyleEditor.observe(store).first() })
        store.close()
        val raw = BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use { connection ->
            connection.prepare("SELECT value FROM user_field WHERE fieldKey = 'appearance.coverStyle'").use {
                check(it.step()); it.getText(0)
            }
        }
        assertEquals("gold", raw)
        store = DurableStore.open(context, name)
    }

    /** Holds the queue's single worker inside one real store call until the test releases it. */
    private class Gate {
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        suspend fun pass() { reached.complete(Unit); release.await() }
    }

    /**
     * A queue on this store whose real draft store/finish calls wait at [draftGate]/[finishGate], and whose first [lost]
     * commits wait at [commitGate] and are then answered OutcomeUnknown without writing (an unwritten command).
     */
    private suspend fun gated(finishGate: Gate? = null, draftGate: Gate? = null, commitGate: Gate? = null,
        lost: Int = 0): EditQueue {
        var remaining = lost // Only the queue's single worker touches this.
        return EditQueue(store.snapshot(), { command ->
            if (remaining > 0) {
                remaining--
                commitGate?.pass()
                EditResult.OutcomeUnknown
            } else store.edit(command)
        }, store::snapshot, { store.changePreset(it) }, { store.applyPreset(it) }, { store.scopedUndo(it) },
            { draftGate?.pass(); store.storeDraft(it) }, { finishGate?.pass(); store.finishDraft(it) })
            .also { extraQueues += it }
    }

    /** Leaves one retained cover-style draft for [value] at base revision 0, from an unwritten choice. */
    private suspend fun retainedDraft(value: CoverStyle): EditorDraft {
        val failing = opened(losing(lost = 1, write = false))
        failing.select(value)
        failing.settled()
        failing.close()
        return coverDrafts().single()
    }

    /**
     * Forced red: a recovered draft's finish is held while a newer selection is shown pending. The old finish's answer
     * may move the durable value but must not mark the newer choice Kept or replace it, and the newer choice waits on
     * the finish's actual revision instead of conflicting with it.
     */
    @Test fun aHeldDraftFinishNeverAcknowledgesANewerSelection() = runBlocking {
        retainedDraft(CoverStyle.Box3d)
        val gate = Gate()
        val editor = opened(gated(finishGate = gate))
        val seen = java.util.concurrent.CopyOnWriteArrayList<CoverStyleView>()
        val watcher = CoroutineScope(Dispatchers.Default).launch { editor.state.collect { seen += it } }
        try {
            editor.retry()
            withTimeout(10_000) { gate.reached.await() }
            editor.select(CoverStyle.Physical)
            assertView(CoverStyleView(CoverStyle.Physical, CoverStyle.Flat, CoverStyleStatus.Pending, null), editor.state.value)
            gate.release.complete(Unit)
            assertView(CoverStyleView(CoverStyle.Physical, CoverStyle.Physical, CoverStyleStatus.Kept, null), editor.settled())
        } finally {
            gate.release.complete(Unit)
            watcher.cancelAndJoin()
        }
        assertEquals(style(CoverStyle.Physical), stored().value)
        assertTrue("the finish deleted its draft", coverDrafts().isEmpty())
        assertTrue("Kept is only ever an exact durable value", seen.none { it.status == CoverStyleStatus.Kept && it.desired != it.durable })
        assertTrue("the newer choice never conflicted with the finish", seen.none { it.failure == CoverStyleFailure.Conflict })
        assertTrue("the old preview never replaced the newer choice after it was shown",
            seen.dropWhile { it.desired != CoverStyle.Physical }.all { it.desired == CoverStyle.Physical })
    }

    /** A retention held in flight completes first; the explicit Use current that waited for it still disposes it. */
    @Test fun aDelayedRetentionYieldsToTheExplicitDisposition() = runBlocking {
        val gate = Gate()
        val editor = opened(gated(draftGate = gate, lost = 1))
        val disposal = try {
            editor.select(CoverStyle.Box3d)
            withTimeout(10_000) { gate.reached.await() }
            CoroutineScope(Dispatchers.Default).async { editor.useCurrent() }.also { gate.release.complete(Unit) }
        } finally {
            gate.release.complete(Unit)
        }
        withTimeout(10_000) { disposal.await() }
        assertView(CoverStyleView(CoverStyle.Flat, CoverStyle.Flat, CoverStyleStatus.Kept, null), editor.state.value)
        assertTrue("the old follow-up cannot leave the disposed intent retained", coverDrafts().isEmpty())
        assertEquals(FieldState(FieldValue.Unset, 0), stored())
        editor.close()
        reopen()
        assertView(CoverStyleView(CoverStyle.Flat, CoverStyle.Flat, CoverStyleStatus.Kept, null), opened().state.value)
    }

    /**
     * A newer choice made while an older one is still unanswered owns the view: the older failure retains nothing, the
     * newer failure is the one retained, and its retry is admitted at the actual durable revision.
     */
    @Test fun aNewerFailedChoiceOwnsRetentionOverAnOlderOne() = runBlocking {
        val gate = Gate()
        val editor = opened(gated(commitGate = gate, lost = 1))
        try {
            editor.select(CoverStyle.Box3d)
            withTimeout(10_000) { gate.reached.await() }
            editor.select(CoverStyle.Physical)
        } finally {
            gate.release.complete(Unit)
        }
        assertView(CoverStyleView(CoverStyle.Physical, CoverStyle.Flat, CoverStyleStatus.Failed, CoverStyleFailure.Unknown),
            editor.settled())
        val retained = coverDrafts().single()
        assertEquals(listOf(DraftField(key, 0, preview = style(CoverStyle.Physical))), retained.content.fields)
        assertEquals(FieldState(FieldValue.Unset, 0), stored())
        editor.retry()
        assertView(CoverStyleView(CoverStyle.Physical, CoverStyle.Physical, CoverStyleStatus.Kept, null), editor.settled())
        assertEquals(style(CoverStyle.Physical), stored().value)
        assertTrue(coverDrafts().isEmpty())
    }
}
