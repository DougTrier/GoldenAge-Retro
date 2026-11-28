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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorBatchProgressTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var store: DurableStore
    private lateinit var name: String
    private val generation = UUID.randomUUID()
    private val action = ScanActionSnapshot(UUID.randomUUID(), 1, "ready", "root", 4)
    private val receipt = ScanPublicationReceipt("root", generation, 1, 1)

    @Before fun setup() = runBlocking {
        name = "persistence-test-descriptor-batch-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
        store.assetTransaction {
            execSQL("INSERT INTO library_root VALUES ('root',NULL,'content://fixture/tree/root','available',1,'profile','fixture','root')")
            execSQL("INSERT INTO scan_generation(generationId,rootId,rootAvailabilityRevision,state,attempt,cleanupRevision,rootGrantUri,rootAndroidProfile,rootProviderAuthority,rootTreeDocumentId) VALUES ('$generation','root',1,'complete_staged',1,0,'content://fixture/tree/root','profile','fixture','root')")
            execSQL("INSERT INTO scan_publication_receipt VALUES ('root','$generation',1,1)")
            execSQL("INSERT INTO scan_admission_checkpoint(rootId,generationId,sequence,checkpointRevision,attemptsStarted,retryDelayMillis,phase,terminalReason) VALUES ('root','$generation',1,1,1,0,'terminal','completed_frontier')")
            execSQL("INSERT INTO scan_descriptor_observation_state VALUES ('$generation','available')")
            execSQL("INSERT INTO scan_action VALUES ('${action.actionId}',1,'ready','root',4,1)")
            execSQL("INSERT INTO scan_action_root VALUES ('${action.actionId}','root',1,'available','completed','$generation',1)")
        }
    }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun processesMoreThanOnePageAndNeverTurnsReadIntoExhaustion() = runBlocking {
        repeat(205) { seed("item-${it.toString().padStart(3, '0')}") }
        val progress = DescriptorBatchProgress.forStore(store)
        var batch = start(progress)
        assertEquals(DescriptorBatchResult.Found(batch), progress.start(action, receipt))
        repeat(205) { index ->
            val token = (progress.next(batch) as DescriptorBatchResult.Next).token
            assertEquals("item-${index.toString().padStart(3, '0')}", token.documentId)
            batch = (progress.unresolved(token, DescriptorUnresolvedReason.InvalidStructure) as DescriptorBatchResult.Recorded).batch
        }
        assertEquals(DescriptorBatchResult.End(batch), progress.next(batch))
        assertEquals("open", (progress.read(action.actionId, "root") as DescriptorBatchResult.Found).batch.phase)
        val exhausted = (progress.exhaust(batch) as DescriptorBatchResult.Found).batch
        assertEquals("exhausted", exhausted.phase)
        assertEquals(DescriptorBatchResult.Found(exhausted), progress.exhaust(exhausted))
        assertEquals(DescriptorBatchResult.End(exhausted), progress.next(exhausted))
        assertCount("descriptor_batch_item", 205); assertCount("game_identity", 0)
    }

    @Test fun exactOldRetryCannotRewindLaterCursorAndChangedReasonConflicts() = runBlocking {
        seed("a"); seed("b")
        val owner = DescriptorBatchProgress.forStore(store); val initial = start(owner)
        val first = (owner.next(initial) as DescriptorBatchResult.Next).token
        val one = owner.unresolved(first, DescriptorUnresolvedReason.InvalidStructure) as DescriptorBatchResult.Recorded
        val second = (owner.next(one.batch) as DescriptorBatchResult.Next).token
        val two = owner.unresolved(second, DescriptorUnresolvedReason.ReferenceIneligible) as DescriptorBatchResult.Recorded
        assertEquals(DescriptorBatchResult.AlreadyRecorded(two.batch, one.item), owner.unresolved(first, DescriptorUnresolvedReason.InvalidStructure))
        assertEquals(DescriptorBatchResult.Conflict, owner.unresolved(first, DescriptorUnresolvedReason.Conflict))
        assertEquals(DescriptorBatchResult.Changed, owner.next(initial))
        assertEquals(DescriptorBatchResult.Found(two.batch), owner.read(action.actionId, "root"))
    }

    @Test fun skippedOrForgedTokenAndPrematureExhaustionNeverAdvance() = runBlocking {
        seed("a"); seed("b")
        val owner = DescriptorBatchProgress.forStore(store); val batch = start(owner)
        val first = (owner.next(batch) as DescriptorBatchResult.Next).token
        assertEquals(DescriptorBatchResult.Ineligible, owner.exhaust(batch))
        assertEquals(DescriptorBatchResult.Changed, owner.unresolved(first.copy(documentId = "b"), DescriptorUnresolvedReason.InvalidStructure))
        assertEquals(DescriptorBatchResult.Changed, owner.unresolved(first.copy(observationDigest = "0".repeat(64)), DescriptorUnresolvedReason.InvalidStructure))
        assertCount("descriptor_batch_item", 0)
        assertEquals(DescriptorBatchResult.Found(batch), owner.read(action.actionId, "root"))
    }

    @Test fun orphanAndChangedObservationAreNotEmptyOrAcknowledged() = runBlocking {
        seed("a")
        val owner = DescriptorBatchProgress.forStore(store); val batch = start(owner)
        val token = (owner.next(batch) as DescriptorBatchResult.Next).token
        store.assetTransaction { execSQL("UPDATE scan_observation SET sizeBytes=999 WHERE documentId='a'") }
        assertEquals(DescriptorBatchResult.Changed, owner.next(batch))
        assertEquals(DescriptorBatchResult.Changed, owner.unresolved(token, DescriptorUnresolvedReason.InvalidStructure))
        store.assetTransaction { execSQL("DELETE FROM scan_observation WHERE documentId='a'") }
        assertEquals(DescriptorBatchResult.Changed, owner.exhaust(batch))
        assertCount("descriptor_batch_item", 0)
    }

    @Test fun cancellationsAtEveryMutationBoundaryRollBackAndReopenOnlyObserves() = runBlocking {
        seed("a")
        val rejectedStart = DescriptorBatchProgress.forTesting(store, checkpoint = { throw CancellationException("root") })
        assertEquals(DescriptorBatchResult.Cancelled, rejectedStart.start(action, receipt))
        assertCount("descriptor_batch_root", 0)
        val normal = DescriptorBatchProgress.forStore(store); val batch = start(normal)
        val token = (normal.next(batch) as DescriptorBatchResult.Next).token
        for (cut in listOf("item", "cursor")) {
            val owner = DescriptorBatchProgress.forTesting(store, checkpoint = { if (it == cut) throw CancellationException(cut) })
            assertEquals(DescriptorBatchResult.Cancelled, owner.unresolved(token, DescriptorUnresolvedReason.InvalidStructure))
            assertCount("descriptor_batch_item", 0)
            assertEquals(DescriptorBatchResult.Found(batch), normal.read(action.actionId, "root"))
        }
        val saved = normal.unresolved(token, DescriptorUnresolvedReason.InvalidStructure) as DescriptorBatchResult.Recorded
        val cancelledEnd = DescriptorBatchProgress.forTesting(store, checkpoint = { if (it == "exhausted") throw CancellationException(it) })
        assertEquals(DescriptorBatchResult.Cancelled, cancelledEnd.exhaust(saved.batch))
        store.close(); store = DurableStore.open(context, name)
        val reopened = DescriptorBatchProgress.forStore(store)
        assertEquals(DescriptorBatchResult.Found(saved.batch), reopened.read(action.actionId, "root"))
        assertCount("descriptor_batch_item", 1)
    }

    @Test fun sqliteCursorFailureRollsBackEarlierItemInsert() = runBlocking {
        seed("a"); val owner = DescriptorBatchProgress.forStore(store); val batch = start(owner)
        val token = (owner.next(batch) as DescriptorBatchResult.Next).token
        store.assetTransaction { execSQL("CREATE TRIGGER reject_batch_cursor BEFORE UPDATE ON descriptor_batch_root BEGIN SELECT RAISE(ABORT,'fixture'); END") }
        assertEquals(DescriptorBatchResult.ConstraintRefused, owner.unresolved(token, DescriptorUnresolvedReason.InvalidStructure))
        assertCount("descriptor_batch_item", 0)
        assertEquals(DescriptorBatchResult.Found(batch), owner.read(action.actionId, "root"))
    }

    @Test fun spaceDenialPreservesStartAndPendingItemButAllowsExactRetries() = runBlocking {
        seed("a"); var allowed = false
        val owner = DescriptorBatchProgress.forTesting(store, ReconciliationGrowthBudget({ allowed }))
        assertEquals(DescriptorBatchResult.CapacityRefused, owner.start(action, receipt))
        assertCount("descriptor_batch_root", 0)
        allowed = true; val batch = start(owner)
        val token = (owner.next(batch) as DescriptorBatchResult.Next).token
        allowed = false
        assertEquals(DescriptorBatchResult.Found(batch), owner.start(action, receipt))
        assertEquals(DescriptorBatchResult.CapacityRefused, owner.unresolved(token, DescriptorUnresolvedReason.InvalidStructure))
        assertCount("descriptor_batch_item", 0)
        allowed = true; val saved = owner.unresolved(token, DescriptorUnresolvedReason.InvalidStructure) as DescriptorBatchResult.Recorded
        allowed = false
        assertEquals(DescriptorBatchResult.AlreadyRecorded(saved.batch, saved.item), owner.unresolved(token, DescriptorUnresolvedReason.InvalidStructure))
        assertEquals(DescriptorBatchResult.CapacityRefused, owner.exhaust(saved.batch))
        allowed = true; val exhausted = owner.exhaust(saved.batch) as DescriptorBatchResult.Found
        allowed = false; assertEquals(exhausted, owner.exhaust(exhausted.batch))
    }

    @Test fun actionStopRegistryAndStoreReplacementRefuseProgress() = runBlocking {
        seed("a"); val owner = DescriptorBatchProgress.forStore(store); val batch = start(owner)
        store.assetTransaction { execSQL("UPDATE scan_action SET phase='stopped',activeSlot=NULL,actionRevision=5") }
        assertEquals(DescriptorBatchResult.Changed, owner.next(batch))
        store.assetTransaction { execSQL("UPDATE scan_action SET phase='ready',activeSlot=1,actionRevision=4"); execSQL("UPDATE library_root SET availabilityRevision=2") }
        assertEquals(DescriptorBatchResult.RegistryChanged, owner.next(batch))
        store.assetTransaction { execSQL("UPDATE store_meta SET generation='${UUID.randomUUID()}'") }
        assertEquals(DescriptorBatchResult.StoreChanged, owner.read(action.actionId, "root"))
    }

    @Test fun staleReceiptMemberCheckpointGrantAndJournalStateRefuse() = runBlocking {
        val owner = DescriptorBatchProgress.forStore(store)
        for ((bad, restore) in listOf(
            "UPDATE scan_publication_receipt SET receiptRevision=2" to "UPDATE scan_publication_receipt SET receiptRevision=1",
            "UPDATE scan_action_root SET phase='requested',receiptRevision=NULL" to "UPDATE scan_action_root SET phase='completed',receiptRevision=1",
            "UPDATE scan_admission_checkpoint SET terminalReason='failed'" to "UPDATE scan_admission_checkpoint SET terminalReason='completed_frontier'",
            "UPDATE scan_generation SET rootGrantUri='changed'" to "UPDATE scan_generation SET rootGrantUri='content://fixture/tree/root'",
            "UPDATE scan_descriptor_observation_state SET state='overflowed'" to "UPDATE scan_descriptor_observation_state SET state='available'",
        )) {
            store.assetTransaction { execSQL(bad) }
            assertEquals(bad, DescriptorBatchResult.Changed, owner.start(action, receipt))
            assertCount("descriptor_batch_root", 0)
            store.assetTransaction { execSQL(restore) }
        }
    }

    @Test fun malformedCursorAndItemAndRevisionExhaustionRefuseWithoutRepair() = runBlocking {
        seed("a"); val owner = DescriptorBatchProgress.forStore(store); val batch = start(owner)
        store.assetTransaction { execSQL("UPDATE descriptor_batch_root SET afterDocumentId='invented'") }
        val corrupt = (owner.read(action.actionId, "root") as DescriptorBatchResult.Found).batch
        assertEquals(DescriptorBatchResult.Ineligible, owner.next(corrupt))
        store.assetTransaction { execSQL("UPDATE descriptor_batch_root SET afterDocumentId=NULL,batchRevision=${Long.MAX_VALUE}") }
        val max = (owner.read(action.actionId, "root") as DescriptorBatchResult.Found).batch
        val token = (owner.next(max) as DescriptorBatchResult.Next).token
        assertEquals(DescriptorBatchResult.Ineligible, owner.unresolved(token, DescriptorUnresolvedReason.InvalidStructure))
        store.assetTransaction { execSQL("UPDATE descriptor_batch_root SET batchRevision=1") }
        val actual = (owner.next(batch) as DescriptorBatchResult.Next).token
        val saved = owner.unresolved(actual, DescriptorUnresolvedReason.InvalidStructure) as DescriptorBatchResult.Recorded
        store.assetTransaction { execSQL("UPDATE descriptor_batch_item SET reason='FutureUnknownReason'") }
        assertEquals(DescriptorBatchResult.Ineligible, owner.next(saved.batch))
        assertCount("descriptor_batch_item", 1)
    }

    @Test fun opaqueUnicodeIdsFollowSqliteBinaryOrderAndIndexSeeks() = runBlocking {
        seed("\uE000"); seed("\uD800\uDC00")
        val owner = DescriptorBatchProgress.forStore(store); val batch = start(owner)
        val first = (owner.next(batch) as DescriptorBatchResult.Next).token
        assertEquals("\uE000", first.documentId)
        val saved = owner.unresolved(first, DescriptorUnresolvedReason.InvalidStructure) as DescriptorBatchResult.Recorded
        assertEquals("\uD800\uDC00", (owner.next(saved.batch) as DescriptorBatchResult.Next).token.documentId)
        store.assetTransaction {
            for (query in listOf("SELECT documentId FROM scan_descriptor_observation WHERE generationId='$generation' AND documentId>'a' ORDER BY documentId LIMIT 1",
                "SELECT documentId FROM descriptor_batch_item WHERE actionId='${action.actionId}' AND resultKind='Unresolved' AND rootId='root' AND documentId>'a' ORDER BY documentId LIMIT 1")) {
                val plan = usePrepared("EXPLAIN QUERY PLAN $query") { buildList { while(it.step()) add(it.getText(3)) }.joinToString() }
                assertTrue(plan, plan.contains("SEARCH")); assertTrue(plan, !plan.contains("TEMP B-TREE"))
            }
        }
    }

    @Test fun ignoredSqliteCursorWriteAlsoRollsBackTheItem() = runBlocking {
        seed("a"); val owner = DescriptorBatchProgress.forStore(store); val batch = start(owner)
        val token = (owner.next(batch) as DescriptorBatchResult.Next).token
        store.assetTransaction { execSQL("CREATE TRIGGER ignore_batch_cursor BEFORE UPDATE ON descriptor_batch_root BEGIN SELECT RAISE(IGNORE); END") }
        assertEquals(DescriptorBatchResult.ConstraintRefused, owner.unresolved(token, DescriptorUnresolvedReason.InvalidStructure))
        assertCount("descriptor_batch_item", 0)
        assertEquals(DescriptorBatchResult.Found(batch), owner.read(action.actionId, "root"))
    }

    @Test fun partialScopeStaysPartialAndExhaustedJournalCannotQuietlyGrow() = runBlocking {
        store.assetTransaction { execSQL("UPDATE scan_action SET phase='partial'") }
        val owner = DescriptorBatchProgress.forStore(store)
        val batch = (owner.start(action.copy(phase = "partial"), receipt) as DescriptorBatchResult.Found).batch
        val end = (owner.exhaust(batch) as DescriptorBatchResult.Found).batch
        assertEquals("partial", end.action.phase)
        seed("late")
        assertEquals(DescriptorBatchResult.Changed, owner.next(end))
        assertEquals(DescriptorBatchResult.Ineligible, owner.exhaust(end))
        assertCount("descriptor_batch_item", 0)
    }

    @Test fun cancelledAndExpiredSpaceSamplesNeverCreateProgress() = runBlocking {
        val cancelled = DescriptorBatchProgress.forTesting(store, ReconciliationGrowthBudget({ throw CancellationException("sample") }))
        assertEquals(DescriptorBatchResult.Cancelled, cancelled.start(action, receipt))
        var clock = 0L
        val expired = DescriptorBatchProgress.forTesting(store, ReconciliationGrowthBudget({ clock = 30_000_000_001L; true }, { clock }))
        assertEquals(DescriptorBatchResult.CapacityRefused, expired.start(action, receipt))
        assertCount("descriptor_batch_root", 0)
    }

    @Test fun candidateOutcomeAndItemCommitTogetherAndOldRetryCannotRewind() = runBlocking {
        seed("a"); seed("b")
        val progress = DescriptorBatchProgress.forStore(store); val batch = start(progress)
        val token = (progress.next(batch) as DescriptorBatchResult.Next).token
        val fixture = candidate("a"); val owner = DescriptorBatchCandidateAdmissions.forStore(store)
        val result = admit(owner, token, fixture) as DescriptorBatchCandidateResult.Progress
        val first = result.value as DescriptorBatchResult.Recorded
        assertEquals(fixture.candidate.gameId, (first.item as DescriptorBatchItem.Admitted).candidateGameId)
        val second = (progress.next(first.batch) as DescriptorBatchResult.Next).token
        val later = progress.unresolved(second, DescriptorUnresolvedReason.InvalidStructure) as DescriptorBatchResult.Recorded
        assertEquals(DescriptorBatchCandidateResult.Progress(DescriptorBatchResult.AlreadyRecorded(later.batch, first.item)), admit(owner, token, fixture))
        assertEquals(DescriptorBatchResult.Conflict, progress.unresolved(token, DescriptorUnresolvedReason.Conflict))
        assertCount("game_identity", 1); assertCount("reconciliation_outcome", 1); assertCount("descriptor_batch_item", 2)
        assertEquals("exhausted", (progress.exhaust(later.batch) as DescriptorBatchResult.Found).batch.phase)
    }

    @Test fun wrongDescriptorOutcomeRollsBackTheNewPair() = runBlocking {
        seed("a"); val progress = DescriptorBatchProgress.forStore(store); val batch = start(progress)
        val token = (progress.next(batch) as DescriptorBatchResult.Next).token
        assertEquals(DescriptorBatchCandidateResult.Progress(DescriptorBatchResult.Ineligible),
            admit(DescriptorBatchCandidateAdmissions.forStore(store), token, candidate("different")))
        assertEmptyCandidateProgress(progress, batch)
    }

    @Test fun candidateAcknowledgmentCancellationRollsBackAllNewRowsAtEveryCut() = runBlocking {
        seed("a"); val progress = DescriptorBatchProgress.forStore(store); val batch = start(progress)
        val token = (progress.next(batch) as DescriptorBatchResult.Next).token; val fixture = candidate("a")
        for (cut in listOf("outcome", "item", "cursor")) {
            val owner = DescriptorBatchCandidateAdmissions.forTesting(store, checkpoint = { if (it == cut) throw CancellationException(cut) })
            assertEquals(DescriptorBatchCandidateResult.Progress(DescriptorBatchResult.Cancelled), admit(owner, token, fixture))
            assertEmptyCandidateProgress(progress, batch)
        }
        store.close(); store = DurableStore.open(context, name)
        val reopened = DescriptorBatchProgress.forStore(store)
        assertEmptyCandidateProgress(reopened, batch)
        assertTrue((admit(DescriptorBatchCandidateAdmissions.forStore(store), token, fixture) as DescriptorBatchCandidateResult.Progress).value is DescriptorBatchResult.Recorded)
    }

    @Test fun callerJobCancellationInsideNonCancellableWriterStillRollsBackTheWholeBatch() = runBlocking {
        seed("a"); val progress = DescriptorBatchProgress.forStore(store); val batch = start(progress)
        val token = (progress.next(batch) as DescriptorBatchResult.Next).token; val fixture = candidate("a")
        for (cut in listOf("outcome", "item", "cursor")) {
            val job = kotlinx.coroutines.Job()
            val owner = DescriptorBatchCandidateAdmissions.forTesting(store, checkpoint = { if (it == cut) job.cancel() })
            try { kotlinx.coroutines.withContext(job) { admit(owner, token, fixture) } } catch (_: CancellationException) { }
            assertTrue(job.isCancelled)
            assertEmptyCandidateProgress(progress, batch)
        }
    }

    @Test fun rejectingOrIgnoringEachCoupledWriteCannotLeaveAPartialPairOrCursor() = runBlocking {
        seed("a"); val progress = DescriptorBatchProgress.forStore(store); val batch = start(progress)
        val token = (progress.next(batch) as DescriptorBatchResult.Next).token; val fixture = candidate("a", tracked = true)
        val owner = DescriptorBatchCandidateAdmissions.forStore(store)
        for (table in listOf("game_identity", "content_set", "content_member", "content_track", "reconciliation_outcome", "descriptor_batch_item", "descriptor_batch_root")) for (fault in listOf("ABORT,'fixture'", "IGNORE")) {
            val operation = if (table == "descriptor_batch_root") "UPDATE" else "INSERT"
            store.assetTransaction { execSQL("CREATE TRIGGER reject_coupled BEFORE $operation ON $table BEGIN SELECT RAISE($fault); END") }
            val result = admit(owner, token, fixture)
            assertTrue("$table $fault $result", result == DescriptorBatchCandidateResult.AdmissionRefused(AtomicReconciliationAdmissionResult.ConstraintRefused) ||
                result == DescriptorBatchCandidateResult.Progress(DescriptorBatchResult.ConstraintRefused))
            assertEmptyCandidateProgress(progress, batch)
            store.assetTransaction { execSQL("DROP TRIGGER reject_coupled") }
        }
    }

    @Test fun exactStandalonePairCanBeAcknowledgedButLowSpaceCannotCreateItsItem() = runBlocking {
        seed("a"); val progress = DescriptorBatchProgress.forStore(store); val batch = start(progress)
        val token = (progress.next(batch) as DescriptorBatchResult.Next).token; val fixture = candidate("a")
        val atomic = AtomicReconciliationAdmissions(UnclassifiedCandidateAdmissions(store, store.snapshot().generation), store.reconciliationOutcomes())
        assertTrue(atomic.admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly) is AtomicReconciliationAdmissionResult.Recorded)
        var allowed = false
        val owner = DescriptorBatchCandidateAdmissions.forTesting(store, ReconciliationGrowthBudget({ allowed }))
        assertEquals(DescriptorBatchCandidateResult.Progress(DescriptorBatchResult.CapacityRefused), admit(owner, token, fixture))
        assertCount("game_identity", 1); assertCount("reconciliation_outcome", 1); assertCount("descriptor_batch_item", 0)
        allowed = true
        val saved = (admit(owner, token, fixture) as DescriptorBatchCandidateResult.Progress).value as DescriptorBatchResult.Recorded
        allowed = false
        assertEquals(DescriptorBatchCandidateResult.Progress(DescriptorBatchResult.AlreadyRecorded(saved.batch, saved.item)), admit(owner, token, fixture))
        assertCount("game_identity", 1); assertCount("reconciliation_outcome", 1); assertCount("descriptor_batch_item", 1)
    }

    @Test fun completionCannotMutateAnExistingPairWhileAcknowledgingItsBatchItem() = runBlocking {
        seed("a"); val progress = DescriptorBatchProgress.forStore(store); val batch = start(progress)
        val token = (progress.next(batch) as DescriptorBatchResult.Next).token; val fixture = candidate("a", tracked = true)
        val atomic = AtomicReconciliationAdmissions(UnclassifiedCandidateAdmissions(store, store.snapshot().generation), store.reconciliationOutcomes())
        val saved = atomic.admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly) as AtomicReconciliationAdmissionResult.Recorded
        val owner = DescriptorBatchCandidateAdmissions.forStore(store)
        for (mutation in listOf("UPDATE content_track SET indexFrames=999", "UPDATE reconciliation_outcome SET assemblyFingerprint='altered'",
            "UPDATE game_identity SET tombstoned=1")) {
            store.assetTransaction { execSQL("CREATE TRIGGER alter_existing AFTER INSERT ON descriptor_batch_item BEGIN $mutation; END") }
            assertEquals(DescriptorBatchCandidateResult.AdmissionRefused(AtomicReconciliationAdmissionResult.ConstraintRefused), admit(owner, token, fixture))
            assertCount("descriptor_batch_item", 0)
            assertEquals(DescriptorBatchResult.Found(batch), progress.read(action.actionId, "root"))
            assertEquals(AtomicReconciliationAdmissionResult.AlreadyRecorded(saved.value),
                atomic.admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly))
            store.assetTransaction { execSQL("DROP TRIGGER alter_existing") }
        }
        assertTrue((admit(owner, token, fixture) as DescriptorBatchCandidateResult.Progress).value is DescriptorBatchResult.Recorded)
        assertCount("game_identity", 1); assertCount("reconciliation_outcome", 1); assertCount("descriptor_batch_item", 1)
    }

    @Test fun incompletePairCannotBeRepairedThroughBatchAcknowledgment() = runBlocking {
        seed("a"); val progress = DescriptorBatchProgress.forStore(store); val batch = start(progress)
        val token = (progress.next(batch) as DescriptorBatchResult.Next).token; val fixture = candidate("a")
        store.assetTransaction { execSQL("INSERT INTO game_identity VALUES ('${fixture.candidate.gameId}','local_unclassified',NULL,1,0)") }
        assertEquals(DescriptorBatchCandidateResult.AdmissionRefused(AtomicReconciliationAdmissionResult.LifecycleInconsistent),
            admit(DescriptorBatchCandidateAdmissions.forStore(store), token, fixture))
        assertCount("reconciliation_outcome", 0); assertCount("descriptor_batch_item", 0)
        assertEquals(DescriptorBatchResult.Found(batch), progress.read(action.actionId, "root"))
    }

    @Test fun changedRegistryAndStoppedActionRejectAfterCandidateValidation() = runBlocking {
        seed("a"); val progress = DescriptorBatchProgress.forStore(store); val batch = start(progress)
        val token = (progress.next(batch) as DescriptorBatchResult.Next).token; val fixture = candidate("a")
        val owner = DescriptorBatchCandidateAdmissions.forStore(store)
        store.assetTransaction { execSQL("UPDATE scan_action SET phase='stopped',activeSlot=NULL,actionRevision=5") }
        assertEquals(DescriptorBatchCandidateResult.Progress(DescriptorBatchResult.Changed), admit(owner, token, fixture))
        assertCount("game_identity", 0); assertCount("reconciliation_outcome", 0); assertCount("descriptor_batch_item", 0)
        store.assetTransaction {
            execSQL("UPDATE scan_action SET phase='ready',activeSlot=1,actionRevision=4")
            execSQL("INSERT INTO library_root VALUES ('other',NULL,'content://fixture/tree/other','unavailable',1,'profile','fixture','other')")
        }
        assertEquals(DescriptorBatchCandidateResult.Progress(DescriptorBatchResult.RegistryChanged), admit(owner, token, fixture))
        assertEmptyCandidateProgress(progress, batch)
    }

    @Test fun partialActionCannotCreateAnAdmittedItemAndMixedStoredFieldsRefuse() = runBlocking {
        seed("a"); val progress = DescriptorBatchProgress.forStore(store)
        store.assetTransaction { execSQL("UPDATE scan_action SET phase='partial'") }
        val partial = (progress.start(action.copy(phase = "partial"), receipt) as DescriptorBatchResult.Found).batch
        val token = (progress.next(partial) as DescriptorBatchResult.Next).token; val fixture = candidate("a")
        val owner = DescriptorBatchCandidateAdmissions.forStore(store)
        assertEquals(DescriptorBatchCandidateResult.Progress(DescriptorBatchResult.Ineligible), admit(owner, token, fixture))
        assertEmptyCandidateProgress(progress, partial)
        store.assetTransaction { execSQL("UPDATE scan_action SET phase='ready'") }
        val ready = (progress.start(action, receipt) as DescriptorBatchResult.Found).batch
        val valid = (progress.next(ready) as DescriptorBatchResult.Next).token
        val saved = (admit(owner, valid, fixture) as DescriptorBatchCandidateResult.Progress).value as DescriptorBatchResult.Recorded
        store.assetTransaction { execSQL("UPDATE descriptor_batch_item SET reason='Conflict'") }
        assertEquals(DescriptorBatchResult.Ineligible, progress.next(saved.batch))
        assertEquals(DescriptorBatchCandidateResult.Progress(DescriptorBatchResult.Ineligible), admit(owner, valid, fixture))
        assertCount("game_identity", 1); assertCount("reconciliation_outcome", 1); assertCount("descriptor_batch_item", 1)
    }

    @Test fun combinedGrowthReservationIncludesCandidateLayoutAndAcknowledgment() = runBlocking {
        seed("a"); val progress = DescriptorBatchProgress.forStore(store); val batch = start(progress)
        val token = (progress.next(batch) as DescriptorBatchResult.Next).token; val fixture = candidate("a")
        var observed = 0L
        val owner = DescriptorBatchCandidateAdmissions.forTesting(store, ReconciliationGrowthBudget({ observed = it; false }))
        assertEquals(DescriptorBatchCandidateResult.AdmissionRefused(AtomicReconciliationAdmissionResult.CapacityRefused), admit(owner, token, fixture))
        assertEquals(requireNotNull(ReconciliationGrowthBudget.estimate(fixture.layout)) + 1024L * 1024, observed)
        assertEmptyCandidateProgress(progress, batch)
    }

    @Test fun recordedUnresolvedFactCannotBeSilentlyPromotedToAnAdmittedCandidate() = runBlocking {
        seed("a"); val progress = DescriptorBatchProgress.forStore(store); val batch = start(progress)
        val token = (progress.next(batch) as DescriptorBatchResult.Next).token; val fixture = candidate("a")
        val saved = progress.unresolved(token, DescriptorUnresolvedReason.OwnershipUnresolved) as DescriptorBatchResult.Recorded
        assertEquals(DescriptorBatchCandidateResult.Progress(DescriptorBatchResult.Conflict),
            admit(DescriptorBatchCandidateAdmissions.forStore(store), token, fixture))
        assertCount("game_identity", 0); assertCount("reconciliation_outcome", 0); assertCount("descriptor_batch_item", 1)
        assertEquals(DescriptorBatchResult.Found(saved.batch), progress.read(action.actionId, "root"))
        assertEquals(DescriptorBatchResult.AlreadyRecorded(saved.batch, saved.item), progress.unresolved(token, DescriptorUnresolvedReason.OwnershipUnresolved))
    }

    @Test fun allowanceExpiringAfterOutcomeInsertionRollsBackCandidateOutcomeAndCursor() = runBlocking {
        seed("a"); val progress = DescriptorBatchProgress.forStore(store); val batch = start(progress)
        val token = (progress.next(batch) as DescriptorBatchResult.Next).token; val fixture = candidate("a")
        var now = 0L
        val owner = DescriptorBatchCandidateAdmissions.forTesting(store, ReconciliationGrowthBudget({ true }, { now }),
            checkpoint = { if (it == "outcome") now = 30_000_000_001L })
        assertEquals(DescriptorBatchCandidateResult.Progress(DescriptorBatchResult.CapacityRefused), admit(owner, token, fixture))
        assertEmptyCandidateProgress(progress, batch)
    }

    @Test fun alteredBatchStartAndExhaustionCannotReportProposedRows() = runBlocking {
        val owner = DescriptorBatchProgress.forStore(store)
        store.assetTransaction { execSQL("CREATE TRIGGER alter_start AFTER INSERT ON descriptor_batch_root BEGIN UPDATE descriptor_batch_root SET phase='exhausted'; END") }
        assertEquals(DescriptorBatchResult.ConstraintRefused, owner.start(action, receipt))
        assertCount("descriptor_batch_root", 0)
        store.assetTransaction { execSQL("DROP TRIGGER alter_start") }
        val batch = start(owner)
        store.assetTransaction { execSQL("CREATE TRIGGER alter_end AFTER UPDATE ON descriptor_batch_root BEGIN UPDATE descriptor_batch_root SET batchRevision=999; END") }
        assertEquals(DescriptorBatchResult.ConstraintRefused, owner.exhaust(batch))
        assertEquals(DescriptorBatchResult.Found(batch), owner.read(action.actionId, "root"))
    }

    @Test fun alteredItemOrCursorCannotAcknowledgeUnstoredProgress() = runBlocking {
        seed("a")
        val owner = DescriptorBatchProgress.forStore(store); val batch = start(owner)
        val token = (owner.next(batch) as DescriptorBatchResult.Next).token
        for (sql in listOf("CREATE TRIGGER alter_progress AFTER INSERT ON descriptor_batch_item BEGIN UPDATE descriptor_batch_item SET observationDigest='${"a".repeat(64)}'; END",
            "CREATE TRIGGER alter_progress AFTER UPDATE ON descriptor_batch_root BEGIN UPDATE descriptor_batch_root SET phase='exhausted'; END")) {
            store.assetTransaction { execSQL(sql) }
            assertEquals(DescriptorBatchResult.ConstraintRefused, owner.unresolved(token, DescriptorUnresolvedReason.InvalidStructure))
            assertEquals(DescriptorBatchResult.Found(batch), owner.read(action.actionId, "root"))
            assertCount("descriptor_batch_item", 0)
            store.assetTransaction { execSQL("DROP TRIGGER alter_progress") }
        }
    }

    @Test fun nonIntegerSavedBatchItemAndActionRevisionsAreIneligible() = runBlocking {
        seed("a")
        val owner = DescriptorBatchProgress.forStore(store); val batch = start(owner)
        for ((table, field, original) in listOf(Triple("descriptor_batch_root", "batchRevision", 1),
            Triple("descriptor_batch_root", "rootAvailabilityRevision", 1), Triple("descriptor_batch_root", "receiptRevision", 1),
            Triple("scan_action", "actionRevision", 4), Triple("scan_action", "registryRevision", 1), Triple("scan_action", "activeSlot", 1))) {
            for (value in listOf("$original.5", "'${original}suffix'")) {
                store.assetTransaction { execSQL("UPDATE $table SET $field=$value") }
                assertEquals("$table/$field/$value", DescriptorBatchResult.Ineligible, owner.read(action.actionId, "root"))
                store.assetTransaction { execSQL("UPDATE $table SET $field=$original") }
            }
        }
        val token = (owner.next(batch) as DescriptorBatchResult.Next).token
        val saved = owner.unresolved(token, DescriptorUnresolvedReason.InvalidStructure) as DescriptorBatchResult.Recorded
        store.assetTransaction { execSQL("UPDATE descriptor_batch_item SET itemRevision=1.5") }
        assertEquals(DescriptorBatchResult.Ineligible, owner.next(saved.batch))
    }

    private suspend fun assertEmptyCandidateProgress(owner: DescriptorBatchProgress, batch: DescriptorBatchSnapshot) {
        assertCount("game_identity", 0); assertCount("reconciliation_outcome", 0); assertCount("descriptor_batch_item", 0)
        assertCount("content_set", 0); assertCount("content_member", 0); assertCount("content_track", 0)
        assertEquals(DescriptorBatchResult.Found(batch), owner.read(action.actionId, "root"))
    }

    private suspend fun candidate(descriptor: String, tracked: Boolean = false): CandidateFixture {
        val member = "$descriptor-track"
        val plan = DescriptorRelationshipPlan(receipt, listOf(PlannedDescriptorRelationship(descriptor, "cue-hash", member,
            listOf(PlannedDescriptorMember(0, member, "track.bin", "track-hash")),
            if (tracked) listOf(PlannedDescriptorTrack(0, 0, 1, "MODE1/2352", 0, "track-one-hash")) else emptyList())))
        val provenance = (store.reconciliationProvenance().recordDescriptor(plan, null) as RootReconciliationProvenanceResult.Recorded).value
        val candidate = (UnclassifiedLocalGameIdentity.candidate(plan, provenance.provenanceRevision) as UnclassifiedLocalGameIdentityResult.Candidate).value
        val layout = UnclassifiedContentLayout.layout(candidate, plan, provenance.provenanceRevision) as UnclassifiedContentLayoutResult.Layout
        val competitor = RelationshipCompetitorSet(receipt, descriptor, RelationshipCompetitorAggregation.fingerprint(plan.relationships.single()), true, emptyList())
        return CandidateFixture(plan, provenance, candidate, layout, MultiRelationshipEvidenceAssembly.assemble(plan, listOf(competitor)))
    }
    private suspend fun admit(owner: DescriptorBatchCandidateAdmissions, token: DescriptorBatchToken, fixture: CandidateFixture) =
        owner.admit(token, fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly)
    private data class CandidateFixture(val plan: DescriptorRelationshipPlan, val provenance: RootReconciliationProvenance,
        val candidate: UnclassifiedLocalGameCandidate, val layout: UnclassifiedContentLayoutResult.Layout,
        val assembly: MultiRelationshipEvidenceAssemblyResult)

    private suspend fun start(owner: DescriptorBatchProgress): DescriptorBatchSnapshot =
        (owner.start(action, receipt) as DescriptorBatchResult.Found).batch

    private suspend fun seed(id: String) = store.assetTransaction {
        val digest = descriptorObservationEvidenceDigest(id, null, "application/x-cue", "fixture.cue", 24, 99, 0)
        usePrepared("INSERT INTO scan_observation(generationId,documentId,parentDocumentId,mimeType,displayName,sizeBytes,lastModifiedMillis,flags) VALUES (?,?,NULL,'application/x-cue','fixture.cue',24,99,0)") {
            it.bindText(1, generation.toString()); it.bindText(2, id); it.step()
        }
        usePrepared("INSERT INTO scan_descriptor_observation VALUES (?,?,?,'Cue')") {
            it.bindText(1, generation.toString()); it.bindText(2, id); it.bindText(3, digest); it.step()
        }
    }
    private suspend fun assertCount(table: String, count: Long) = store.assetTransaction {
        usePrepared("SELECT COUNT(*) FROM $table") { check(it.step()); assertEquals(count, it.getLong(0)) }
    }
}
