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
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The systems switched off the slot machine's reels on a real, disposable store (IMPLEMENTATION-BASELINE-682; INV-585),
 * derived from [CoverStyleEditorTest]. Each test owns a randomly named database deleted afterwards. Where an outcome must
 * be uncertain, a test queue wraps the real store's own edit entry and withholds only its reply (optionally without
 * writing); every write, receipt, draft and read is the real store's.
 */
@RunWith(AndroidJUnit4::class)
class ReelSystemsEditorTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private val extraQueues = mutableListOf<EditQueue>()
    private val key = SettingKey.ReelSystemsOff

    @Before fun setup() = runBlocking {
        name = "persistence-test-reels-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name); store.snapshot(); Unit
    }

    @After fun cleanup() = runBlocking {
        extraQueues.forEach { it.close() }
        store.close()
        check(name.startsWith("persistence-test-"))
        deleteTestDatabase(context, name)
        Unit
    }

    private suspend fun opened(queue: EditQueue? = null): ReelSystemsEditor =
        (ReelSystemsEditor.forTesting(store, queue) as ReelSystemsOpen.Opened).editor

    private suspend fun ReelSystemsEditor.settled(): ReelSystemsView =
        withTimeout(10_000) { state.first { it.status != ReelSystemsStatus.Pending } }

    private fun assertView(expected: ReelSystemsView, actual: ReelSystemsView) {
        assertTrue(actual.occurrence >= 0)
        assertEquals(expected.copy(occurrence = actual.occurrence), actual)
    }

    private fun view(off: Set<String>, durable: Set<String>, status: ReelSystemsStatus, failure: ReelSystemsFailure?) =
        ReelSystemsView(off, durable, status, failure)

    private suspend fun stored(): FieldState = store.snapshot().fields.getValue(key)

    private suspend fun reelDrafts(): List<EditorDraft> = store.drafts(ReelSystemsEditor.DRAFT_WORKSPACE)

    private suspend fun reopen() {
        extraQueues.forEach { it.close() }; extraQueues.clear()
        store.close(); store = DurableStore.open(context, name)
    }

    /** A queue whose first [lost] commits lose their reply: with [write] the store commits first, without it nothing. */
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

    private fun set(vararg systems: String) = requireNotNull(FieldValue.SystemSet.of(systems.toSet()))

    @Test fun theFieldIsOneReviewedRandomSetting() {
        assertEquals("random.reelSystemsOff", key.wire)
        assertEquals("random", key.owner)
        assertEquals("system-set", key.type)
        assertEquals(1, SettingKey.entries.count { it.type == "system-set" })
        SettingsLocation(SettingsSection.Library, field = key, focus = SettingsFocus.Control)
        try { SettingsLocation(SettingsSection.Appearance, field = key); fail() } catch (_: IllegalArgumentException) { }
    }

    /** Forced red: only shipped systems, one exact sorted encoding; anything else is refused, never converted. */
    @Test fun storedSetsDecodeStrictly() {
        assertEquals(set("nes", "switch"), key.decode("nes,switch"))
        assertEquals("nes,switch", set("switch", "nes").encoded())
        assertEquals("the empty set is its own value, not unset", set(), key.decode(""))
        assertEquals(FieldValue.Unset, key.decode(null))
        val every = PlatformTable.ENTRIES.map { it.platformId }.toSet()
        assertEquals("every shipped system can be switched off", every, FieldValue.SystemSet.of(every)?.systems)
        listOf("switch,nes", "nes,nes", "nes,", ",nes", "nes, switch", "NES", "snes", "nes;switch", " nes", "gold").forEach { raw ->
            try { key.decode(raw); fail(raw) } catch (_: IllegalStateException) { }
        }
        assertNull("an unknown system is refused", FieldValue.SystemSet.of(setOf("nes", "not-a-system")))
        assertNull("more than the cap is refused", FieldValue.SystemSet.of((0..FieldValue.SystemSet.MAX_SYSTEMS).map { "x$it" }.toSet()))
        assertTrue(key.accepts(FieldValue.Unset))
        assertTrue(key.accepts(set("nes")))
        assertFalse(key.accepts(FieldValue.BooleanValue(true)))
        assertFalse(key.accepts(FieldValue.CoverStyleValue(CoverStyle.Flat)))
        assertFalse("other keys refuse a set", SettingKey.CoverStyle.accepts(set("nes")))
        assertFalse(SettingKey.ManualFollow.accepts(set("nes")))
    }

    /** The appended digest discriminator: each set is its own command, and an equal set is the same command. */
    @Test fun eachSetIsItsOwnCommand() {
        val generation = UUID.randomUUID()
        val operation = UUID.randomUUID()
        fun command(value: FieldValue) = EditCommand(generation, 1, operation, "random", listOf(FieldEdit(key, 4, value)))
        val digests = listOf(set(), set("nes"), set("switch"), set("nes", "switch"), FieldValue.Unset).map { command(it).canonicalDigest() }
        assertEquals(digests.size, digests.toSet().size)
        assertEquals(digests[3], command(set("switch", "nes")).canonicalDigest())
        assertNotEquals("a set never collides with a cover style of the same text",
            EditCommand(generation, 1, operation, "random", listOf(FieldEdit(key, 4, set("nes")))).canonicalDigest(),
            EditCommand(generation, 1, operation, "appearance", listOf(FieldEdit(SettingKey.CoverStyle, 4,
                FieldValue.CoverStyleValue(CoverStyle.Flat)))).canonicalDigest())
    }

    /** Unset is every system on, Kept, from an exact read; opening writes nothing. */
    @Test fun openingIsReadOnlyAndUnsetIsEverySystemOn() = runBlocking {
        val before = store.snapshot()
        val editor = opened()
        assertView(view(emptySet(), emptySet(), ReelSystemsStatus.Kept, null), editor.state.value)
        assertEquals(before.revision, store.snapshot().revision)
        assertEquals(FieldState(FieldValue.Unset, 0), stored())
        assertTrue(reelDrafts().isEmpty())
        editor.close()
    }

    /** No Save step: a switch persists on its own, Kept only from the store's receipt, and survives reopen. */
    @Test fun aSwitchPersistsWithoutSaveAndSurvivesReopen() = runBlocking {
        val editor = opened()
        editor.switch("nintendo-3ds", on = false)
        val shown = editor.state.value
        assertEquals(setOf("nintendo-3ds"), shown.off)
        if (shown.status == ReelSystemsStatus.Kept) assertEquals(set("nintendo-3ds"), stored().value)
        else assertEquals(ReelSystemsStatus.Pending, shown.status)
        assertView(view(setOf("nintendo-3ds"), setOf("nintendo-3ds"), ReelSystemsStatus.Kept, null), editor.settled())
        val durable = stored()
        assertEquals(set("nintendo-3ds"), durable.value)
        editor.close()
        reopen()
        assertEquals(durable, stored())
        assertView(view(setOf("nintendo-3ds"), setOf("nintendo-3ds"), ReelSystemsStatus.Kept, null), opened().state.value)
    }

    /** Forced red: quick switches build on the shown set, so none is lost; a no-op or unknown switch writes nothing. */
    @Test fun quickSwitchesChainAndNoneIsLost() = runBlocking {
        val editor = opened()
        editor.switch("nintendo-3ds", on = false)
        editor.switch("switch", on = false)
        editor.switch("gamecube", on = false)
        editor.switch("switch", on = true)
        assertView(view(setOf("nintendo-3ds", "gamecube"), setOf("nintendo-3ds", "gamecube"), ReelSystemsStatus.Kept, null),
            editor.settled())
        assertEquals(set("gamecube", "nintendo-3ds"), stored().value)
        assertEquals("four ordered commits", 4L, stored().revision)
        editor.switch("gamecube", on = false)
        editor.switch("not-a-system", on = false)
        editor.switch("wii", on = true)
        assertEquals("nothing changed, nothing written", 4L, stored().revision)
        editor.switch("nintendo-3ds", on = true)
        editor.switch("gamecube", on = true)
        assertView(view(emptySet(), emptySet(), ReelSystemsStatus.Kept, null), editor.settled())
        assertEquals("all back on is an explicit empty set", set(), stored().value)
    }

    /** Forced red: a second editor's stale switch, and its retry, can never overwrite the newer set. */
    @Test fun concurrentEditorsCannotOverwriteANewerSet() = runBlocking {
        val first = opened()
        val second = opened()
        first.switch("nes", on = false)
        assertEquals(ReelSystemsStatus.Kept, first.settled().status)
        second.switch("wii", on = false)
        assertView(view(setOf("wii"), setOf("nes"), ReelSystemsStatus.Failed, ReelSystemsFailure.Conflict), second.settled())
        assertEquals(set("nes"), stored().value)
        second.retry()
        assertEquals(ReelSystemsFailure.Conflict, second.settled().failure)
        assertEquals(set("nes"), stored().value)
        assertTrue("a conflict is not retained as a draft", reelDrafts().isEmpty())
        second.useCurrent()
        assertView(view(setOf("nes"), setOf("nes"), ReelSystemsStatus.Kept, null), second.state.value)
        second.switch("wii", on = false)
        assertView(view(setOf("nes", "wii"), setOf("nes", "wii"), ReelSystemsStatus.Kept, null), second.settled())
    }

    /** A lost reply stays Failed (never Kept without a receipt); the exact retry is answered by the original receipt. */
    @Test fun aLostReplyIsResolvedByTheExactReceiptWithoutWritingAgain() = runBlocking {
        val editor = opened(losing(lost = 1, write = true))
        editor.switch("switch", on = false)
        val failed = editor.settled()
        assertEquals(ReelSystemsStatus.Failed, failed.status)
        assertEquals(ReelSystemsFailure.Unknown, failed.failure)
        val written = stored()
        assertEquals(set("switch"), written.value)
        val revision = store.snapshot().revision
        editor.retry()
        assertView(view(setOf("switch"), setOf("switch"), ReelSystemsStatus.Kept, null), editor.settled())
        assertEquals("answered by the receipt, not a second write", revision, store.snapshot().revision)
        assertEquals(written, stored())
        assertTrue(reelDrafts().isEmpty())
    }

    /** An unwritten switch is retained as a setting draft; reopening inspects it without executing it; retry applies it. */
    @Test fun anUnwrittenSwitchIsRetainedAndReopenedForInspectionOnly() = runBlocking {
        val editor = opened(losing(lost = 1, write = false))
        editor.switch("nintendo-3ds", on = false)
        assertView(view(setOf("nintendo-3ds"), emptySet(), ReelSystemsStatus.Failed, ReelSystemsFailure.Unknown), editor.settled())
        assertEquals(FieldState(FieldValue.Unset, 0), stored())
        val draft = reelDrafts().single()
        assertEquals(DraftKind.SettingPreview, draft.content.kind)
        assertEquals(listOf(DraftField(key, 0, preview = set("nintendo-3ds"))), draft.content.fields)
        editor.close()
        reopen()
        val before = store.snapshot().revision
        val recovered = opened()
        assertView(view(setOf("nintendo-3ds"), emptySet(), ReelSystemsStatus.Failed, ReelSystemsFailure.Unknown),
            recovered.state.value)
        assertEquals("opening does not execute the draft", before, store.snapshot().revision)
        recovered.retry()
        assertView(view(setOf("nintendo-3ds"), setOf("nintendo-3ds"), ReelSystemsStatus.Kept, null), recovered.settled())
        assertEquals(set("nintendo-3ds"), stored().value)
        assertTrue(reelDrafts().isEmpty())
    }

    /** Use current is the explicit disposition: the draft is discarded and the durable set shown, unchanged. */
    @Test fun useCurrentExplicitlyDisposesARecoveredDraft() = runBlocking {
        val editor = opened(losing(lost = 1, write = false))
        editor.switch("wii", on = false)
        editor.settled()
        editor.close()
        reopen()
        val recovered = opened()
        assertEquals(ReelSystemsStatus.Failed, recovered.state.value.status)
        recovered.useCurrent()
        assertView(view(emptySet(), emptySet(), ReelSystemsStatus.Kept, null), recovered.state.value)
        assertTrue(reelDrafts().isEmpty())
        assertEquals(FieldState(FieldValue.Unset, 0), stored())
    }

    /** Forced red: a setting draft carries only a random field's own value; an appearance draft never carries one. */
    @Test fun aSettingDraftCarriesOnlyItsOwnersFields() {
        val id = UUID.randomUUID()
        DraftContent(ReelSystemsEditor.DRAFT_WORKSPACE, DraftKind.SettingPreview, listOf(DraftField(key, 0, preview = set("nes"))))
            .encoded(id, 0)
        listOf(
            DraftField(SettingKey.CoverStyle, 0, preview = FieldValue.CoverStyleValue(CoverStyle.Flat)),
            DraftField(key, 0, preview = FieldValue.CoverStyleValue(CoverStyle.Flat)),
            DraftField(key, 0, raw = "nes", problem = DraftProblem.Incomplete),
        ).forEach { field ->
            try { DraftContent(UUID.randomUUID(), DraftKind.SettingPreview, listOf(field)).encoded(id, 0); fail("$field") }
            catch (_: IllegalArgumentException) { }
        }
        try {
            DraftContent(UUID.randomUUID(), DraftKind.AppearancePreview, listOf(DraftField(key, 0, preview = set("nes"))))
                .encoded(id, 0)
            fail("an appearance draft refuses a random field")
        } catch (_: IllegalArgumentException) { }
    }

    /** Observation emits only verified durable sets while collected, and null when unavailable. */
    @Test fun observationEmitsOnlyVerifiedDurableSets() = runBlocking {
        val seen = Channel<Set<String>?>(Channel.UNLIMITED)
        val collector = CoroutineScope(Dispatchers.Default).launch { ReelSystemsEditor.observe(store).collect { seen.send(it) } }
        try {
            assertEquals("unset is every system on", emptySet<String>(), withTimeout(10_000) { seen.receive() })
            val editor = opened()
            editor.switch("switch", on = false)
            editor.settled()
            var latest: Set<String>? = null
            withTimeout(10_000) { while (latest != setOf("switch")) latest = seen.receive() }
        } finally {
            collector.cancelAndJoin()
        }
        store.close()
        assertNull(withTimeout(10_000) { ReelSystemsEditor.observe(store).first() })
        store = DurableStore.open(context, name)
    }

    /** A stored value outside the domain is unavailable, never converted to a set and never rewritten. */
    @Test fun anInvalidStoredValueIsUnavailableAndUntouched() = runBlocking {
        store.close()
        BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use { connection ->
            connection.prepare("INSERT INTO user_field(fieldKey, scope, type, value, revision) VALUES ('random.reelSystemsOff', 'global', 'system-set', 'switch,nes', 0)")
                .use { it.step() }
        }
        store = DurableStore.open(context, name)
        assertEquals(ReelSystemsOpen.Unavailable, ReelSystemsEditor.forTesting(store))
        assertNull(withTimeout(10_000) { ReelSystemsEditor.observe(store).first() })
        store.close()
        val raw = BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use { connection ->
            connection.prepare("SELECT value FROM user_field WHERE fieldKey = 'random.reelSystemsOff'").use {
                check(it.step()); it.getText(0)
            }
        }
        assertEquals("switch,nes", raw)
        store = DurableStore.open(context, name)
    }
}
