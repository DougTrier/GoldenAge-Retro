/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanActionMembershipTest {
    @Test fun explicitFirstActionInitializesIdleAllocatorWithoutConsumingASequence() = runBlocking {
        fixture { store ->
            val owner=ScanActionMembership.forStore(store); val id=UUID.randomUUID()
            val created=found(owner.begin(id))
            assertEquals(1L,store.assetTransaction { ScanAdmissionSequence.observe(this) })
            assertEquals(created,found(owner.begin(id)))
            owner.stop(id,created.revision)
            found(owner.begin(UUID.randomUUID()))
            assertEquals(1L,store.assetTransaction { ScanAdmissionSequence.next(this) })
            assertEquals(2L,store.assetTransaction { ScanAdmissionSequence.observe(this) })
        }
    }

    @Test fun ignoredOrAlteredInitializationRollsBackTheWholeFirstAction() = runBlocking {
        for(body in listOf("SELECT RAISE(IGNORE);","UPDATE scan_admission_meta SET nextSequence=2;")) fixture { store ->
            store.assetTransaction {
                val whenRun=if(body.startsWith("SELECT")) "BEFORE INSERT ON scan_admission_meta" else "AFTER INSERT ON scan_action"
                execSQL("CREATE TEMP TRIGGER break_initialization $whenRun BEGIN $body END")
            }
            val owner=ScanActionMembership.forStore(store)
            assertEquals(ScanActionMembershipResult.Ineligible,owner.begin(UUID.randomUUID()))
            assertEquals(ScanActionMembershipResult.Missing,owner.active())
            assertEquals(0L,store.assetTransaction {
                usePrepared("SELECT COUNT(*) FROM scan_admission_meta") { check(it.step()); it.getLong(0) }
            })
        }
    }

    @Test fun missingAllocatorWithRetainedActionHistoryCannotBeInitializedAgain() = runBlocking {
        fixture { store ->
            val owner=ScanActionMembership.forStore(store); val id=UUID.randomUUID()
            val action=found(owner.begin(id)); owner.stop(id,action.revision)
            store.assetTransaction { execSQL("DELETE FROM scan_admission_meta") }
            assertEquals(ScanActionMembershipResult.Ineligible,owner.begin(UUID.randomUUID()))
            assertEquals("stopped",found(owner.read(id)).phase)
            assertEquals(ScanActionMembershipResult.Missing,owner.active())
        }
    }

    @Test fun ignoredActionInsertDoesNotAcknowledgeAnActionThatDoesNotExist() = runBlocking {
        fixture { store ->
            store.assetTransaction { execSQL("CREATE TRIGGER ignore_action BEFORE INSERT ON scan_action BEGIN SELECT RAISE(IGNORE); END") }
            val owner = ScanActionMembership.forStore(store); val id = UUID.randomUUID()
            assertEquals(ScanActionMembershipResult.Ineligible, owner.begin(id))
            assertEquals(ScanActionMembershipResult.Missing, owner.read(id))
            assertEquals(0L,store.assetTransaction {
                usePrepared("SELECT COUNT(*) FROM scan_admission_meta") { check(it.step()); it.getLong(0) }
            })
        }
    }

    @Test fun ignoredMembershipInsertCannotSealIncompleteCapture() = runBlocking {
        fixture { store ->
            seed(store, 2); val owner = ScanActionMembership.forStore(store); val id = UUID.randomUUID(); val before = found(owner.begin(id))
            store.assetTransaction { execSQL("CREATE TRIGGER ignore_member BEFORE INSERT ON scan_action_root WHEN NEW.rootId='root-00001' BEGIN SELECT RAISE(IGNORE); END") }
            assertEquals(ScanActionMembershipResult.Ineligible, owner.captureNext(id, before.revision))
            assertEquals(0L, members(store, id)); assertEquals(ScanActionMembershipResult.Found(before), owner.read(id))
        }
    }

    @Test fun ignoredCaptureCursorUpdateCannotLeaveUnacknowledgedMembers() = runBlocking {
        fixture { store ->
            seed(store, 2); val owner = ScanActionMembership.forStore(store); val id = UUID.randomUUID(); val before = found(owner.begin(id))
            store.assetTransaction { execSQL("CREATE TRIGGER ignore_cursor BEFORE UPDATE ON scan_action BEGIN SELECT RAISE(IGNORE); END") }
            assertEquals(ScanActionMembershipResult.Ineligible, owner.captureNext(id, before.revision))
            assertEquals(0L, members(store, id)); assertEquals(ScanActionMembershipResult.Found(before), owner.read(id))
        }
    }

    @Test fun ignoredStopDoesNotClaimTheActiveSlotWasReleased() = runBlocking {
        fixture { store ->
            val owner = ScanActionMembership.forStore(store); val id = UUID.randomUUID(); val before = found(owner.begin(id))
            store.assetTransaction { execSQL("CREATE TRIGGER ignore_stop BEFORE UPDATE ON scan_action BEGIN SELECT RAISE(IGNORE); END") }
            assertEquals(ScanActionMembershipResult.Ineligible, owner.stop(id, before.revision))
            assertEquals(ScanActionMembershipResult.Found(before), owner.active())
        }
    }

    @Test fun abortedOrAlteredCaptureRollsBackMembersCursorAndRootMutation() = runBlocking {
        val faults = listOf(
            "BEFORE INSERT ON scan_action_root WHEN NEW.rootId='root-00001' BEGIN SELECT RAISE(ABORT,'fixture'); END",
            "AFTER INSERT ON scan_action_root BEGIN UPDATE scan_action_root SET availability='changed' WHERE actionId=NEW.actionId AND rootId=NEW.rootId; END",
            "AFTER INSERT ON scan_action_root BEGIN UPDATE scan_action_root SET availabilityRevision=1.5 WHERE actionId=NEW.actionId AND rootId=NEW.rootId; END",
            "AFTER INSERT ON scan_action_root BEGIN UPDATE scan_action SET afterRootId='wrong' WHERE actionId=NEW.actionId; END",
            "AFTER UPDATE ON scan_action BEGIN UPDATE scan_action SET actionRevision=999 WHERE actionId=NEW.actionId; END",
            "AFTER INSERT ON scan_action_root BEGIN UPDATE library_root SET availabilityRevision=availabilityRevision+1 WHERE rootId=NEW.rootId; END",
        )
        for (fault in faults) fixture { store ->
            seed(store, 2); val owner = ScanActionMembership.forStore(store); val id = UUID.randomUUID(); val before = found(owner.begin(id))
            val registry = store.assetTransaction { RootRegistryEpoch.current(this) }
            store.assetTransaction { execSQL("CREATE TRIGGER fail_capture $fault") }
            val result = owner.captureNext(id,before.revision)
            assertTrue(result.toString(), result == ScanActionMembershipResult.Ineligible || result == ScanActionMembershipResult.RegistryChanged)
            assertEquals(0L,members(store,id)); assertEquals(ScanActionMembershipResult.Found(before),owner.read(id))
            assertEquals(registry,store.assetTransaction { RootRegistryEpoch.current(this) })
        }
    }

    @Test fun alteredBeginAndStopCannotFabricateProgressOrRelease() = runBlocking {
        fixture { store ->
            seed(store,1)
            store.assetTransaction { execSQL("CREATE TRIGGER alter_begin AFTER INSERT ON scan_action BEGIN UPDATE scan_action SET phase='sealed' WHERE actionId=NEW.actionId; END") }
            val owner=ScanActionMembership.forStore(store); val id=UUID.randomUUID()
            assertEquals(ScanActionMembershipResult.Ineligible,owner.begin(id)); assertEquals(ScanActionMembershipResult.Missing,owner.active())
        }
        fixture { store ->
            val owner=ScanActionMembership.forStore(store); val id=UUID.randomUUID(); val before=found(owner.begin(id))
            store.assetTransaction { execSQL("CREATE TRIGGER alter_stop AFTER UPDATE ON scan_action BEGIN UPDATE scan_action SET actionRevision=999 WHERE actionId=NEW.actionId; END") }
            assertEquals(ScanActionMembershipResult.Ineligible,owner.stop(id,before.revision)); assertEquals(ScanActionMembershipResult.Found(before),owner.active())
        }
    }

    @Test fun moreThanOnePageCapturesAllRootsIncludingUnavailableThenSeals() = runBlocking {
        fixture { store ->
            seed(store, 260)
            val owner = ScanActionMembership.forStore(store); val id = UUID.randomUUID()
            var current = found(owner.begin(id))
            assertEquals(ScanActionMembershipResult.Found(current), owner.begin(id))
            current = found(owner.captureNext(id, current.revision))
            assertEquals("collecting", current.phase); assertEquals(128L, members(store, id))
            val first = current
            current = found(owner.captureNext(id, current.revision))
            assertEquals(256L, members(store, id))
            assertEquals(ScanActionMembershipResult.Changed(current), owner.captureNext(id, first.revision))
            current = found(owner.captureNext(id, current.revision))
            assertEquals("sealed", current.phase); assertEquals(260L, members(store, id))
            assertEquals(ScanActionMembershipResult.Ineligible, owner.captureNext(id, current.revision))
            store.assetTransaction {
                usePrepared("SELECT COUNT(*) FROM scan_action_root WHERE availability='unavailable'") { check(it.step()); assertEquals(130L, it.getLong(0)) }
                usePrepared("SELECT COUNT(*) FROM scan_generation") { check(it.step()); assertEquals(0L, it.getLong(0)) }
            }
        }
    }

    @Test fun registryMutationBetweenPagesRefusesWithoutAcceptingPartialMembership() = runBlocking {
        fixture { store ->
            seed(store, 130)
            val owner = ScanActionMembership.forStore(store); val id = UUID.randomUUID()
            val first = found(owner.captureNext(id, found(owner.begin(id)).revision))
            store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=2 WHERE rootId='root-00000'") }
            assertEquals(ScanActionMembershipResult.RegistryChanged, owner.captureNext(id, first.revision))
            assertEquals(128L, members(store, id))
            assertEquals(ScanActionMembershipResult.Found(first), owner.read(id))
            assertEquals("stopped", found(owner.stop(id, first.revision)).phase)
        }
    }

    @Test fun cancellationMidPageRollsBackMembersAndCursorAndLeavesExplicitRecovery() = runBlocking {
        fixture { store ->
            seed(store, 130)
            val job = Job(); var checkpoints = 0
            val owner = ScanActionMembership.forStoreWithCheckpoint(store) { if (++checkpoints == 5) job.cancel() }
            val id = UUID.randomUUID(); val before = found(owner.begin(id))
            var outcome: ScanActionMembershipResult? = null
            try { withContext(job) { outcome = owner.captureNext(id, before.revision) } } catch (_: CancellationException) { }
            assertEquals(ScanActionMembershipResult.Cancelled, outcome)
            assertEquals(0L, members(store, id))
            assertEquals(ScanActionMembershipResult.Found(before), owner.read(id))
        }
    }

    @Test fun activeActionCasAndStoreOwnerCannotBeBypassedAndStopPreservesHistory() = runBlocking {
        fixture { store ->
            seed(store, 1)
            val owner = ScanActionMembership.forStore(store); val first = UUID.randomUUID(); val second = UUID.randomUUID()
            val start = found(owner.begin(first))
            assertEquals(ScanActionMembershipResult.Busy(first), owner.begin(second))
            val sealed = found(owner.captureNext(first, start.revision))
            assertEquals(ScanActionMembershipResult.Changed(sealed), owner.stop(first, start.revision))
            val stopped = found(owner.stop(first, sealed.revision))
            assertEquals(ScanActionMembershipResult.Found(stopped), owner.stop(first, sealed.revision))
            assertEquals(1L, members(store, first))
            assertEquals("collecting", found(owner.begin(second)).phase)
            store.assetTransaction { execSQL("UPDATE store_meta SET generation='${UUID.randomUUID()}'") }
            assertEquals(ScanActionMembershipResult.StoreChanged, owner.captureNext(second, 1))
        }
    }

    @Test fun reopenLoadsProgressWithoutStartingOrCompletingAnyWork() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-action-reopen-${UUID.randomUUID()}.db"
        var store = DurableStore.open(context, name)
        try {
            seed(store, 129)
            val id = UUID.randomUUID(); val owner = ScanActionMembership.forStore(store)
            val saved = found(owner.captureNext(id, found(owner.begin(id)).revision))
            store.close(); store = DurableStore.open(context, name)
            val restored = ScanActionMembership.forStore(store)
            assertEquals(ScanActionMembershipResult.Found(saved), restored.read(id))
            assertEquals(128L, members(store, id))
            assertEquals(ScanActionMembershipResult.Busy(id), restored.begin(UUID.randomUUID()))
            assertEquals("sealed", found(restored.captureNext(id, saved.revision)).phase)
            assertEquals(129L, members(store, id))
        } finally { store.close(); deleteTestDatabase(context, name) }
    }

    @Test fun zeroRootsSealsAnEmptyActionWithoutClaimingALibraryResult() = runBlocking {
        fixture { store ->
            val owner = ScanActionMembership.forStore(store); val id = UUID.randomUUID()
            val sealed = found(owner.captureNext(id, found(owner.begin(id)).revision))
            assertEquals("sealed", sealed.phase); assertEquals(null, sealed.afterRootId)
            assertEquals(0L, members(store, id))
        }
    }

    private fun found(result: ScanActionMembershipResult) = (result as ScanActionMembershipResult.Found).action
    private suspend fun members(store: DurableStore, id: UUID) = store.assetTransaction {
        usePrepared("SELECT COUNT(*) FROM scan_action_root WHERE actionId=?") { it.bindText(1, id.toString()); check(it.step()); it.getLong(0) }
    }
    private suspend fun seed(store: DurableStore, count: Int) = store.assetTransaction {
        repeat(count) { index ->
            val id = "root-${index.toString().padStart(5,'0')}"
            val state = if (index % 2 == 0) "available" else "unavailable"
            execSQL("INSERT INTO library_root VALUES ('$id',NULL,'content://fixture/tree/$id','$state',1,'profile','fixture','$id')")
        }
    }
    private suspend fun fixture(block: suspend (DurableStore) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-action-membership-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try { block(store) } finally { store.close(); deleteTestDatabase(context, name) }
    }
}
