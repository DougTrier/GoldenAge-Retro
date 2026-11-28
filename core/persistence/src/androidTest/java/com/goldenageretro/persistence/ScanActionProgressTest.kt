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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanActionProgressTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var membership: ScanActionMembership
    private lateinit var progress: ScanActionProgress
    private lateinit var action: ScanActionSnapshot

    @Before fun setup() { name = "persistence-test-action-progress-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name) }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun distinctRootsKeepExactIntentsAndWaitForBothReceiptsBeforeReady() = runBlocking {
        start(2)
        val before = action
        val first = request(0)
        assertEquals(ScanActionProgressResult.Changed(action), progress.request(action.actionId, before.revision, root(0)))
        assertEquals(ScanActionProgressResult.Requested(action, first), progress.request(action.actionId, action.revision, root(0)))
        assertEquals(0L, count("scan_generation"))
        val second = request(1)
        assertTrue(first.generationId != second.generationId)
        assertEquals(ScanActionProgressResult.Waiting(action), progress.barrier(action.actionId, action.revision))
        val receipt = complete(first)
        acknowledge(receipt)
        val completed = action
        assertTrue(progress.acknowledge(action.actionId, action.revision, receipt) is ScanActionProgressResult.Recorded)
        assertEquals(completed, saved())
        assertEquals(ScanActionProgressResult.Waiting(action), progress.barrier(action.actionId, action.revision))
        acknowledge(complete(second))
        val ready = progress.barrier(action.actionId, action.revision) as ScanActionProgressResult.Barrier
        action = ready.action
        assertTrue(ready.completeScope); assertEquals("ready", action.phase)
        assertEquals(ready, progress.barrier(action.actionId, action.revision))
        assertEquals(ScanActionMembershipResult.Busy(action.actionId), membership.begin(UUID.randomUUID()))
        assertEquals(0L, count("content_set"))
        assertEquals("stopped", (membership.stop(action.actionId, action.revision) as ScanActionMembershipResult.Found).action.phase)
        assertEquals(2L, count("scan_action_root"))
    }

    @Test fun phasePagingBeyond128AndUnavailableRootsKeepPartialEvidence() = runBlocking {
        start(260, unavailable = true)
        var cursor: String? = null
        val seen = mutableListOf<String>()
        do {
            val page = progress.page(action.actionId, action.revision, "captured", cursor) as ScanActionProgressResult.Page
            assertTrue(page.members.size <= 128)
            seen.addAll(page.members.map { it.rootId }); cursor = page.nextRootId
            for (member in page.members) {
                val result = progress.request(action.actionId, action.revision, member.rootId) as ScanActionProgressResult.Recorded
                action = result.action; assertEquals("unavailable", result.member.phase)
                assertEquals(null, result.member.requestedGenerationId)
            }
        } while (cursor != null)
        assertEquals(260, seen.toSet().size)
        val barrier = progress.barrier(action.actionId, action.revision) as ScanActionProgressResult.Barrier
        assertEquals(false, barrier.completeScope); assertEquals("partial", barrier.action.phase)
        assertEquals(0L, count("scan_generation")); assertEquals(0L, count("scan_publication_receipt"))
    }

    @Test fun exactFailedGenerationRemainsPartialAndCannotRestart() = runBlocking {
        start(1)
        val requested = request(0)
        assertEquals(ScanActionProgressResult.Ineligible, progress.fail(action.actionId, action.revision, root(0), UUID.randomUUID()))
        val failed = progress.fail(action.actionId, action.revision, root(0), requested.generationId) as ScanActionProgressResult.Recorded
        action = failed.action
        assertEquals(failed, progress.fail(action.actionId, action.revision, root(0), requested.generationId))
        assertEquals(ScanActionProgressResult.Ineligible, progress.request(action.actionId, action.revision, root(0)))
        assertEquals(false, (progress.barrier(action.actionId, action.revision) as ScanActionProgressResult.Barrier).completeScope)
        assertEquals(0L, count("scan_generation"))
    }

    @Test fun liveOrSuccessfullyCompletedTraversalCannotBeSkippedAsFailure() = runBlocking {
        start(1)
        val requested = request(0); complete(requested)
        assertEquals(ScanActionProgressResult.Ineligible, progress.fail(action.actionId, action.revision, root(0), requested.generationId))
        store.assetTransaction {
            execSQL("UPDATE scan_generation SET state='staging'")
            execSQL("UPDATE scan_admission_checkpoint SET phase='attempt_charged',terminalReason=NULL")
        }
        assertEquals(ScanActionProgressResult.Ineligible, progress.fail(action.actionId, action.revision, root(0), requested.generationId))
        assertEquals(ScanActionProgressResult.Waiting(action), progress.barrier(action.actionId, action.revision))
        store.assetTransaction { execSQL("UPDATE scan_admission_checkpoint SET phase='terminal',terminalReason='cancelled'") }
        val failed = progress.fail(action.actionId, action.revision, root(0), requested.generationId) as ScanActionProgressResult.Recorded
        assertEquals("failed", failed.member.phase)
        assertEquals(false, (progress.barrier(action.actionId, failed.action.revision) as ScanActionProgressResult.Barrier).completeScope)
    }

    @Test fun crossRootMismatchedAndSupersededReceiptsNeverAdvanceProgress() = runBlocking {
        start(2)
        val first = request(0); val second = request(1); val receipt = complete(first)
        for (invalid in listOf(receipt.copy(rootId = second.rootId), receipt.copy(generationId = second.generationId),
            receipt.copy(rootAvailabilityRevision = 2), receipt.copy(receiptRevision = 2), receipt.copy(receiptRevision = 0))) {
            assertEquals(ScanActionProgressResult.Ineligible, progress.acknowledge(action.actionId, action.revision, invalid))
            assertEquals(action, saved())
        }
        val newer = complete(first.copy(generationId = UUID.randomUUID()))
        assertEquals(2L, newer.receiptRevision)
        assertEquals(ScanActionProgressResult.Ineligible, progress.acknowledge(action.actionId, action.revision, receipt))
        assertEquals(ScanActionProgressResult.Ineligible, progress.acknowledge(action.actionId, action.revision, newer))
        assertEquals(action, saved())
    }

    @Test fun receiptNeedsCurrentTerminalCheckpointAndCompletedFrontier() = runBlocking {
        start(1)
        val requested = request(0); val receipt = complete(requested)
        val other = UUID.randomUUID()
        store.assetTransaction {
            execSQL("INSERT INTO scan_generation SELECT '$other',rootId,rootAvailabilityRevision,state,attempt,rootGrantUri,rootAndroidProfile,rootProviderAuthority,rootTreeDocumentId,cleanupRevision,cleanupCursor FROM scan_generation WHERE generationId='${requested.generationId}'")
        }
        for ((change, restore) in listOf(
            "UPDATE scan_frontier SET state='pending'" to "UPDATE scan_frontier SET state='complete'",
            "UPDATE scan_generation SET state='staging'" to "UPDATE scan_generation SET state='complete_staged'",
            "UPDATE scan_generation SET rootTreeDocumentId='another-tree'" to "UPDATE scan_generation SET rootTreeDocumentId='${requested.rootDocumentId}'",
            "UPDATE scan_admission_checkpoint SET terminalReason='cancelled'" to "UPDATE scan_admission_checkpoint SET terminalReason='completed_frontier'",
            "UPDATE scan_admission_checkpoint SET generationId='$other'" to "UPDATE scan_admission_checkpoint SET generationId='${requested.generationId}'",
        )) {
            store.assetTransaction { execSQL(change) }
            assertEquals(ScanActionProgressResult.Ineligible, progress.acknowledge(action.actionId, action.revision, receipt))
            assertEquals(action, saved())
            store.assetTransaction { execSQL(restore) }
        }
        acknowledge(receipt)
    }

    @Test fun registryAndStoreReplacementFenceBothIntentAndReceipt() = runBlocking {
        start(2)
        val requested = request(0); val receipt = complete(requested)
        store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=2 WHERE rootId='${root(1)}'") }
        assertEquals(ScanActionProgressResult.RegistryChanged, progress.request(action.actionId, action.revision, root(1)))
        assertEquals(ScanActionProgressResult.RegistryChanged, progress.acknowledge(action.actionId, action.revision, receipt))
        assertEquals(ScanActionProgressResult.RegistryChanged, progress.barrier(action.actionId, action.revision))
        assertEquals(action, saved())
        store.assetTransaction { execSQL("UPDATE store_meta SET generation='${UUID.randomUUID()}'") }
        assertEquals(ScanActionProgressResult.StoreChanged, progress.request(action.actionId, action.revision, root(1)))
        assertEquals(ScanActionProgressResult.StoreChanged, progress.acknowledge(action.actionId, action.revision, receipt))
    }

    @Test fun cancellationAfterWritesRollsBackIntentAndReceiptWithActionCas() = runBlocking {
        start(1)
        cancelBeforeCommit { it.request(action.actionId, action.revision, root(0)) }
        assertEquals(action, saved())
        val page = progress.page(action.actionId, action.revision, "captured") as ScanActionProgressResult.Page
        assertEquals(null, page.members.single().requestedGenerationId)
        val requested = request(0); val receipt = complete(requested)
        cancelBeforeCommit { it.acknowledge(action.actionId, action.revision, receipt) }
        assertEquals(action, saved())
        val pending = progress.page(action.actionId, action.revision, "requested") as ScanActionProgressResult.Page
        assertEquals(null, pending.members.single().receiptRevision)
        acknowledge(receipt)
        cancelBeforeCommit { it.barrier(action.actionId, action.revision) }
        assertEquals(action, saved())
    }

    @Test fun reopeningRetainsExactIntentWithoutCreatingProviderWorkAndStopFencesReplies() = runBlocking {
        start(1)
        val requested = request(0); val persisted = action
        store.close(); store = DurableStore.open(context, name)
        membership = ScanActionMembership.forStore(store); progress = ScanActionProgress.forStore(store)
        assertEquals(persisted, saved()); assertEquals(0L, count("scan_generation"))
        assertEquals(ScanActionProgressResult.Requested(action, requested), progress.request(action.actionId, action.revision, root(0)))
        val receipt = complete(requested)
        store.close(); store = DurableStore.open(context, name)
        membership = ScanActionMembership.forStore(store); progress = ScanActionProgress.forStore(store)
        assertEquals(persisted, saved())
        acknowledge(receipt)
        val stopped = (membership.stop(action.actionId, action.revision) as ScanActionMembershipResult.Found).action
        assertEquals(ScanActionProgressResult.Ineligible, progress.acknowledge(action.actionId, stopped.revision, receipt))
        assertEquals(1L, count("scan_publication_receipt")); assertEquals(1L, count("scan_action_root"))
    }

    @Test fun collectingMissingMalformedAndOverflowedActionsCannotProgress() = runBlocking {
        membership = ScanActionMembership.forStore(store); progress = ScanActionProgress.forStore(store)
        action = (membership.begin(UUID.randomUUID()) as ScanActionMembershipResult.Found).action
        assertEquals(ScanActionProgressResult.Ineligible, progress.barrier(action.actionId, action.revision))
        assertEquals(ScanActionProgressResult.Missing, progress.barrier(UUID.randomUUID(), 1))
        action = (membership.captureNext(action.actionId, action.revision) as ScanActionMembershipResult.Found).action
        assertEquals(ScanActionProgressResult.Ineligible, progress.page(action.actionId, action.revision, "unknown"))
        assertEquals(ScanActionProgressResult.Ineligible, progress.page(action.actionId, action.revision, "captured", " "))
        store.assetTransaction { execSQL("UPDATE scan_action SET actionRevision=${Long.MAX_VALUE}") }
        assertEquals(ScanActionProgressResult.Ineligible, progress.barrier(action.actionId, Long.MAX_VALUE))
    }

    @Test fun malformedSavedMembersCannotBecomeReadyOrProduceANewIntent() = runBlocking {
        start(1)
        store.assetTransaction { execSQL("UPDATE scan_action_root SET phase='unknown'") }
        assertEquals(ScanActionProgressResult.Ineligible, progress.barrier(action.actionId, action.revision))
        store.assetTransaction { execSQL("UPDATE scan_action_root SET phase='requested',requestedGenerationId='invalid-uuid'") }
        assertEquals(ScanActionProgressResult.Ineligible, progress.page(action.actionId, action.revision, "requested"))
        assertEquals(ScanActionProgressResult.Ineligible, progress.request(action.actionId, action.revision, root(0)))
        assertEquals(action, saved())
    }

    @Test fun ignoredIntentMemberWriteCannotReturnRequested() = runBlocking {
        start(1)
        ignoreUpdate("scan_action_root")
        assertEquals(ScanActionProgressResult.Ineligible, progress.request(action.actionId, action.revision, root(0)))
        assertEquals(action, saved())
        assertEquals(null, (progress.inspect(action.actionId, action.revision, root(0)) as ScanActionProgressResult.Recorded).member.requestedGenerationId)
    }

    @Test fun ignoredIntentActionWriteRollsBackMember() = runBlocking {
        start(1)
        ignoreUpdate("scan_action")
        assertEquals(ScanActionProgressResult.Ineligible, progress.request(action.actionId, action.revision, root(0)))
        assertEquals(action, saved())
        assertEquals("captured", (progress.inspect(action.actionId, action.revision, root(0)) as ScanActionProgressResult.Recorded).member.phase)
    }

    @Test fun ignoredAcknowledgmentCannotReturnCompleted() = runBlocking {
        start(1)
        val receipt = complete(request(0))
        ignoreUpdate("scan_action_root")
        assertEquals(ScanActionProgressResult.Ineligible, progress.acknowledge(action.actionId, action.revision, receipt))
        assertEquals(action, saved())
        assertEquals(1L, count("scan_publication_receipt"))
        assertEquals("requested", (progress.inspect(action.actionId, action.revision, root(0)) as ScanActionProgressResult.Recorded).member.phase)
    }

    @Test fun ignoredBarrierCannotReturnReady() = runBlocking {
        start(0)
        ignoreUpdate("scan_action")
        assertEquals(ScanActionProgressResult.Ineligible, progress.barrier(action.actionId, action.revision))
        assertEquals(action, saved())
    }

    @Test fun abortedAlteredAndLateMemberWritesRollBackIntentAndParent() = runBlocking {
        start(1)
        val captured = progress.inspect(action.actionId, action.revision, root(0))
        for (fault in listOf(
            "BEFORE UPDATE ON scan_action_root BEGIN SELECT RAISE(ABORT,'injected'); END",
            "BEFORE UPDATE ON scan_action BEGIN SELECT RAISE(ABORT,'injected'); END",
            "AFTER UPDATE ON scan_action_root BEGIN UPDATE scan_action_root SET availabilityRevision=1.5; END",
            "AFTER UPDATE ON scan_action_root BEGIN UPDATE scan_action SET actionRevision=999; END",
            "AFTER UPDATE ON scan_action BEGIN UPDATE scan_action_root SET phase='captured',requestedGenerationId=NULL; END",
            "AFTER UPDATE ON scan_action BEGIN UPDATE scan_action SET activeSlot=NULL; END",
        )) {
            store.assetTransaction { execSQL("CREATE TRIGGER progress_fault $fault") }
            assertEquals(fault, ScanActionProgressResult.Ineligible, progress.request(action.actionId, action.revision, root(0)))
            store.assetTransaction { execSQL("DROP TRIGGER progress_fault") }
            assertEquals(action, saved()); assertEquals(captured, progress.inspect(action.actionId, action.revision, root(0)))
        }
        assertEquals(root(0), request(0).rootId)
    }

    @Test fun ignoredUnavailableAndPartialBarrierPreserveEarlierPhases() = runBlocking {
        start(1, unavailable = true)
        ignoreUpdate("scan_action_root")
        assertEquals(ScanActionProgressResult.Ineligible, progress.request(action.actionId, action.revision, root(0)))
        assertEquals(action, saved())
        store.assetTransaction { execSQL("DROP TRIGGER ignored_progress_write") }
        val unavailable = progress.request(action.actionId, action.revision, root(0)) as ScanActionProgressResult.Recorded
        assertEquals("unavailable", unavailable.member.phase)
        action = unavailable.action
        ignoreUpdate("scan_action")
        assertEquals(ScanActionProgressResult.Ineligible, progress.barrier(action.actionId, action.revision))
        assertEquals(action, saved())
    }

    @Test fun ignoredFailureDoesNotSkipRequestedIntent() = runBlocking {
        start(1)
        val request = request(0)
        ignoreUpdate("scan_action_root")
        assertEquals(ScanActionProgressResult.Ineligible, progress.fail(action.actionId, action.revision, root(0), request.generationId))
        assertEquals(action, saved())
        assertEquals(ScanActionProgressResult.Waiting(action), progress.barrier(action.actionId, action.revision))
    }

    @Test fun parentTriggerCannotChangePreviouslyValidatedReceiptOrRoot() = runBlocking {
        start(1)
        val receipt = complete(request(0))
        for ((fault, expected) in listOf(
            "UPDATE scan_publication_receipt SET receiptRevision=2" to ScanActionProgressResult.Ineligible,
            "UPDATE library_root SET availabilityRevision=2" to ScanActionProgressResult.RegistryChanged,
            "UPDATE store_meta SET generation='${UUID.randomUUID()}'" to ScanActionProgressResult.StoreChanged,
        )) {
            store.assetTransaction { execSQL("CREATE TRIGGER progress_fault AFTER UPDATE ON scan_action BEGIN $fault; END") }
            assertEquals(expected, progress.acknowledge(action.actionId, action.revision, receipt))
            store.assetTransaction { execSQL("DROP TRIGGER progress_fault") }
            assertEquals(action, saved()); assertEquals(receipt, store.scanPublicationReceipts().receipt(root(0)))
            assertEquals("requested", (progress.inspect(action.actionId, action.revision, root(0)) as ScanActionProgressResult.Recorded).member.phase)
        }
        acknowledge(receipt)
    }

    @Test fun malformedMemberStorageIsExplicitlyIneligibleAndCannotCoerceIntoIntent() = runBlocking {
        start(1)
        for (fault in listOf("availabilityRevision=1.5", "availability=CAST('available' AS BLOB)",
            "availability=char(0)", "availability=printf('%.*c',100000,'x')", "requestedGenerationId=zeroblob(100000)", "receiptRevision=1.5")) {
            store.assetTransaction { execSQL("UPDATE scan_action_root SET $fault") }
            assertEquals(fault, ScanActionProgressResult.Ineligible, progress.request(action.actionId, action.revision, root(0)))
            assertEquals(fault, ScanActionProgressResult.Ineligible, progress.inspect(action.actionId, action.revision, root(0)))
            assertEquals(fault, ScanActionProgressResult.Ineligible, progress.page(action.actionId, action.revision, "captured"))
            assertEquals(action, saved())
            store.assetTransaction { execSQL("UPDATE scan_action_root SET availabilityRevision=1,availability='available',requestedGenerationId=NULL,receiptRevision=NULL") }
        }
        assertEquals(ScanActionProgressResult.Missing, progress.inspect(action.actionId, action.revision, "absent"))
        assertEquals(root(0), request(0).rootId)
    }

    @Test fun barrierParentTriggerCannotReopenAnEarlierMember() = runBlocking {
        start(1)
        acknowledge(complete(request(0)))
        val member = progress.inspect(action.actionId, action.revision, root(0))
        store.assetTransaction {
            execSQL("CREATE TRIGGER barrier_fault AFTER UPDATE ON scan_action BEGIN " +
                "UPDATE scan_action_root SET phase='requested',receiptRevision=NULL; END")
        }
        assertEquals(ScanActionProgressResult.Ineligible, progress.barrier(action.actionId, action.revision))
        store.assetTransaction { execSQL("DROP TRIGGER barrier_fault") }
        assertEquals(action, saved()); assertEquals(member, progress.inspect(action.actionId, action.revision, root(0)))
        assertTrue((progress.barrier(action.actionId, action.revision) as ScanActionProgressResult.Barrier).completeScope)
    }

    @Test fun retainedInspectDoesNotPromoteOrDiscardStaleReceiptHistory() = runBlocking {
        start(1)
        val receipt = complete(request(0)); acknowledge(receipt)
        val retained = progress.inspect(action.actionId, action.revision, root(0))
        store.assetTransaction { execSQL("UPDATE scan_admission_checkpoint SET terminalReason='cancelled'") }
        assertEquals(retained, progress.inspect(action.actionId, action.revision, root(0)))
        assertEquals(ScanActionProgressResult.Ineligible, progress.acknowledge(action.actionId, action.revision, receipt))
        assertEquals(action, saved())
    }

    private suspend fun ignoreUpdate(table: String) = store.assetTransaction {
        execSQL("CREATE TRIGGER ignored_progress_write BEFORE UPDATE ON $table BEGIN SELECT RAISE(IGNORE); END")
    }

    private suspend fun cancelBeforeCommit(block: suspend (ScanActionProgress) -> ScanActionProgressResult) {
        val job = Job()
        val cancellable = ScanActionProgress.forStoreWithCheckpoint(store) { job.cancel() }
        var result: ScanActionProgressResult? = null
        try { withContext(job) { result = block(cancellable) } } catch (_: CancellationException) { }
        assertEquals(ScanActionProgressResult.Cancelled, result)
    }

    private suspend fun request(index: Int): ScanGenerationRequest {
        val result = progress.request(action.actionId, action.revision, root(index)) as ScanActionProgressResult.Requested
        action = result.action; return result.request
    }
    private suspend fun acknowledge(receipt: ScanPublicationReceipt) {
        action = (progress.acknowledge(action.actionId, action.revision, receipt) as ScanActionProgressResult.Recorded).action
    }
    private suspend fun saved() = (membership.read(action.actionId) as ScanActionMembershipResult.Found).action
    private fun root(index: Int) = "root-${index.toString().padStart(5, '0')}"
    private suspend fun count(table: String) = store.assetTransaction {
        usePrepared("SELECT COUNT(*) FROM $table") { check(it.step()); it.getLong(0) }
    }
    private suspend fun start(count: Int, unavailable: Boolean = false) {
        store.assetTransaction {
            repeat(count) { index ->
                val id = root(index); val state = if (unavailable) "unavailable" else "available"
                val tree = if (unavailable) "NULL" else "'$id'"
                execSQL("INSERT INTO library_root VALUES ('$id',NULL,'content://fixture/tree/$id','$state',1,'personal','fixture',$tree)")
            }
        }
        membership = ScanActionMembership.forStore(store); progress = ScanActionProgress.forStore(store)
        action = (membership.begin(UUID.randomUUID()) as ScanActionMembershipResult.Found).action
        do { action = (membership.captureNext(action.actionId, action.revision) as ScanActionMembershipResult.Found).action } while (action.phase == "collecting")
    }
    private suspend fun complete(request: ScanGenerationRequest): ScanPublicationReceipt {
        val id = request.rootId; val generation = request.generationId
        store.assetTransaction {
            execSQL("INSERT INTO scan_generation VALUES ('$generation','$id',1,'complete_staged',1,'content://fixture/tree/$id','personal','fixture','$id',0,NULL)")
            execSQL("INSERT INTO scan_frontier VALUES ('$generation','$id',NULL,0,'complete',NULL)")
            execSQL("INSERT OR REPLACE INTO scan_admission_checkpoint VALUES ('$id','$generation',1,1,1,0,'terminal','completed_frontier')")
        }
        val receipts = store.scanPublicationReceipts()
        val admitted = receipts.admit(generation, receipts.receipt(id)?.generationId) as ScanPublicationAdmissionResult.Admitted
        return admitted.receipt
    }
}
