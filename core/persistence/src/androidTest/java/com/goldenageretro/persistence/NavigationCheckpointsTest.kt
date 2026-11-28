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
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NavigationCheckpointsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private val workspace = UUID.randomUUID()
    private val manual = PaneNavigation(ManualLocation(NavigationToken("intro.home"), 1, query = "日本語 🎮"))
    private val slot = NavigationSlot(workspace, NavigationSurface.Primary, CheckpointKind.Manual)
    @Before fun setup() = runBlocking {
        name = "persistence-test-navigation-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name); store.snapshot(); Unit
    }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }
    private suspend fun command(target: NavigationSlot = slot, state: NavigationState = manual): NavigationCommand {
        val read = store.navigation(target)
        return NavigationCommand(read.status.generation, read.status.epoch, UUID.randomUUID(), target,
            read.revision ?: 0, NavigationAction.Put, NavigationCodec.encode(state))
    }
    private suspend fun keep(c: NavigationCommand? = null): NavigationResult.Durable =
        store.checkpoint(c ?: command()).also { assertTrue("Expected Durable, got $it", it is NavigationResult.Durable) } as NavigationResult.Durable
    private suspend fun raw(block: (SQLiteConnection) -> Unit) {
        store.close()
        try { BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use(block) }
        finally { store = DurableStore.open(context, name) }
    }
    private suspend fun forget(target: NavigationSlot = slot): NavigationCommand {
        val read = store.navigation(target)
        return NavigationCommand(read.status.generation, read.status.epoch, UUID.randomUUID(), target,
            requireNotNull(read.revision), NavigationAction.Forget)
    }
    private suspend fun edit(id: UUID = UUID.randomUUID()): EditCommand {
        val s = store.snapshot(); val key = SettingKey.ManualFollow
        return EditCommand(s.generation, s.epoch, id, key.owner, listOf(FieldEdit(key, s.fields.getValue(key).revision, false)))
    }

    @Test fun independentPanesSurviveReopenWithoutAdvancingPreferencesOrUndo() = runBlocking {
        val before = store.snapshot()
        val states = listOf(manual, PaneNavigation(SettingsLocation(SettingsSection.Manual, field = SettingKey.ManualFollow,
            query = "help", focus = SettingsFocus.Control)), PaneNavigation(BrowseLocation(BrowseTab.Favorites,
            selectedGameId = UUID.randomUUID(), focus = BrowseFocus.SelectedCover)), WorkspaceNavigation(NavigationPane.Settings))
        val slots = states.map { NavigationSlot(workspace, NavigationSurface.Primary, it.kind) }
        val commands = states.zip(slots).map { (state, target) -> command(target, state) }
        commands.forEach { keep(it) }
        val secondary = command(slot.copy(surface = NavigationSurface.Secondary), manual.copy(current =
            ManualLocation(NavigationToken("intro.other"), 2)))
        keep(secondary)
        assertEquals(before, store.snapshot()); assertTrue(store.undoHistory().isEmpty()); assertTrue(store.drafts().isEmpty())
        store.close(); store = DurableStore.open(context, name)
        states.zip(slots).forEach { (state, target) -> assertEquals(NavigationDecoded.State(state), store.navigation(target).decoded) }
        assertNotEquals(store.navigation(slot).decoded, store.navigation(secondary.slot).decoded)
        assertEquals(5L, store.navigationStatus().revision); assertEquals(before, store.snapshot())
    }

    @Test fun duplicateOutcomeDoesNotOverwriteNewerCheckpointAndIdentityMisuseFails() = runBlocking {
        val first = command(); val receipt = keep(first)
        val updated = command(state = manual.copy(current = ManualLocation(NavigationToken("next.topic"), 1)))
        keep(updated); val latest = store.navigation(slot)
        assertEquals(receipt, store.checkpoint(first)); assertEquals(latest, store.navigation(slot))
        assertEquals(NavigationResult.OperationIdReused, store.checkpoint(first.copy(payload = updated.payload)))
        assertEquals(NavigationResult.Conflict(latest.revision!!), store.checkpoint(first.copy(operationId = UUID.randomUUID())))
        assertEquals(NavigationResult.WrongGeneration, store.checkpoint(first.copy(generation = UUID.randomUUID())))
        assertEquals(latest, store.navigation(slot))
    }

    @Test fun sameUuidInOtherAuthorityCannotConfirmOrConsumeNavigation() = runBlocking {
        val nav = command(); val ordinary = edit(nav.operationId)
        assertTrue(store.edit(ordinary) is EditResult.Durable); val settings = store.snapshot()
        val receipt = keep(nav); assertEquals(settings, store.snapshot())
        assertEquals(EditResult.Durable(ordinary.operationId, settings.revision), store.edit(ordinary))
        val after = command(); keep(after)
        assertEquals(receipt, store.checkpoint(nav)); assertEquals(settings, store.snapshot())
        assertEquals(1, store.undoHistory().size)
    }

    @Test fun independentSlotsMergeButSameSlotStaleWriteConflicts() = runBlocking {
        val a = command(); val b = command(slot.copy(surface = NavigationSurface.Secondary))
        keep(a); keep(b)
        val a2 = command(); val stale = a2.copy(operationId = UUID.randomUUID())
        keep(a2)
        assertEquals(NavigationResult.Conflict(3), store.checkpoint(stale))
        assertEquals(2L, store.navigation(b.slot).revision)
        assertEquals(NavigationResult.Invalid, store.checkpoint(a.copy(slot = slot.copy(kind = CheckpointKind.Settings))))
    }

    @Test fun forgetIsExplicitRevisionBoundAndRetiresDelayedAbsentSlotRequests() = runBlocking {
        val neverApplied = command(); val first = command(); val kept = keep(first)
        val other = command(slot.copy(surface = NavigationSurface.Secondary)); keep(other)
        val ordinary = edit(); val fieldState = store.snapshot()
        val delete = forget(); val deleted = keep(delete)
        assertNull(store.navigation(slot).revision); assertNotNull(store.navigation(other.slot).revision)
        assertEquals(delete.epoch + 1, store.navigationStatus().epoch)
        assertEquals(NavigationResult.OutcomeExpired, store.checkpoint(neverApplied))
        assertEquals(kept, store.checkpoint(first)); assertEquals(deleted, store.checkpoint(delete))
        assertEquals(fieldState, store.snapshot()); assertTrue(store.edit(ordinary) is EditResult.Durable)
        keep(command()); assertEquals(deleted, store.checkpoint(delete)); assertNotNull(store.navigation(slot).revision)
        val staleForget = delete.copy(operationId = UUID.randomUUID(), epoch = store.navigationStatus().epoch)
        assertTrue(store.checkpoint(staleForget) is NavigationResult.Conflict)
        assertEquals(NavigationResult.Invalid, store.checkpoint(delete.copy(expectedRevision = 0)))
    }

    @Test fun navigationReceiptPressureExpiresOnlyNavigationAndNeverEvictsCheckpoint() = runBlocking {
        val first = command(); val receipt = keep(first); val field = edit(); store.edit(field)
        val settings = store.snapshot(); val next = command()
        raw { it.execSQL("UPDATE navigation_meta SET receiptCount = 50000, receiptBytes = 6200000") }
        assertEquals(receipt, store.checkpoint(first)) // Known outcomes remain readable before pruning.
        assertEquals(NavigationResult.OutcomeExpired, store.checkpoint(next))
        assertEquals(NavigationResult.OutcomeExpired, store.checkpoint(first))
        assertEquals(receipt.revision, store.navigation(slot).revision); assertEquals(settings, store.snapshot())
        assertTrue(store.edit(field) is EditResult.Durable)
        keep(command()); assertEquals(settings, store.snapshot())
    }

    @Test fun foregroundReceiptPressureDoesNotExpireNavigationRequests() = runBlocking {
        val first = command(); keep(first); val next = command(); val before = store.navigationStatus()
        val ordinary = edit()
        raw { it.execSQL("UPDATE store_meta SET receiptCount = 50000, receiptBytes = 6200000") }
        assertEquals(EditResult.OutcomeExpired, store.edit(ordinary))
        assertEquals(before, store.navigationStatus()); keep(next)
        assertEquals(before.epoch, store.navigationStatus().epoch)
    }

    @Test fun storageCapacityRefusesNewSlotButAllowsUpdateAndExplicitReclaim() = runBlocking {
        val ids = (0 until NavigationCheckpoints.MAX_SLOTS).map { UUID(0, it.toLong()) }
        ids.forEach { keep(command(slot.copy(workspaceId = it))) }
        val refused = command(); assertEquals(NavigationResult.Capacity, store.checkpoint(refused))
        assertEquals(128L, store.navigationStatus().revision); assertNull(store.navigation(slot).revision)
        val firstSlot = slot.copy(workspaceId = ids.first()); keep(command(firstSlot)); keep(forget(firstSlot))
        assertEquals(NavigationResult.OutcomeExpired, store.checkpoint(refused))
        keep(command()); assertEquals(32, store.navigationSlots().size)
        val all = mutableListOf<NavigationSummary>(); var after: NavigationSlot? = null
        do { val page = store.navigationSlots(after = after, limit = 17); all.addAll(page); after = page.lastOrNull()?.slot } while (after != null)
        assertEquals(128, all.size); assertEquals(128, all.map { it.slot }.toSet().size)
        assertEquals(1, store.navigationSlots(workspace).size)
    }

    @Test fun invalidCommandsNeverMutateAndSummaryPaginationIsBounded() = runBlocking {
        val c = command(); val before = store.navigationStatus()
        listOf(c.copy(epoch = 0), c.copy(expectedRevision = -1), c.copy(payload = null),
            c.copy(payload = NavigationPayload(ByteArray(32769))), c.copy(payload = NavigationPayload(ByteArray(8))),
            c.copy(action = NavigationAction.Forget)).forEach { assertEquals(NavigationResult.Invalid, store.checkpoint(it)) }
        assertEquals(before, store.navigationStatus())
        suspend fun rejected(limit: Int, after: NavigationSlot? = null) {
            try { store.navigationSlots(workspace, after, limit); fail("Expected invalid page") } catch (_: IllegalArgumentException) { }
        }
        rejected(0); rejected(33); rejected(1, slot.copy(workspaceId = UUID.randomUUID()))
    }

    @Test fun receiptFailureRollsBackPayloadAndForgetEpochThenSameRequestCanRetry() = runBlocking {
        val first = command(); keep(first); val next = command()
        val before = store.navigation(slot); val settings = store.snapshot()
        raw { it.execSQL("CREATE TRIGGER reject_navigation BEFORE INSERT ON navigation_receipt BEGIN SELECT RAISE(ABORT, 'fixture'); END") }
        assertEquals(NavigationResult.OutcomeUnknown, store.checkpoint(next)); assertEquals(before, store.navigation(slot))
        val forget = forget(); assertEquals(NavigationResult.OutcomeUnknown, store.checkpoint(forget))
        assertEquals(before, store.navigation(slot)); assertEquals(settings, store.snapshot())
        raw { it.execSQL("DROP TRIGGER reject_navigation") }
        keep(forget); assertNull(store.navigation(slot).revision)
        assertEquals(NavigationResult.OutcomeExpired, store.checkpoint(next))
    }

    @Test fun corruptedAndFuturePayloadsStayStoredWithHonestDecodeStatus() = runBlocking {
        keep(); val before = store.navigationStatus()
        raw { it.execSQL("UPDATE navigation_checkpoint SET payload = zeroblob(1048576)") }
        assertEquals(NavigationDecoded.Invalid, store.navigation(slot).decoded); assertEquals(before, store.navigationStatus())
        raw { db -> db.prepare("SELECT length(payload) FROM navigation_checkpoint").use { assertTrue(it.step()); assertEquals(1048576L, it.getLong(0)) } }
        val future = NavigationCodec.encode(manual).bytes().also { it[7] = 2 }
        raw { db -> db.prepare("UPDATE navigation_checkpoint SET payload = ?").use { it.bindBlob(1, future); it.step() } }
        assertEquals(NavigationDecoded.UnsupportedVersion(2), store.navigation(slot).decoded)
        val wrongPane = NavigationCodec.encode(WorkspaceNavigation(NavigationPane.Browse)).bytes()
        raw { db -> db.prepare("UPDATE navigation_checkpoint SET payload = ?").use { it.bindBlob(1, wrongPane); it.step() } }
        assertEquals(NavigationDecoded.Invalid, store.navigation(slot).decoded); assertEquals(before, store.navigationStatus())
    }

    @Test fun recoveryPreservesCheckpointAndSourceButRotatesBothIdentities() = runBlocking {
        val original = command(); keep(original); val before = store.navigation(slot); val settings = store.snapshot()
        val file = DatabaseGenerations.activeFile(context, name)
        val candidate = store.inspectRecovery().candidates.single()
        assertEquals(NavigationResult.RecoveryRequired, store.checkpoint(original))
        store.recover(candidate, UUID.randomUUID())
        val after = store.navigation(slot)
        assertEquals(before.decoded, after.decoded); assertEquals(before.revision, after.revision)
        assertNotEquals(before.status.generation, after.status.generation); assertEquals(before.status.epoch + 1, after.status.epoch)
        assertEquals(before.status.revision, after.status.revision); assertEquals(settings.fields, store.snapshot().fields)
        assertEquals(NavigationResult.WrongGeneration, store.checkpoint(original))
        assertEquals(NavigationResult.OutcomeExpired, store.checkpoint(original.copy(generation = after.status.generation)))
        assertEquals(candidate.fingerprint, DatabaseGenerations.fingerprint(file, DatabaseGenerations.VERSION))
        store.close(); store = DurableStore.open(context, name); assertEquals(after, store.navigation(slot))
        keep(command()); Unit
    }

    @Test fun fingerprintIncludesEntireBlobAndEarlierSchemasRemainUnchanged() = runBlocking {
        keep(); store.close(); val file = DatabaseGenerations.activeFile(context, name)
        val prior = DatabaseGenerations.fingerprint(file, 7); val original = DatabaseGenerations.fingerprint(file, 8)
        raw { db -> db.prepare("UPDATE navigation_checkpoint SET payload = ?").use {
            it.bindBlob(1, NavigationCodec.encode(manual.copy(current = ManualLocation(NavigationToken("intro.changed"), 1))).bytes()); it.step()
        } }
        assertEquals(prior, DatabaseGenerations.fingerprint(file, 7)); assertNotEquals(original, DatabaseGenerations.fingerprint(file, 8))
        raw { it.execSQL("UPDATE navigation_checkpoint SET payload = zeroblob(32769)") }
        try { DatabaseGenerations.fingerprint(file, 8); fail("Oversize checkpoint must block recovery fingerprint") }
        catch (_: DatabaseRecoveryRequired) { }
    }

    @Test fun exhaustedCountersRefuseWithoutWrappingOrMutating() = runBlocking {
        keep(); val next = command()
        raw { it.execSQL("UPDATE navigation_meta SET revision = 9223372036854775807") }
        assertEquals(NavigationResult.Capacity, store.checkpoint(next)); assertEquals(1L, store.navigation(slot).revision)
        raw { it.execSQL("UPDATE navigation_meta SET revision = 1, epoch = 9223372036854775807, retiredThrough = 9223372036854775806") }
        assertEquals(NavigationResult.Capacity, store.checkpoint(forget())); assertNotNull(store.navigation(slot).revision)
    }

    @Test fun busyAndClosedAreExplicitWithoutUnboundedWriterAdmission() = runBlocking {
        withTimeout(10_000) {
            val c = command(); val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val held = launch { store.assetTransaction { entered.complete(Unit); release.await() } }
            try { entered.await(); assertEquals(NavigationResult.Busy, store.checkpoint(c)) }
            finally { release.complete(Unit); held.join() }
            assertNull(store.navigation(slot).revision); keep(c); store.close()
            assertEquals(NavigationResult.Closed, store.checkpoint(c))
        }
    }
}
