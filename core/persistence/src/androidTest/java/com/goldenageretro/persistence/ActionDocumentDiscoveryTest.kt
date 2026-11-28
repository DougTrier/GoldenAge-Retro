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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ActionDocumentDiscoveryTest {
    @Test fun omittedCapturedPeerCannotAuthorizeDescriptorNegativeCoverage() = runBlocking {
        fixture(2,setOf(0,1)) { store,action,receipts ->
            store.assetTransaction { execSQL("DELETE FROM scan_action_root WHERE rootId='${receipts[1].rootId}'") }
            assertEquals(ActionDocumentDiscoveryResult.Ineligible,ActionDocumentDiscovery.forStore(store).begin(action,receipts[0],DOCUMENT))
        }
    }

    @Test fun actualCapturedMembershipHasNoTotalPageCapAndCandidateMayBeLast() = runBlocking {
        for (count in listOf(128, 129, 257)) fixture(count, setOf(count - 1)) { store, action, receipts ->
            val visited = mutableListOf<String>()
            val owner = ActionDocumentDiscovery.forTesting(store, rootCheckpoint = { visited += it })
            var result = owner.begin(action, receipts.last(), DOCUMENT)
            var pages = 1
            while (result is ActionDocumentDiscoveryResult.More) {
                assertEquals(pages * 128, visited.size)
                result = owner.next(result.token); pages++
            }
            val found = result as ActionDocumentDiscoveryResult.Found
            assertEquals(listOf(receipts.last()), found.value.entries.map { it.receipt })
            assertEquals(receipts.map { it.rootId }, visited)
            assertEquals((count + 127) / 128, pages)
            assertEquals(ActionDocumentDiscoveryResult.Closed, owner.next(UUID.randomUUID()))
        }
    }

    @Test fun sixteenPeersAcrossPagesAreCompleteButSeventeenthRefuses() = runBlocking {
        for (matches in listOf(17, 18)) fixture(257, (0 until matches - 1).toSet() + 256) { store, action, receipts ->
            val owner = ActionDocumentDiscovery.forStore(store)
            var result = owner.begin(action, receipts.last(), DOCUMENT)
            while (result is ActionDocumentDiscoveryResult.More) result = owner.next(result.token)
            if (matches == 17) assertEquals(17, (result as ActionDocumentDiscoveryResult.Found).value.entries.size)
            else assertEquals(ActionDocumentDiscoveryResult.CapacityRefused, result)
        }
    }

    @Test fun opaqueForeignRandomReplayAndSecondBeginCannotSkipRoots() = runBlocking {
        fixture(257, setOf(256)) { store, action, receipts ->
            val owner = ActionDocumentDiscovery.forStore(store)
            val foreign = ActionDocumentDiscovery.forStore(store)
            val first = owner.begin(action, receipts.last(), DOCUMENT) as ActionDocumentDiscoveryResult.More
            val other = foreign.begin(action, receipts.last(), DOCUMENT) as ActionDocumentDiscoveryResult.More
            assertEquals(ActionDocumentDiscoveryResult.Changed, owner.next(other.token))
            assertEquals(ActionDocumentDiscoveryResult.Changed, owner.next(UUID.randomUUID()))
            assertEquals(ActionDocumentDiscoveryResult.Closed, owner.begin(action, receipts.last(), DOCUMENT))
            val second = owner.next(first.token) as ActionDocumentDiscoveryResult.More
            assertEquals(ActionDocumentDiscoveryResult.Changed, owner.next(first.token))
            assertTrue(owner.next(second.token) is ActionDocumentDiscoveryResult.Found)
            foreign.close()
            assertEquals(ActionDocumentDiscoveryResult.Closed, foreign.next(other.token))
        }
    }

    @Test fun differentKnownNamespaceIsExcludedButUnknownNamespaceRefuses() = runBlocking {
        for (profile in listOf("other-profile", "profile", "")) fixture(2, setOf(0, 1), profile) { store, action, receipts ->
            val result = ActionDocumentDiscovery.forStore(store).begin(action, receipts[0], DOCUMENT)
            if (profile.isEmpty()) assertEquals(ActionDocumentDiscoveryResult.Ineligible, result)
            else assertEquals(1, (result as ActionDocumentDiscoveryResult.Found).value.entries.size)
        }
    }

    @Test fun completeAbsenceIsNonMatchButOrphanJournalCannotDisappear() = runBlocking {
        fixture(2, setOf(0, 1)) { store, action, receipts ->
            store.assetTransaction { execSQL("DELETE FROM scan_observation WHERE generationId='${receipts[1].generationId}'") }
            assertEquals(ActionDocumentDiscoveryResult.Changed,
                ActionDocumentDiscovery.forStore(store).begin(action, receipts[0], DOCUMENT))
        }
    }

    @Test fun missingWrongDigestGrammarOrMalformedObservationNeverBecomesMatch() = runBlocking {
        for (mutation in listOf(
            "DELETE FROM scan_descriptor_observation WHERE generationId='%s'",
            "UPDATE scan_descriptor_observation SET evidenceDigest='bad' WHERE generationId='%s'",
            "UPDATE scan_descriptor_observation SET grammar='M3u' WHERE generationId='%s'",
            "UPDATE scan_observation SET displayName='fixture.unknown' WHERE generationId='%s'",
            "UPDATE scan_observation SET lastModifiedMillis=-1 WHERE generationId='%s'",
        )) fixture(2, setOf(0, 1)) { store, action, receipts ->
            store.assetTransaction { execSQL(mutation.format(receipts[1].generationId)) }
            assertEquals(ActionDocumentDiscoveryResult.Changed,
                ActionDocumentDiscovery.forStore(store).begin(action, receipts[0], DOCUMENT))
        }
    }

    @Test fun everyRootIsFencedEvenWithoutDocumentOrWithDifferentNamespace() = runBlocking {
        for (different in listOf(false, true)) fixture(2, setOf(0), if (different) "other" else null) { store, action, receipts ->
            store.assetTransaction { execSQL("UPDATE scan_admission_checkpoint SET terminalReason='cancelled' WHERE rootId='${receipts[1].rootId}'") }
            assertEquals(ActionDocumentDiscoveryResult.Changed,
                ActionDocumentDiscovery.forStore(store).begin(action, receipts[0], DOCUMENT))
        }
    }

    @Test fun newAcceptedScanForAnAlreadyVisitedRootInvalidatesContinuation() = runBlocking {
        fixture(129, setOf(128)) { store, action, receipts ->
            val owner = ActionDocumentDiscovery.forStore(store)
            val more = owner.begin(action, receipts.last(), DOCUMENT) as ActionDocumentDiscoveryResult.More
            val root = receipts.first().rootId; val next = UUID.randomUUID()
            assertEquals(ScanStageBeginResult.Staged, store.scans().begin(ScanGenerationRequest(next, root, 1, root, 1)))
            assertTrue(store.scanAdmissions().request(next) is ScanAdmissionRequestResult.Queued)
            assertEquals(ActionDocumentDiscoveryResult.Changed, owner.next(more.token))
        }
    }

    @Test fun exactActionRegistryStoreAndAllocatorChangesInvalidateContinuation() = runBlocking {
        val cases = listOf(
            "UPDATE scan_action SET actionRevision=actionRevision+1" to ActionDocumentDiscoveryResult.Changed,
            "UPDATE library_root SET grantUri='content://changed' WHERE rootId='root-00000'" to ActionDocumentDiscoveryResult.RegistryChanged,
            "UPDATE store_meta SET generation='${UUID.randomUUID()}'" to ActionDocumentDiscoveryResult.StoreChanged,
            "UPDATE scan_admission_meta SET nextSequence=nextSequence+1" to ActionDocumentDiscoveryResult.Changed,
        )
        for ((sql, expected) in cases) fixture(129, setOf(128)) { store, action, receipts ->
            val owner = ActionDocumentDiscovery.forStore(store)
            val more = owner.begin(action, receipts.last(), DOCUMENT) as ActionDocumentDiscoveryResult.More
            store.assetTransaction { execSQL(sql) }
            assertEquals(expected, owner.next(more.token))
        }
    }

    @Test fun missingBackwardInvalidAndExhaustedAllocatorAreReadOnly() = runBlocking {
        for (value in listOf(null, "0", "1", "'bad'", Long.MAX_VALUE.toString())) fixture(1, setOf(0)) { store, action, receipts ->
            store.assetTransaction {
                if (value == null) execSQL("DELETE FROM scan_admission_meta")
                else execSQL("UPDATE scan_admission_meta SET nextSequence=$value")
                for (operation in listOf("INSERT", "UPDATE", "DELETE"))
                    execSQL("CREATE TRIGGER no_${operation}_allocator BEFORE $operation ON scan_admission_meta BEGIN SELECT RAISE(ABORT,'read only'); END")
            }
            val result = ActionDocumentDiscovery.forStore(store).begin(action, receipts[0], DOCUMENT)
            if (value == Long.MAX_VALUE.toString()) assertTrue(result is ActionDocumentDiscoveryResult.Found)
            else assertEquals(ActionDocumentDiscoveryResult.Ineligible, result)
        }
    }

    @Test fun busyCloseAndSuspendedCancellationNeverReturnCoverage() = runBlocking {
        fixture(1, setOf(0)) { store, action, receipts ->
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val owner = ActionDocumentDiscovery.forTesting(store, beforePage = { entered.complete(Unit); release.await() })
            val pending = async { owner.begin(action, receipts[0], DOCUMENT) }
            entered.await()
            assertEquals(ActionDocumentDiscoveryResult.Busy, owner.next(UUID.randomUUID()))
            owner.close(); release.complete(Unit)
            assertEquals(ActionDocumentDiscoveryResult.Cancelled, pending.await())
            val cancelled = ActionDocumentDiscovery.forTesting(store, beforePage = { throw CancellationException("test") })
            assertEquals(ActionDocumentDiscoveryResult.Cancelled, cancelled.begin(action, receipts[0], DOCUMENT))
            assertEquals(ActionDocumentDiscoveryResult.Closed, cancelled.begin(action, receipts[0], DOCUMENT))
        }
    }

    @Test fun originalJobCancellationAndCloseInsideStoreLaneAreObserved() = runBlocking {
        for (cancelJob in listOf(false, true)) fixture(8, setOf(7)) { store, action, receipts ->
            val job = Job(); var visits = 0
            lateinit var owner: ActionDocumentDiscovery
            owner = ActionDocumentDiscovery.forTesting(store, rootCheckpoint = {
                if (++visits == 3) { if (cancelJob) job.cancel() else owner.close() }
            })
            var result: ActionDocumentDiscoveryResult? = null
            try { withContext(job) { result = owner.begin(action, receipts.last(), DOCUMENT) } } catch (_: CancellationException) { }
            assertEquals(ActionDocumentDiscoveryResult.Cancelled, result)
            assertEquals(3, visits)
            assertEquals(ActionDocumentDiscoveryResult.Closed, owner.next(UUID.randomUUID()))
        }
    }

    @Test fun discoveryCannotWriteAnySourceProgressOrUserTable() = runBlocking {
        fixture(2, setOf(0, 1)) { store, action, receipts ->
            store.assetTransaction {
                val tables = usePrepared("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'room_%'") {
                    buildList { while (it.step()) add(it.getText(0)) }
                }
                for (table in tables) for (operation in listOf("INSERT", "UPDATE", "DELETE"))
                    // Initialization uses INSERT OR IGNORE; reject actual row changes, not ignored attempts.
                    execSQL("CREATE TRIGGER no_${operation}_$table AFTER $operation ON $table BEGIN SELECT RAISE(ABORT,'read only'); END")
            }
            val owner = ActionDocumentDiscovery.forStore(store)
            assertTrue(owner.begin(action, receipts[0], DOCUMENT) is ActionDocumentDiscoveryResult.Found)
            assertTrue(validate(store, owner) is ActionDocumentDiscoveryResult.Found)
            assertTrue(validate(store, owner) is ActionDocumentDiscoveryResult.Found)
        }
    }

    @Test fun exactReceiptGenerationGrantFrontierAndJournalStateAreRequiredForEveryRoot() = runBlocking {
        for (mutation in listOf(
            "UPDATE scan_publication_receipt SET receiptRevision=2 WHERE rootId='%r'",
            "DELETE FROM scan_publication_receipt WHERE rootId='%r'",
            "UPDATE scan_generation SET rootGrantUri='content://different' WHERE generationId='%g'",
            "UPDATE scan_generation SET rootTreeDocumentId='different' WHERE generationId='%g'",
            "UPDATE scan_generation SET state='staging' WHERE generationId='%g'",
            "INSERT INTO scan_frontier VALUES ('%g','pending-child',NULL,0,'pending',NULL)",
            "INSERT INTO scan_frontier VALUES ('%g','leased-child',NULL,0,'leased','lease')",
            "DELETE FROM scan_admission_checkpoint WHERE rootId='%r'",
            "UPDATE scan_descriptor_observation_state SET state='overflowed' WHERE generationId='%g'",
        )) fixture(2, setOf(0)) { store, action, receipts ->
            val peer = receipts[1]
            store.assetTransaction { execSQL(mutation.replace("%r", peer.rootId).replace("%g", peer.generationId.toString())) }
            assertEquals(mutation, ActionDocumentDiscoveryResult.Changed,
                ActionDocumentDiscovery.forStore(store).begin(action, receipts[0], DOCUMENT))
        }
    }

    @Test fun unfinishedOrMalformedMembersIncludingLookaheadNeverYieldPartialCoverage() = runBlocking {
        for (fields in listOf("phase='requested'", "availability='unavailable'", "availabilityRevision=0",
            "requestedGenerationId='invalid'", "receiptRevision=NULL", "receiptRevision=0")) {
            fixture(129, setOf(0)) { store, action, receipts ->
                store.assetTransaction { execSQL("UPDATE scan_action_root SET $fields WHERE rootId='${receipts.last().rootId}'") }
                assertEquals(fields, ActionDocumentDiscoveryResult.Ineligible,
                    ActionDocumentDiscovery.forStore(store).begin(action, receipts[0], DOCUMENT))
            }
        }
    }

    @Test fun partialStoppedInactiveMissingOrStaleActionsCannotDiscover() = runBlocking {
        fixture(1, setOf(0)) { store, action, receipts ->
            assertEquals(ActionDocumentDiscoveryResult.Missing,
                ActionDocumentDiscovery.forStore(store).begin(action.copy(actionId = UUID.randomUUID()), receipts[0], DOCUMENT))
            assertEquals(ActionDocumentDiscoveryResult.Changed,
                ActionDocumentDiscovery.forStore(store).begin(action.copy(revision = action.revision + 1), receipts[0], DOCUMENT))
            for (phase in listOf("partial", "stopped")) {
                store.assetTransaction { execSQL("UPDATE scan_action SET phase='$phase',activeSlot=${if (phase == "stopped") "NULL" else "1"}") }
                assertEquals(ActionDocumentDiscoveryResult.Ineligible,
                    ActionDocumentDiscovery.forStore(store).begin(action.copy(phase = phase), receipts[0], DOCUMENT))
            }
            store.assetTransaction { execSQL("UPDATE scan_action SET phase='ready',activeSlot=NULL") }
            assertEquals(ActionDocumentDiscoveryResult.Ineligible,
                ActionDocumentDiscovery.forStore(store).begin(action, receipts[0], DOCUMENT))
        }
    }

    @Test fun callerCannotSubstituteCandidateReceiptOrMalformedDocumentId() = runBlocking {
        fixture(1, setOf(0)) { store, action, receipts ->
            val receipt = receipts[0]
            for (wrong in listOf(receipt.copy(generationId = UUID.randomUUID()), receipt.copy(receiptRevision = 2),
                receipt.copy(rootAvailabilityRevision = 2), receipt.copy(rootId = "absent"))) {
                assertEquals(ActionDocumentDiscoveryResult.Changed,
                    ActionDocumentDiscovery.forStore(store).begin(action, wrong, DOCUMENT))
            }
            for (id in listOf("", " ", "a".repeat(4097), "bad\u0000id", "\uD800"))
                assertEquals(ActionDocumentDiscoveryResult.Ineligible,
                    ActionDocumentDiscovery.forStore(store).begin(action, receipt, id))
            assertEquals(ActionDocumentDiscoveryResult.Changed,
                ActionDocumentDiscovery.forStore(store).begin(action, receipt, "missing"))
        }
    }

    @Test fun matchingJournalDigestCannotMakeInvalidMetadataEligible() = runBlocking {
        val base = ScanObservationRow("", DOCUMENT, null, "application/x-cue", "fixture.cue", 24, 99, 0)
        val invalid = listOf(base.copy(parentDocumentId = "x".repeat(4097)), base.copy(parentDocumentId = "x\u0000y"),
            base.copy(mimeType = "x".repeat(257)), base.copy(mimeType = "vnd.android.document/directory"),
            base.copy(displayName = " fixture.cue"), base.copy(displayName = "x".repeat(256) + ".cue"),
            base.copy(sizeBytes = -1), base.copy(sizeBytes = 1_048_577), base.copy(lastModifiedMillis = -1), base.copy(flags = -1))
        for (raw in invalid) fixture(2, setOf(0, 1)) { store, action, receipts ->
            val row = raw.copy(generationId = receipts[1].generationId.toString())
            store.assetTransaction {
                usePrepared("UPDATE scan_observation SET parentDocumentId=?,mimeType=?,displayName=?,sizeBytes=?,lastModifiedMillis=?,flags=? WHERE generationId=?") {
                    if (row.parentDocumentId == null) it.bindNull(1) else it.bindText(1, row.parentDocumentId)
                    it.bindText(2, checkNotNull(row.mimeType)); it.bindText(3, checkNotNull(row.displayName))
                    it.bindLong(4, checkNotNull(row.sizeBytes)); it.bindLong(5, checkNotNull(row.lastModifiedMillis))
                    it.bindLong(6, checkNotNull(row.flags)); it.bindText(7, row.generationId); it.step()
                }
                val digest = descriptorObservationEvidenceDigest(row.documentId, row.parentDocumentId, row.mimeType,
                    row.displayName, row.sizeBytes, row.lastModifiedMillis, row.flags)
                execSQL("UPDATE scan_descriptor_observation SET evidenceDigest='$digest' WHERE generationId='${row.generationId}'")
            }
            assertEquals(raw.toString(), ActionDocumentDiscoveryResult.Ineligible,
                ActionDocumentDiscovery.forStore(store).begin(action, receipts[0], DOCUMENT))
        }
    }

    @Test fun creationAndUnacceptedStagingCannotResumeOrInventDiscoveryProgress() = runBlocking {
        fixture(129, setOf(128)) { store, action, receipts ->
            val owner = ActionDocumentDiscovery.forStore(store)
            val first = owner.begin(action, receipts.last(), DOCUMENT) as ActionDocumentDiscoveryResult.More
            var visited = 0
            val fresh = ActionDocumentDiscovery.forTesting(store, rootCheckpoint = { visited++ })
            assertEquals(ActionDocumentDiscoveryResult.Closed, fresh.next(first.token))
            assertEquals(0, visited)
            val root = receipts.first().rootId
            assertEquals(ScanStageBeginResult.Staged, store.scans().begin(ScanGenerationRequest(UUID.randomUUID(), root, 1, root, 1)))
            // Merely staged work cannot replace a completed receipt or accepted-scan sequence.
            assertTrue(owner.next(first.token) is ActionDocumentDiscoveryResult.Found)
            assertTrue(fresh.begin(action, receipts.last(), DOCUMENT) is ActionDocumentDiscoveryResult.More)
            fresh.close()
        }
    }

    @Test fun completedCoverageCannotBeReplacedByAnEditedReturnedList() = runBlocking {
        fixture(2, setOf(0, 1)) { store, action, receipts ->
            val owner = ActionDocumentDiscovery.forStore(store)
            val found = owner.begin(action, receipts[0], DOCUMENT) as ActionDocumentDiscoveryResult.Found
            (found.value.entries as MutableList<ActionDocumentEntry>).clear()
            val current = validate(store, owner) as ActionDocumentDiscoveryResult.Found
            assertEquals(receipts, current.value.entries.map { it.receipt })
            (current.value.entries as MutableList<ActionDocumentEntry>).removeAt(1)
            assertEquals(receipts, (validate(store, owner) as ActionDocumentDiscoveryResult.Found).value.entries.map { it.receipt })
        }
    }

    @Test fun incompleteFreshAndExplicitlyClosedOwnersHaveNoCompletedCoverage() = runBlocking {
        fixture(129, setOf(128)) { store, action, receipts ->
            val owner = ActionDocumentDiscovery.forStore(store)
            val fresh = ActionDocumentDiscovery.forStore(store)
            assertEquals(ActionDocumentDiscoveryResult.Closed, validate(store, owner))
            val more = owner.begin(action, receipts.last(), DOCUMENT) as ActionDocumentDiscoveryResult.More
            assertEquals(ActionDocumentDiscoveryResult.Closed, validate(store, owner))
            assertTrue(owner.next(more.token) is ActionDocumentDiscoveryResult.Found)
            assertEquals(ActionDocumentDiscoveryResult.Closed, validate(store, fresh))
            owner.close()
            assertEquals(ActionDocumentDiscoveryResult.Closed, validate(store, owner))
        }
    }

    @Test fun completedCoverageRechecksExactDurableFactsAndDiscardsStaleEvidence() = runBlocking {
        val cases = listOf(
            "UPDATE scan_action SET actionRevision=actionRevision+1" to ActionDocumentDiscoveryResult.Changed,
            "UPDATE library_root SET grantUri='content://changed' WHERE rootId='%r'" to ActionDocumentDiscoveryResult.RegistryChanged,
            "UPDATE store_meta SET generation='${UUID.randomUUID()}'" to ActionDocumentDiscoveryResult.StoreChanged,
            "UPDATE scan_admission_meta SET nextSequence=nextSequence+1" to ActionDocumentDiscoveryResult.Changed,
            "DELETE FROM scan_admission_meta" to ActionDocumentDiscoveryResult.Ineligible,
            "UPDATE scan_publication_receipt SET receiptRevision=2 WHERE rootId='%r'" to ActionDocumentDiscoveryResult.Changed,
            "UPDATE scan_admission_checkpoint SET terminalReason='cancelled' WHERE rootId='%r'" to ActionDocumentDiscoveryResult.Changed,
            "UPDATE scan_descriptor_observation SET evidenceDigest='changed' WHERE generationId='%g'" to ActionDocumentDiscoveryResult.Changed,
            "UPDATE scan_observation SET sizeBytes=25 WHERE generationId='%g'" to ActionDocumentDiscoveryResult.Changed,
        )
        for ((sql, expected) in cases) fixture(2, setOf(0, 1)) { store, action, receipts ->
            val owner = ActionDocumentDiscovery.forStore(store)
            assertTrue(owner.begin(action, receipts[0], DOCUMENT) is ActionDocumentDiscoveryResult.Found)
            store.assetTransaction { execSQL(sql.replace("%r", receipts[1].rootId).replace("%g", receipts[1].generationId.toString())) }
            assertEquals(sql, expected, validate(store, owner))
            assertEquals(ActionDocumentDiscoveryResult.Closed, validate(store, owner))
        }
    }

    @Test fun acceptedScanOnPreviouslyAbsentPeerInvalidatesCompletedNegativeCoverage() = runBlocking {
        fixture(2, setOf(0)) { store, action, receipts ->
            val owner = ActionDocumentDiscovery.forStore(store)
            assertTrue(owner.begin(action, receipts[0], DOCUMENT) is ActionDocumentDiscoveryResult.Found)
            val root = receipts[1].rootId; val next = UUID.randomUUID()
            assertEquals(ScanStageBeginResult.Staged, store.scans().begin(ScanGenerationRequest(next, root, 1, root, 1)))
            assertTrue(store.scanAdmissions().request(next) is ScanAdmissionRequestResult.Queued)
            assertEquals(ActionDocumentDiscoveryResult.Changed, validate(store, owner))
        }
    }

    @Test fun revalidationIsBoundedByMatchesAfterAllMembershipPagesWereChecked() = runBlocking {
        fixture(257, (0..15).toSet() + 256) { store, action, receipts ->
            var visits = 0
            val owner = ActionDocumentDiscovery.forTesting(store, rootCheckpoint = { visits++ })
            var result = owner.begin(action, receipts.last(), DOCUMENT)
            while (result is ActionDocumentDiscoveryResult.More) result = owner.next(result.token)
            assertTrue(result is ActionDocumentDiscoveryResult.Found)
            assertEquals(257, visits)
            visits = 0
            assertEquals(17, (validate(store, owner) as ActionDocumentDiscoveryResult.Found).value.entries.size)
            assertEquals(17, visits)
        }
    }

    @Test fun cancellationAndCloseDuringCompletionValidationDiscardRetainedCoverage() = runBlocking {
        for (cancelJob in listOf(false, true)) fixture(2, setOf(0, 1)) { store, action, receipts ->
            val job = Job(); var validating = false
            lateinit var owner: ActionDocumentDiscovery
            owner = ActionDocumentDiscovery.forTesting(store, rootCheckpoint = {
                if (validating) { if (cancelJob) job.cancel() else owner.close() }
            })
            assertTrue(owner.begin(action, receipts[0], DOCUMENT) is ActionDocumentDiscoveryResult.Found)
            validating = true
            var result: ActionDocumentDiscoveryResult? = null
            try {
                withContext(job) {
                    val caller = currentCoroutineContext()
                    store.assetTransaction { meta -> result = owner.validateCompletedInTransaction(this, meta, caller) }
                }
            } catch (_: CancellationException) { }
            assertEquals(ActionDocumentDiscoveryResult.Cancelled, result)
            assertEquals(ActionDocumentDiscoveryResult.Closed, validate(store, owner))
            job.cancel()
        }
    }

    @Test fun completionValidationIsBusyWhileDiscoveryOwnsTheOperation() = runBlocking {
        fixture(1, setOf(0)) { store, action, receipts ->
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val owner = ActionDocumentDiscovery.forTesting(store, beforePage = { entered.complete(Unit); release.await() })
            val pending = async { owner.begin(action, receipts[0], DOCUMENT) }
            entered.await()
            assertEquals(ActionDocumentDiscoveryResult.Busy, validate(store, owner))
            release.complete(Unit)
            assertTrue(pending.await() is ActionDocumentDiscoveryResult.Found)
            assertTrue(validate(store, owner) is ActionDocumentDiscoveryResult.Found)
        }
    }

    private suspend fun validate(store: DurableStore, owner: ActionDocumentDiscovery): ActionDocumentDiscoveryResult {
        val caller = currentCoroutineContext()
        return store.assetTransaction { meta -> owner.validateCompletedInTransaction(this, meta, caller) }
    }

    private suspend fun fixture(count: Int, matches: Set<Int>, secondProfile: String? = null,
        test: suspend (DurableStore, ScanActionSnapshot, List<ScanPublicationReceipt>) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-action-discovery-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try {
            val receipts = (0 until count).map { ScanPublicationReceipt("root-${it.toString().padStart(5, '0')}", UUID.randomUUID(), 1, 1) }
            store.assetTransaction {
                for ((index, receipt) in receipts.withIndex()) {
                    val root = receipt.rootId; val generation = receipt.generationId
                    val profile = if (index == 1 && secondProfile != null) secondProfile else "profile"
                    val authority = if (index == 1 && secondProfile == "profile") "other-provider" else "fixture"
                    execSQL("INSERT INTO library_root VALUES ('$root',NULL,'content://fixture/tree/$root','available',1,'$profile','$authority','$root')")
                    execSQL("INSERT INTO scan_generation(generationId,rootId,rootAvailabilityRevision,state,attempt,cleanupRevision,rootGrantUri,rootAndroidProfile,rootProviderAuthority,rootTreeDocumentId) VALUES ('$generation','$root',1,'complete_staged',1,0,'content://fixture/tree/$root','$profile','$authority','$root')")
                    execSQL("INSERT INTO scan_publication_receipt VALUES ('$root','$generation',1,1)")
                    execSQL("INSERT INTO scan_admission_checkpoint(rootId,generationId,sequence,checkpointRevision,attemptsStarted,retryDelayMillis,phase,terminalReason) VALUES ('$root','$generation',${index + 1},1,1,0,'terminal','completed_frontier')")
                    execSQL("INSERT INTO scan_descriptor_observation_state VALUES ('$generation','available')")
                    if (index in matches) {
                        val digest = descriptorObservationEvidenceDigest(DOCUMENT, null, "application/x-cue", "fixture.cue", 24, 99, 0)
                        execSQL("INSERT INTO scan_observation(generationId,documentId,parentDocumentId,mimeType,displayName,sizeBytes,lastModifiedMillis,flags) VALUES ('$generation','$DOCUMENT',NULL,'application/x-cue','fixture.cue',24,99,0)")
                        execSQL("INSERT INTO scan_descriptor_observation VALUES ('$generation','$DOCUMENT','$digest','Cue')")
                    }
                }
                execSQL("INSERT OR REPLACE INTO scan_admission_meta VALUES (1,${count + 1})")
            }
            val membership = ScanActionMembership.forStore(store)
            var action = (membership.begin(UUID.randomUUID()) as ScanActionMembershipResult.Found).action
            while (action.phase == "collecting") action = (membership.captureNext(action.actionId, action.revision) as ScanActionMembershipResult.Found).action
            store.assetTransaction {
                for (receipt in receipts) execSQL("UPDATE scan_action_root SET phase='completed',requestedGenerationId='${receipt.generationId}',receiptRevision=1 WHERE actionId='${action.actionId}' AND rootId='${receipt.rootId}'")
            }
            action = (ScanActionProgress.forStore(store).barrier(action.actionId, action.revision) as ScanActionProgressResult.Barrier).action
            assertEquals("ready", action.phase)
            test(store, action, receipts)
        } finally { store.close(); deleteTestDatabase(context, name) }
    }

    companion object { private const val DOCUMENT = "opaque:descriptor" }
}
