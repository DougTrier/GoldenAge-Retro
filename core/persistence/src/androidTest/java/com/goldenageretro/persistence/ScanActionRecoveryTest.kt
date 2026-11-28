/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.database.MatrixCursor
import android.net.Uri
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
class ScanActionRecoveryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var membership: ScanActionMembership
    private lateinit var progress: ScanActionProgress
    private lateinit var action: ScanActionSnapshot
    private lateinit var request: ScanGenerationRequest
    private var queries = 0

    @Before fun setup() = runBlocking {
        name = "persistence-test-action-recovery-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
        openOwners()
    }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun actualCompletionInterruptedBeforeReceiptRecoversWithoutAnotherProviderQuery() = runBlocking {
        createAction()
        driveToCompletion(interruptBeforeReceipt = true)
        assertEquals(1, queries); assertEquals(0L, count("scan_publication_receipt"))
        reopen()
        assertEquals(ScanActionMembershipResult.Found(action), membership.active())
        assertEquals(0L, count("scan_publication_receipt"))
        val before = action
        val recovered = recover()
        assertEquals(1, queries); assertEquals(1L, count("scan_generation"))
        assertEquals("completed", recovered.member.phase); assertEquals(1L, recovered.member.receiptRevision)
        assertEquals(before.revision + 1, action.revision)
        assertEquals(ScanActionProgressResult.Changed(action), progress.recoverCompleted(action.actionId, before.revision, "root"))
        assertEquals(recovered, progress.recoverCompleted(action.actionId, action.revision, "root"))
        assertEquals(0L, count("content_set"))
    }

    @Test fun actualReceiptWithoutAcknowledgmentIsRetainedAcrossReopenAndExactRetry() = runBlocking {
        createAction(); driveToCompletion(interruptBeforeReceipt = false)
        val receipt = store.scanPublicationReceipts().receipt("root")
        assertEquals(1L, receipt?.receiptRevision)
        reopen()
        assertEquals(ScanActionMembershipResult.Found(action), membership.active())
        assertEquals(action, saved()); assertEquals(receipt, store.scanPublicationReceipts().receipt("root"))
        val recovered = recover()
        assertEquals(receipt?.receiptRevision, recovered.member.receiptRevision)
        assertEquals(receipt, store.scanPublicationReceipts().receipt("root")); assertEquals(1, queries)
        val barrier = progress.barrier(action.actionId, action.revision) as ScanActionProgressResult.Barrier
        action = barrier.action
        assertEquals(ScanActionProgressResult.Recorded(action, recovered.member), progress.recoverCompleted(action.actionId, action.revision, "root"))
    }

    @Test fun cancellationAfterReceiptInsertRollsBackReceiptAndAcknowledgmentTogether() = runBlocking {
        createAction(); seedComplete(request.generationId)
        val before = action; val job = Job()
        val cancellable = ScanActionProgress.forStoreWithRecoveryCheckpoint(store) { job.cancel() }
        var result: ScanActionProgressResult? = null
        try { withContext(job) { result = cancellable.recoverCompleted(action.actionId, action.revision, "root") } }
        catch (_: CancellationException) { }
        assertEquals(ScanActionProgressResult.Cancelled, result)
        assertEquals(0L, count("scan_publication_receipt")); assertEquals(before, saved())
        val page = progress.page(action.actionId, action.revision, "requested") as ScanActionProgressResult.Page
        assertEquals(null, page.members.single().receiptRevision)
        reopen(); recover()
        assertEquals(1L, count("scan_publication_receipt")); assertEquals(0, queries)
    }

    @Test fun writeBoundaryExceptionAlsoRollsBackNewReceiptWithoutAcknowledging() = runBlocking {
        createAction(); seedComplete(request.generationId)
        val failing = ScanActionProgress.forStoreWithRecoveryCheckpoint(store) { error("injected interruption after receipt") }
        var failed = false
        try { failing.recoverCompleted(action.actionId, action.revision, "root") } catch (_: IllegalStateException) { failed = true }
        assertTrue(failed); assertEquals(0L, count("scan_publication_receipt")); assertEquals(action, saved())
        recover(); assertEquals(1L, count("scan_publication_receipt"))
    }

    @Test fun absentAndNonterminalGenerationsStayWaitingWithoutStartingAnything() = runBlocking {
        createAction()
        assertEquals(ScanActionProgressResult.Waiting(action), progress.recoverCompleted(action.actionId, action.revision, "root"))
        assertEquals(0L, count("scan_generation"))
        assertEquals(ScanScheduleStartResult.Started, ScanStartCoordinator.open(store).start(request))
        assertEquals(ScanActionProgressResult.Waiting(action), progress.recoverCompleted(action.actionId, action.revision, "root"))
        for (state in listOf("staging", "cleaning")) {
            store.assetTransaction {
                execSQL("UPDATE scan_generation SET state='$state'")
                execSQL("UPDATE scan_admission_checkpoint SET phase='attempt_charged'")
            }
            assertEquals(ScanActionProgressResult.Waiting(action), progress.recoverCompleted(action.actionId, action.revision, "root"))
        }
        store.assetTransaction { execSQL("UPDATE scan_admission_checkpoint SET phase='terminal',terminalReason='exhausted'") }
        assertEquals(ScanActionProgressResult.Ineligible, progress.recoverCompleted(action.actionId, action.revision, "root"))
        assertEquals(0L, count("scan_publication_receipt")); assertEquals(0, queries); assertEquals(action, saved())
        assertTrue(progress.fail(action.actionId, action.revision, "root", request.generationId) is ScanActionProgressResult.Recorded)
    }

    @Test fun newerCheckpointAndReceiptCannotBeAdoptedIntoAnOlderIntent() = runBlocking {
        createAction(); seedComplete(request.generationId)
        val newer = UUID.randomUUID(); seedComplete(newer)
        val receipts = store.scanPublicationReceipts()
        val admitted = receipts.admit(newer, null) as ScanPublicationAdmissionResult.Admitted
        assertEquals(ScanActionProgressResult.Ineligible, progress.recoverCompleted(action.actionId, action.revision, "root"))
        assertEquals(admitted.receipt, receipts.receipt("root")); assertEquals(action, saved())
        assertEquals(2L, count("scan_generation"))
    }

    @Test fun incompleteFrontierMismatchedRootIdentityAndFailedCheckpointRefuse() = runBlocking {
        createAction(); seedComplete(request.generationId)
        for ((change, restore) in listOf(
            "UPDATE scan_frontier SET state='leased'" to "UPDATE scan_frontier SET state='complete'",
            "UPDATE scan_generation SET rootTreeDocumentId='changed'" to "UPDATE scan_generation SET rootTreeDocumentId='tree-document'",
            "UPDATE scan_generation SET rootAvailabilityRevision=2" to "UPDATE scan_generation SET rootAvailabilityRevision=1",
            "UPDATE scan_admission_checkpoint SET terminalReason='cancelled'" to "UPDATE scan_admission_checkpoint SET terminalReason='completed_frontier'",
        )) {
            store.assetTransaction { execSQL(change) }
            assertEquals(ScanActionProgressResult.Ineligible, progress.recoverCompleted(action.actionId, action.revision, "root"))
            assertEquals(0L, count("scan_publication_receipt")); assertEquals(action, saved())
            store.assetTransaction { execSQL(restore) }
        }
        assertEquals("completed", recover().member.phase)
    }

    @Test fun registryAndStoreReplacementPreventRecoveryWhileActiveLookupIsObservational() = runBlocking {
        createAction(); seedComplete(request.generationId)
        store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=2") }
        assertEquals(ScanActionMembershipResult.Found(action), membership.active())
        assertEquals(ScanActionProgressResult.RegistryChanged, progress.recoverCompleted(action.actionId, action.revision, "root"))
        assertEquals(0L, count("scan_publication_receipt"))
        store.assetTransaction { execSQL("UPDATE store_meta SET generation='${UUID.randomUUID()}'") }
        assertEquals(ScanActionMembershipResult.StoreChanged, membership.active())
        assertEquals(ScanActionProgressResult.StoreChanged, progress.recoverCompleted(action.actionId, action.revision, "root"))
        assertEquals(0L, count("scan_publication_receipt"))
    }

    @Test fun exhaustedOrMalformedPriorReceiptRefusesButValidPriorAdvancesAtomically() = runBlocking {
        seedRoot()
        val old = UUID.randomUUID(); seedComplete(old)
        store.scanPublicationReceipts().admit(old, null)
        captureAndRequest(); seedComplete(request.generationId)
        for (revision in listOf(Long.MAX_VALUE, 0L, -1L)) {
            store.assetTransaction { execSQL("UPDATE scan_publication_receipt SET receiptRevision=$revision") }
            assertEquals(ScanActionProgressResult.Ineligible, progress.recoverCompleted(action.actionId, action.revision, "root"))
            assertEquals(ScanPublicationReceipt("root", old, 1, revision), store.scanPublicationReceipts().receipt("root"))
            assertEquals(action, saved())
        }
        store.assetTransaction { execSQL("UPDATE scan_publication_receipt SET receiptRevision=1") }
        val recovered = recover()
        assertEquals(2L, recovered.member.receiptRevision)
        assertEquals(request.generationId, store.scanPublicationReceipts().receipt("root")?.generationId)
    }

    @Test fun acknowledgedReceiptLossIsNotSilentlyRepairedAndStopPreservesRows() = runBlocking {
        createAction(); seedComplete(request.generationId); recover()
        store.assetTransaction { execSQL("DELETE FROM scan_publication_receipt") }
        assertEquals(ScanActionProgressResult.Ineligible, progress.recoverCompleted(action.actionId, action.revision, "root"))
        assertEquals(0L, count("scan_publication_receipt")); assertEquals(action, saved())
        action = (membership.stop(action.actionId, action.revision) as ScanActionMembershipResult.Found).action
        assertEquals(ScanActionMembershipResult.Missing, membership.active())
        assertEquals(ScanActionProgressResult.Ineligible, progress.recoverCompleted(action.actionId, action.revision, "root"))
        assertEquals(1L, count("scan_action_root"))
    }

    @Test fun missingOrMalformedActiveSlotDoesNotCreateOrResumeAnAction() = runBlocking {
        assertEquals(ScanActionMembershipResult.Missing, membership.active()); assertEquals(0L, count("scan_action"))
        store.assetTransaction { execSQL("INSERT INTO scan_action VALUES ('bad',0,'collecting',NULL,1,1)") }
        assertEquals(ScanActionMembershipResult.Ineligible, membership.active())
        assertEquals(1L, count("scan_action")); assertEquals(0L, count("scan_generation"))
    }

    private suspend fun recover(): ScanActionProgressResult.Recorded {
        val result = progress.recoverCompleted(action.actionId, action.revision, "root") as ScanActionProgressResult.Recorded
        action = result.action; return result
    }
    private suspend fun saved() = (membership.read(action.actionId) as ScanActionMembershipResult.Found).action
    private suspend fun openOwners() { membership = ScanActionMembership.forStore(store); progress = ScanActionProgress.forStore(store) }
    @Test fun ignoredRecoveredMemberRollsBackNewReceipt() = runBlocking {
        createAction(); driveToCompletion(interruptBeforeReceipt = true)
        store.assetTransaction {
            execSQL("CREATE TRIGGER ignored_recovery_member BEFORE UPDATE ON scan_action_root BEGIN SELECT RAISE(IGNORE); END")
        }
        assertEquals(ScanActionProgressResult.Ineligible, progress.recoverCompleted(action.actionId, action.revision, "root"))
        assertEquals(action, saved())
        assertEquals(0L, count("scan_publication_receipt"))
        assertEquals(1, queries)
    }

    @Test fun rejectedRecoveryParentPreservesExistingReceiptOrRollsBackNewReceipt() = runBlocking {
        createAction(); driveToCompletion(interruptBeforeReceipt = true)
        for (existing in listOf(false, true)) {
            if (existing) assertTrue(store.scanPublicationReceipts().admit(request.generationId, null) is ScanPublicationAdmissionResult.Admitted)
            val prior = store.scanPublicationReceipts().receipt("root")
            for (fault in listOf(
                "BEFORE UPDATE ON scan_action BEGIN SELECT RAISE(IGNORE); END",
                "BEFORE UPDATE ON scan_action BEGIN SELECT RAISE(ABORT,'injected'); END",
                "AFTER UPDATE ON scan_action BEGIN UPDATE scan_action_root SET receiptRevision=999; END",
                "AFTER UPDATE ON scan_action BEGIN UPDATE scan_publication_receipt SET receiptRevision=999; END",
            )) {
                store.assetTransaction { execSQL("CREATE TRIGGER recovery_fault $fault") }
                assertEquals(ScanActionProgressResult.Ineligible, progress.recoverCompleted(action.actionId, action.revision, "root"))
                store.assetTransaction { execSQL("DROP TRIGGER recovery_fault") }
                assertEquals(action, saved()); assertEquals(prior, store.scanPublicationReceipts().receipt("root"))
                assertEquals("requested", (progress.inspect(action.actionId, action.revision, "root") as ScanActionProgressResult.Recorded).member.phase)
                assertEquals(1, queries)
            }
        }
        assertEquals("completed", recover().member.phase)
    }

    private suspend fun reopen() { store.close(); store = DurableStore.open(context, name); openOwners() }
    private suspend fun createAction() { seedRoot(); captureAndRequest() }
    private suspend fun seedRoot() = store.assetTransaction {
        execSQL("INSERT INTO library_root VALUES ('root',NULL,'content://fixture/tree/tree-document','available',1,'personal','fixture','tree-document')")
    }
    private suspend fun captureAndRequest() {
        action = (membership.begin(UUID.randomUUID()) as ScanActionMembershipResult.Found).action
        action = (membership.captureNext(action.actionId, action.revision) as ScanActionMembershipResult.Found).action
        val result = progress.request(action.actionId, action.revision, "root") as ScanActionProgressResult.Requested
        request = result.request; action = result.action
    }
    private suspend fun seedComplete(generation: UUID) = store.assetTransaction {
        val sequence=ScanAdmissionSequence.next(this)
        execSQL("INSERT INTO scan_generation VALUES ('$generation','root',1,'complete_staged',1,'content://fixture/tree/tree-document','personal','fixture','tree-document',0,NULL)")
        execSQL("INSERT INTO scan_frontier VALUES ('$generation','tree-document',NULL,0,'complete',NULL)")
        execSQL("INSERT OR REPLACE INTO scan_admission_checkpoint VALUES ('root','$generation',$sequence,1,1,0,'terminal','completed_frontier')")
    }
    private suspend fun count(table: String) = store.assetTransaction {
        usePrepared("SELECT COUNT(*) FROM $table") { check(it.step()); it.getLong(0) }
    }
    private suspend fun driveToCompletion(interruptBeforeReceipt: Boolean) {
        assertEquals(ScanScheduleStartResult.Started, ScanStartCoordinator.open(store).start(request))
        val grants = object : PersistedSafGrants {
            override fun hasPersistedRead(uri: Uri) = true
            override fun takePersistedRead(uri: Uri, activityResultFlags: Int) = true
        }
        val coordinator = ScanEntryCoordinator.open(store, grants, SafChildReader { _, _, _ ->
            queries++; MatrixCursor(SafChildReader.projection())
        }) { if (interruptBeforeReceipt) throw CancellationException("injected cut after root completion") }
        val directory = coordinator.dispatchNext() as ScanEntryDispatchResult.Directory
        assertEquals(ScanDirectoryAdapterResult.DirectoryComplete, directory.result)
        var interrupted = false
        try { assertTrue(coordinator.dispatch(checkNotNull(directory.continuation)) is ScanEntryDispatchResult.CompletedRoot) }
        catch (_: CancellationException) { interrupted = true }
        assertEquals(interruptBeforeReceipt, interrupted)
    }
}
