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
class ObservedDescriptorForegroundAdmissionTest {
    @Test fun failedProofWriteIsStorageFailureRatherThanDurableOwnershipConclusion() = runBlocking {
        fixture { f ->
            f.sql("CREATE TRIGGER reject_foreground_proof BEFORE INSERT ON root_scope_relation BEGIN SELECT RAISE(IGNORE); END")
            assertEquals(ObservedDescriptorForegroundResult.Finished(ObservedDescriptorBatchResult.Progress(DescriptorBatchResult.ConstraintRefused)),
                f.owner().admit(f.token))
            assertEquals(0L, f.count("root_scope_relation")); assertEquals(0L, f.count("game_identity")); assertEquals(0L, f.count("descriptor_batch_item"))
            f.assertOwnersClosed()
        }
    }

    @Test fun discoveryPagesAcrossManyNonMatchingRootsWithoutInventingCompetitors() = runBlocking {
        fixture(emptyRoots = 130) { f ->
            assertTrue(recorded(f.owner().admit(f.token)) is DescriptorBatchResult.Recorded)
            assertEquals(4, f.calls.size); assertEquals(1, f.proofCalls)
            assertEquals(2L, f.count("reconciliation_observed_root")); f.assertOwnersClosed()
        }
    }

    @Test fun parentCancellationAndCloseDuringProofNeverAcknowledgeContent() = runBlocking {
        for (mode in 0..1) fixture { f ->
            val parent = Job()
            val owner = f.owner()
            if (mode == 0) {
                f.beforeReturn = { request -> if (request.receipt.rootId == "b") parent.cancel() }
                try { withContext(parent) { owner.admit(f.token) } } catch (_: kotlinx.coroutines.CancellationException) { }
            } else {
                f.beforeProof = { owner.close() }
                assertEquals(ObservedDescriptorForegroundResult.Cancelled, owner.admit(f.token))
            }
            parent.cancel()
            assertEquals(0L, f.count("game_identity")); assertEquals(0L, f.count("descriptor_batch_item")); f.assertOwnersClosed()
        }
    }

    @Test fun returnedPeerCapacityAndWrongBindingReceiptRefuseWithoutProofWork() = runBlocking {
        for (mode in 0..2) fixture { f ->
            f.transform = { request, bound -> if (request.receipt.rootId != "b") bound else when (mode) {
                0 -> bound.copy(readerRequest = bound.readerRequest!!.copy(receipt = f.receipts.first()))
                1 -> bound.copy(readerRequest = bound.readerRequest!!.copy(observations = List(514) { bound.readerRequest.observations.first() }))
                else -> bound.copy(result = DescriptorReaderStreamBindingResult.ByteLimitReached)
            } }
            refused(f.owner().admit(f.token)); assertEquals(0, f.proofCalls)
            assertEquals(0L, f.count("game_identity")); assertEquals(0L, f.count("descriptor_batch_item")); f.assertOwnersClosed()
        }
    }

    @Test fun actualNestedPeerReadsDiscoveryProofAndBatchCommitTogetherAndRetryReusesProof() = runBlocking {
        fixture { f ->
            val owner = f.owner()
            val first = recorded(owner.admit(f.token))
            assertTrue(first is DescriptorBatchResult.Recorded)
            assertEquals(setOf("a:0-playlist", "a:cue", "b:0-playlist", "b:cue"), f.calls.toSet())
            assertEquals(4, f.calls.size); assertEquals(1, f.proofCalls)
            assertEquals(1L, f.count("game_identity")); assertEquals(1L, f.count("descriptor_batch_item"))
            assertEquals(4L, f.count("reconciliation_observed_descriptor")); assertEquals(1L, f.count("reconciliation_observed_proof"))
            val item = (first as DescriptorBatchResult.Recorded).item as DescriptorBatchItem.Admitted
            assertTrue(f.store.currentReconciliationOutcomes().read(item.candidateGameId) is CurrentReconciliationOutcomeResult.Ready)
            assertEquals(ObservedDescriptorForegroundResult.Closed, owner.admit(f.token))
            f.assertOwnersClosed()
            assertTrue(recorded(f.owner().admit(f.token)) is DescriptorBatchResult.AlreadyRecorded)
            assertEquals(1, f.proofCalls); assertEquals(1L, f.count("game_identity")); f.assertOwnersClosed()
        }
    }

    @Test fun singleRootDoesNotNeedProviderProofAndOldRetryCannotRewindLaterCursor() = runBlocking {
        fixture(peers = false) { f ->
            val first = recorded(f.owner().admit(f.token)) as DescriptorBatchResult.Recorded
            val next = (f.progress.next(first.batch) as DescriptorBatchResult.Next).token
            val later = f.progress.unresolved(next, DescriptorUnresolvedReason.OwnershipUnresolved) as DescriptorBatchResult.Recorded
            val retry = recorded(f.owner().admit(f.token)) as DescriptorBatchResult.AlreadyRecorded
            assertEquals(later.batch, retry.batch); assertEquals(0, f.proofCalls); f.assertOwnersClosed()
        }
    }

    @Test fun staleForgedAndUnresolvedTokensMakeNoProviderCalls() = runBlocking {
        for (mode in 0..4) fixture { f ->
            val token = when (mode) {
                0 -> f.token.copy(observationDigest = "0".repeat(64))
                1 -> f.token.copy(documentId = "cue")
                2 -> { f.sql("UPDATE scan_action SET actionRevision=actionRevision+1"); f.token }
                3 -> { f.progress.unresolved(f.token, DescriptorUnresolvedReason.Conflict); f.token }
                else -> f.token.copy(batch = f.token.batch.copy(receipt = f.token.batch.receipt.copy(receiptRevision = 2)))
            }
            refused(f.owner().admit(token)); assertTrue(f.calls.isEmpty()); assertEquals(0, f.proofCalls)
            assertEquals(0L, f.count("game_identity")); f.assertOwnersClosed()
        }
    }

    @Test fun malformedOrChangedPeerAndClosedDiscoveryCannotBecomeAdmitted() = runBlocking {
        for (mode in 0..3) fixture { f ->
            f.transform = { request, bound -> if (request.receipt.rootId != "b") bound else when (mode) {
                0 -> bound.copy(result = DescriptorReaderStreamBindingResult.ProviderUnavailable)
                1 -> bound.copy(readerRequest = bound.readerRequest!!.let { input -> input.copy(observations = input.observations.map {
                    if (it.documentId == request.descriptorDocumentId) it.copy(lastModifiedMillis = 99) else it
                }) })
                2 -> {
                    val parsed = (bound.result as DescriptorReaderStreamBindingResult.ReaderResult).result as DescriptorRelationshipReadResult.Parsed
                    bound.copy(result = DescriptorReaderStreamBindingResult.ReaderResult(parsed.copy(declaration = parsed.declaration.copy(descriptorEvidenceHash = "0".repeat(64)))))
                }
                else -> bound
            } }
            val owner = f.owner(closeDiscovery = mode == 3)
            refused(owner.admit(f.token)); assertEquals(0L, f.count("game_identity")); assertEquals(0L, f.count("descriptor_batch_item"))
            assertEquals(0, f.proofCalls); f.assertOwnersClosed()
        }
    }

    @Test fun unknownDisjointAndNonOwnerProofsRemainUnresolvedWhileProofFactsMayPersist() = runBlocking {
        for (relation in listOf(RootScopeRelation.Unknown, RootScopeRelation.Disjoint, RootScopeRelation.FirstContainsSecond)) fixture { f ->
            f.relation = relation
            assertEquals(ObservedDescriptorForegroundResult.Unresolved(DescriptorUnresolvedReason.OwnershipUnresolved), f.owner().admit(f.token))
            assertEquals(1, f.proofCalls); assertEquals(0L, f.count("game_identity")); assertEquals(0L, f.count("descriptor_batch_item"))
            assertEquals(if (relation == RootScopeRelation.Unknown) 0L else 1L, f.count("root_scope_relation")); f.assertOwnersClosed()
        }
    }

    @Test fun readyActionOrProofScopeChangedDuringProviderWorkCannotCommitContent() = runBlocking {
        for (mode in 0..1) fixture { f ->
            if (mode == 0) f.beforeReturn = { request -> if (request.receipt.rootId == "b") f.sql("UPDATE scan_action SET actionRevision=actionRevision+1") }
            else f.beforeProof = { f.sql("UPDATE library_root SET availabilityRevision=availabilityRevision+1 WHERE rootId='b'") }
            refused(f.owner().admit(f.token)); assertEquals(0L, f.count("game_identity")); assertEquals(0L, f.count("descriptor_batch_item")); f.assertOwnersClosed()
        }
    }

    @Test fun ignoredItemWriteRollsBackContentButRetainsIndependentProofFact() = runBlocking {
        fixture { f ->
            f.sql("CREATE TRIGGER reject_foreground_item BEFORE INSERT ON descriptor_batch_item BEGIN SELECT RAISE(IGNORE); END")
            refused(f.owner().admit(f.token))
            for (table in listOf("game_identity", "reconciliation_outcome", "reconciliation_observed_scope", "descriptor_batch_item", "descriptor_reconciliation_provenance")) {
                assertEquals(table, 0L, f.count(table))
            }
            assertEquals(1L, f.count("root_scope_relation")); assertEquals(DescriptorBatchResult.Found(f.token.batch), f.progress.read(f.action.actionId, "a"))
            f.assertOwnersClosed()
        }
    }

    @Test fun closeAndConcurrentAttemptCancelOwnedCallWithoutReplay() = runBlocking {
        fixture { f ->
            val reached = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            f.beforeReturn = { request -> if (request.receipt.rootId == "b") { reached.complete(Unit); release.await() } }
            val owner = f.owner()
            val pending = async { owner.admit(f.token) }
            reached.await()
            assertEquals(ObservedDescriptorForegroundResult.Busy, owner.admit(f.token))
            owner.close()
            assertEquals(ObservedDescriptorForegroundResult.Cancelled, pending.await())
            release.complete(Unit)
            assertEquals(ObservedDescriptorForegroundResult.Closed, owner.admit(f.token))
            assertEquals(0L, f.count("game_identity")); assertEquals(0L, f.count("descriptor_batch_item")); f.assertOwnersClosed()
        }
    }

    private fun recorded(result: ObservedDescriptorForegroundResult): DescriptorBatchResult {
        assertTrue(result.toString(), result is ObservedDescriptorForegroundResult.Finished)
        val batch = (result as ObservedDescriptorForegroundResult.Finished).result
        assertTrue(batch.toString(), batch is ObservedDescriptorBatchResult.Progress)
        return (batch as ObservedDescriptorBatchResult.Progress).value
    }
    private fun refused(result: ObservedDescriptorForegroundResult) {
        if (result is ObservedDescriptorForegroundResult.Finished && result.result is ObservedDescriptorBatchResult.Progress) {
            assertTrue(result.toString(), result.result.value !is DescriptorBatchResult.Recorded && result.result.value !is DescriptorBatchResult.AlreadyRecorded)
        } else assertTrue(result.toString(), result !is ObservedDescriptorForegroundResult.Finished || result.result is ObservedDescriptorBatchResult.AdmissionRefused)
    }

    private inner class Fixture(val store: DurableStore, val action: ScanActionSnapshot, val receipts: List<ScanPublicationReceipt>,
        val progress: DescriptorBatchProgress, val token: DescriptorBatchToken) {
        val calls = mutableListOf<String>()
        val owners = mutableListOf<ActionDocumentDiscovery>()
        var proofCalls = 0
        var relation = RootScopeRelation.Equal
        var beforeReturn: suspend (DescriptorReaderAndroidAuthorityRequest) -> Unit = {}
        var beforeProof: suspend () -> Unit = {}
        var transform: (DescriptorReaderAndroidAuthorityRequest, DescriptorReaderForegroundBoundRead) -> DescriptorReaderForegroundBoundRead = { _, value -> value }
        suspend fun owner(closeDiscovery: Boolean = false) = ObservedDescriptorForegroundAdmission.forTesting(store,
            DescriptorReaderForegroundBinding { request ->
                calls += "${request.receipt.rootId}:${request.descriptorDocumentId}"
                val rows = rows(request.receipt)
                val input = DescriptorReadRequest(request.receipt, request.descriptorDocumentId, ByteArray(0), rows)
                val parsed = DescriptorRelationshipReader.read(input.copy(bytes = bytes(request.descriptorDocumentId)))
                check(parsed is DescriptorRelationshipReadResult.Parsed)
                val result = transform(request, DescriptorReaderForegroundBoundRead(input, DescriptorReaderStreamBindingResult.ReaderResult(parsed)))
                beforeReturn(request); result
            }, RootScopeProofVerifier { _, _ -> proofCalls++; beforeProof(); relation to RootScopeProofKind.ProviderValidated },
            onDiscovery = { owners += it; if (closeDiscovery) it.close() })
        suspend fun sql(sql: String) { store.assetTransaction { execSQL(sql) } }
        suspend fun count(table: String) = store.assetTransaction { usePrepared("SELECT COUNT(*) FROM $table") { check(it.step()); it.getLong(0) } }
        suspend fun assertOwnersClosed() {
            val caller = currentCoroutineContext()
            for (owner in owners) assertEquals(ActionDocumentDiscoveryResult.Closed,
                store.assetTransaction { meta -> owner.validateCompletedInTransaction(this, meta, caller) })
        }
    }

    private suspend fun fixture(peers: Boolean = true, emptyRoots: Int = 0, test: suspend (Fixture) -> Unit) {
        val name = "persistence-test-foreground-observed-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try {
            val receipts = ((if (peers) listOf("a", "b") else listOf("a")) + (1..emptyRoots).map { "z$it" })
                .map { ScanPublicationReceipt(it, UUID.randomUUID(), 1, 1) }
            store.assetTransaction {
                for ((index, receipt) in receipts.withIndex()) {
                    val root = receipt.rootId; val generation = receipt.generationId
                    execSQL("INSERT INTO library_root VALUES ('$root',NULL,'content://fixture/tree/$root','available',1,'0','fixture','$root')")
                    execSQL("INSERT INTO scan_generation(generationId,rootId,rootAvailabilityRevision,state,attempt,cleanupRevision,rootGrantUri,rootAndroidProfile,rootProviderAuthority,rootTreeDocumentId) VALUES ('$generation','$root',1,'complete_staged',1,0,'content://fixture/tree/$root','0','fixture','$root')")
                    execSQL("INSERT INTO scan_publication_receipt VALUES ('$root','$generation',1,1)")
                    execSQL("INSERT INTO scan_admission_checkpoint(rootId,generationId,sequence,checkpointRevision,attemptsStarted,retryDelayMillis,phase,terminalReason) VALUES ('$root','$generation',${index + 1},1,1,0,'terminal','completed_frontier')")
                    execSQL("INSERT INTO scan_descriptor_observation_state VALUES ('$generation','available')")
                    for (row in if (root.startsWith("z")) emptyList() else rows(receipt)) {
                        execSQL("INSERT INTO scan_observation(generationId,documentId,parentDocumentId,mimeType,displayName,sizeBytes,lastModifiedMillis,flags) VALUES ('$generation','${row.documentId}','folder','application/octet-stream','${row.displayName}',${row.sizeBytes},${row.lastModifiedMillis},0)")
                        val grammar = DescriptorEligibility.grammarForDisplayName(row.displayName!!) ?: continue
                        val digest = descriptorObservationEvidenceDigest(row.documentId, row.parentDocumentId, row.mimeType, row.displayName, row.sizeBytes, row.lastModifiedMillis, row.flags)
                        execSQL("INSERT INTO scan_descriptor_observation VALUES ('$generation','${row.documentId}','$digest','${grammar.name}')")
                    }
                }
                execSQL("INSERT OR REPLACE INTO scan_admission_meta VALUES (1,${receipts.size + 1})")
            }
            val membership = ScanActionMembership.forStore(store)
            var action = (membership.begin(UUID.randomUUID()) as ScanActionMembershipResult.Found).action
            while (action.phase == "collecting") action = (membership.captureNext(action.actionId, action.revision) as ScanActionMembershipResult.Found).action
            store.assetTransaction {
                for (receipt in receipts) execSQL("UPDATE scan_action_root SET phase='completed',requestedGenerationId='${receipt.generationId}',receiptRevision=1 WHERE actionId='${action.actionId}' AND rootId='${receipt.rootId}'")
            }
            action = (ScanActionProgress.forStore(store).barrier(action.actionId, action.revision) as ScanActionProgressResult.Barrier).action
            val progress = DescriptorBatchProgress.forStore(store)
            val batch = (progress.start(action, receipts.first()) as DescriptorBatchResult.Found).batch
            val token = (progress.next(batch) as DescriptorBatchResult.Next).token
            test(Fixture(store, action, receipts, progress, token))
        } finally { store.close(); deleteTestDatabase(context, name) }
    }

    private fun bytes(id: String) = (if (id == "0-playlist") "game.cue\n"
        else "FILE \"game.bin\" BINARY\n  TRACK 01 AUDIO\n    INDEX 01 00:00:00\n").toByteArray()
    private fun rows(receipt: ScanPublicationReceipt): List<ScanObservationRow> {
        val cue = ScanObservationRow(receipt.generationId.toString(), "cue", "folder", "application/octet-stream", "game.cue", bytes("cue").size.toLong(), 7, 0)
        return listOf(cue.copy(documentId = "0-playlist", displayName = "game.m3u", sizeBytes = bytes("0-playlist").size.toLong()), cue,
            cue.copy(documentId = "bin", displayName = "game.bin", sizeBytes = 4096, lastModifiedMillis = 9))
    }
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
}
