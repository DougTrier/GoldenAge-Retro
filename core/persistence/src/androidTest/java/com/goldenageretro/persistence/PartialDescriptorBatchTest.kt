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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PartialDescriptorBatchTest {
    @Test fun oneCompletedRootReportsItsActualPartialAdmissionResult() = runBlocking {
        fixture("failed","other") { f ->
            val work=DescriptorRootBatch.forStore(f.store,f.binding(),f.verifier())
            val result=work.run(f.action,f.receipts.first())
            assertTrue("Expected exhausted observed admission, got $result",result is DescriptorRootBatchResult.Completed)
            val completed=result as DescriptorRootBatchResult.Completed
            assertEquals(1L,completed.admitted); assertEquals(0L,completed.unresolved)
        }
    }

    @Test fun independentCompletedDescriptorsAdmitBesideFailedAndUnavailableRoots() = runBlocking {
        for(phase in listOf("failed","unavailable")) fixture(phase,"other",documents=2) { f ->
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.run())
            assertEquals(2L,f.count("descriptor_batch_item","resultKind='Admitted'"))
            assertEquals(2L,f.count("reconciliation_outcome","evidenceVersion=2"))
            assertEquals(1,f.readRoots.toSet().size); assertEquals(setOf(root(0)),f.readRoots.toSet())
            assertEquals(0,f.proofCalls); assertEquals("partial",f.currentAction().phase)
            assertEquals(0L,f.count("library_projection_head"))
            f.assertCurrentCandidates(2)
        }
    }

    @Test fun sameOrUnknownIncompletePeerProducesOnlyFiniteUnresolvedItems() = runBlocking {
        for(phase in listOf("failed","unavailable")) for(domain in listOf("same","unknown")) fixture(phase,domain,documents=3) { f ->
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.run())
            assertEquals(3L,f.count("descriptor_batch_item","resultKind='Unresolved' AND reason='OwnershipUnresolved'"))
            assertEquals(0L,f.count("game_identity")); assertEquals(0L,f.count("reconciliation_outcome"))
            assertEquals(0,f.proofCalls); assertEquals(setOf(root(0)),f.readRoots.toSet())
        }
    }

    @Test fun incompleteDescriptorDiscoveryCannotSupplyCompletedOwnership() = runBlocking {
        fixture("failed","same") { f ->
            val source=ActionDocumentDiscovery.forStore(f.store)
            assertEquals(ActionDocumentDiscoveryResult.IncompleteScope,source.begin(f.action,f.receipts.first(),"d000"))
            val caller=currentCoroutineContext()
            assertEquals(ActionDocumentDiscoveryResult.Closed,f.store.assetTransaction { meta ->
                source.validateCompletedInTransaction(this,meta,caller)
            })
            assertFalse(source.retainsSourcePreparationEvidence()); source.close()
            assertEquals(0L,f.count("game_identity"))
        }
    }

    @Test fun independentScopeAccountsForMoreThanTwoRootPages() = runBlocking {
        fixture("unavailable","other",incompleteRoots=256) { f ->
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.run())
            assertEquals(1L,f.count("descriptor_batch_item","resultKind='Admitted'"))
            assertEquals(listOf(root(0)),f.readRoots)
        }
    }

    @Test fun completedOverlappingPeersKeepQualifiedOwnershipInsidePartialAction() = runBlocking {
        fixture("unavailable","other",completedRoots=2) { f ->
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.run())
            assertEquals(1L,f.count("descriptor_batch_item","resultKind='Admitted'"))
            assertEquals(1L,f.count("descriptor_batch_item","reason='OwnershipUnresolved'"))
            assertEquals(1L,f.count("game_identity")); assertEquals(1,f.proofCalls)
            f.assertCurrentCandidates(1)
            assertEquals(setOf(root(0),root(1)),f.readRoots.toSet())
            val preparation=LibraryPreparationCoordinator.forStore(f.store,RootScopeProofVerifier { _, _ -> error("Reuse actual current proof") })
            assertEquals(LibraryScanStatus.PreparationFinished,preparation.run(f.action))
            val state=f.store.assetTransaction { requireNotNull(LibraryPreparationQueries.read(this,f.action.actionId)) }
            assertEquals(3L,state.completedRootCount); assertEquals(4L,state.boundCount); assertEquals(0L,state.unresolvedCount)
        }
    }

    @Test fun actualNamespaceChangeDuringReadCannotBeAcknowledged() = runBlocking {
        fixture("failed","other") { f ->
            f.beforeRead={ f.sql("UPDATE library_root SET androidProfile='profile' WHERE rootId='${root(1)}'") }
            assertEquals(LibraryScanStatus.Failed,f.run())
            assertEquals(0L,f.count("descriptor_batch_item")); assertEquals(0L,f.count("game_identity"))
        }
    }

    @Test fun closedOriginalDiscoveryCannotAdmitEvenIndependentPartialEvidence() = runBlocking {
        fixture("failed","other") { f ->
            val batch=DescriptorRootBatch.forTesting(f.store) {
                ObservedDescriptorForegroundAdmission.forTesting(f.store,f.binding(),f.verifier()) { it.close() }
            }
            assertEquals(DescriptorRootBatchResult.AttemptStopped(ObservedDescriptorForegroundResult.Changed),batch.run(f.action,f.receipts.first()))
            assertEquals(0L,f.count("descriptor_batch_item")); assertEquals(0L,f.count("game_identity"))
        }
    }

    @Test fun ignoredPartialAcknowledgmentRollsBackTheActualObservedCandidate() = runBlocking {
        fixture("failed","other") { f ->
            f.sql("CREATE TEMP TRIGGER ignore_partial_item BEFORE INSERT ON descriptor_batch_item BEGIN SELECT RAISE(IGNORE); END")
            assertEquals(LibraryScanStatus.Failed,f.run())
            assertEquals(0L,f.count("game_identity")); assertEquals(0L,f.count("reconciliation_outcome"))
            assertEquals(0L,f.count("descriptor_batch_item")); assertEquals(0L,f.count("descriptor_batch_root","afterDocumentId IS NOT NULL"))
        }
    }

    @Test fun explicitReopenOfExhaustedPartialActionDoesNoMoreReads() = runBlocking {
        fixture("unavailable","other",documents=3) { f ->
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.run()); val reads=f.readRoots.size
            f.assertCurrentCandidates(3)
            f.reopen()
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.run())
            assertEquals(reads,f.readRoots.size); assertEquals(3L,f.count("descriptor_batch_item"))
            f.assertCurrentCandidates(3)
        }
    }

    @Test fun partialCurrentOutcomeRequiresItsActualPhaseAndIncompleteMembership() = runBlocking {
        fixture("failed","other") { f ->
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.run())
            f.assertCurrentCandidates(1)
            val id=f.store.assetTransaction {
                usePrepared("SELECT candidateGameId FROM reconciliation_outcome") { check(it.step()); UUID.fromString(it.getText(0)) }
            }
            f.sql("UPDATE scan_action SET phase='ready' WHERE actionId='${f.action.actionId}'")
            assertEquals(CurrentReconciliationOutcomeResult.EvidenceIneligible,f.store.currentReconciliationOutcomes().read(id))
            f.sql("UPDATE scan_action SET phase='partial' WHERE actionId='${f.action.actionId}'")
            f.assertCurrentCandidates(1)
            f.sql("DELETE FROM scan_action_root WHERE actionId='${f.action.actionId}' AND rootId='${root(1)}'")
            assertEquals(CurrentReconciliationOutcomeResult.EvidenceIneligible,f.store.currentReconciliationOutcomes().read(id))
            assertEquals(DescriptorProjectionReadResult.Refused(CurrentReconciliationOutcomeResult.EvidenceIneligible),
                f.store.currentReconciliationOutcomes().readProjection(id))
            assertEquals(1L,f.count("reconciliation_outcome"))
        }
    }

    @Test fun allUnavailableActionFinishesDescriptorWorkWithoutInventedReceipts() = runBlocking {
        fixture("unavailable","unknown",completedRoots=0,incompleteRoots=129) { f ->
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.run())
            assertTrue(f.readRoots.isEmpty()); assertEquals(0L,f.count("descriptor_batch_root"))
            assertEquals(0L,f.count("reconciliation_outcome")); assertEquals("partial",f.currentAction().phase)
        }
    }

    private inner class Fixture(var store: DurableStore, val name: String, val action: ScanActionSnapshot,
        val receipts: List<ScanPublicationReceipt>, val rows: Map<String,List<ScanObservationRow>>) {
        val readRoots=mutableListOf<String>()
        var proofCalls=0
        var beforeRead: suspend () -> Unit = {}
        fun binding()=DescriptorReaderForegroundBinding { request ->
            check(request.receipt in receipts); readRoots+=request.receipt.rootId; beforeRead()
            val input=DescriptorReadRequest(request.receipt,request.descriptorDocumentId,ByteArray(0),requireNotNull(rows[request.receipt.rootId]))
            DescriptorReaderForegroundBoundRead(input,DescriptorReaderStreamBindingResult.ReaderResult(DescriptorRelationshipReader.read(input.copy(bytes=DATA))))
        }
        fun verifier()=RootScopeProofVerifier { _, _ ->
            check(receipts.size==2); proofCalls++
            RootScopeRelation.Equal to RootScopeProofKind.ProviderValidated
        }
        suspend fun run(): LibraryScanStatus {
            val work=DescriptorActionBatch.forStore(store,binding(),verifier())
            return try { work.run(action) } finally { work.close() }
        }
        suspend fun sql(value: String) { store.assetTransaction { execSQL(value) } }
        suspend fun count(table: String, where: String="1")=store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM $table WHERE $where") { check(it.step()); it.getLong(0) }
        }
        suspend fun currentAction()=(ScanActionMembership.forStore(store).read(action.actionId) as ScanActionMembershipResult.Found).action
        suspend fun assertCurrentCandidates(expected: Int) {
            val ids=store.assetTransaction {
                usePrepared("SELECT candidateGameId FROM reconciliation_outcome ORDER BY candidateGameId") { row ->
                    buildList { while(row.step()) add(UUID.fromString(row.getText(0))) }
                }
            }
            assertEquals(expected,ids.size)
            val reads=readRoots.size
            for(id in ids) {
                val current=store.currentReconciliationOutcomes().read(id)
                assertTrue("Current partial candidate $id: $current",current is CurrentReconciliationOutcomeResult.Ready)
                val projection=store.currentReconciliationOutcomes().readProjection(id)
                assertTrue("Partial candidate projection $id: $projection",projection is DescriptorProjectionReadResult.Ready)
                assertEquals(id,(projection as DescriptorProjectionReadResult.Ready).outcome.candidateGameId)
            }
            assertEquals(reads,readRoots.size)
        }
        suspend fun reopen() { store.close(); store=DurableStore.open(InstrumentationRegistry.getInstrumentation().targetContext,name) }
    }

    /** Controlled completed source facts plus actual captured terminal membership; only the reader boundary is fake. */
    private suspend fun fixture(phase: String, domain: String, completedRoots: Int=1, incompleteRoots: Int=1,
        documents: Int=1, test: suspend (Fixture) -> Unit) {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="persistence-test-partial-descriptor-${UUID.randomUUID()}.db"
        val store=DurableStore.open(context,name)
        val receipts=(0 until completedRoots).map { ScanPublicationReceipt(root(it),UUID.randomUUID(),1,1) }
        val rows=receipts.associate { r -> r.rootId to ((0 until documents).map { index ->
            val id="d${index.toString().padStart(3,'0')}"
            ScanObservationRow(r.generationId.toString(),id,"folder","application/octet-stream","$id.m3u",DATA.size.toLong(),1,0)
        }+ScanObservationRow(r.generationId.toString(),"bin","folder","application/octet-stream","game.bin",4096,1,0)) }
        var fixture: Fixture?=null
        try {
            store.assetTransaction {
                repeat(completedRoots+incompleteRoots) { index ->
                    val id=root(index); val complete=index<completedRoots
                    val availability=if(complete || phase=="failed") "available" else "unavailable"
                    val profile=if(!complete && domain=="unknown") "NULL" else if(!complete && domain=="other") "'other'" else "'profile'"
                    val authority=if(!complete && domain=="unknown") "NULL" else "'fixture'"
                    execSQL("INSERT INTO library_root VALUES ('$id',NULL,'content://fixture/tree/$id','$availability',1,$profile,$authority,'$id')")
                }
                for((index,receipt) in receipts.withIndex()) {
                    val id=receipt.rootId; val gen=receipt.generationId
                    execSQL("INSERT INTO scan_generation(generationId,rootId,rootAvailabilityRevision,state,attempt,cleanupRevision,rootGrantUri,rootAndroidProfile,rootProviderAuthority,rootTreeDocumentId) " +
                        "VALUES ('$gen','$id',1,'complete_staged',1,0,'content://fixture/tree/$id','profile','fixture','$id')")
                    execSQL("INSERT INTO scan_publication_receipt VALUES ('$id','$gen',1,1)")
                    execSQL("INSERT INTO scan_admission_checkpoint(rootId,generationId,sequence,checkpointRevision,attemptsStarted,retryDelayMillis,phase,terminalReason) " +
                        "VALUES ('$id','$gen',${index+1},1,1,0,'terminal','completed_frontier')")
                    execSQL("INSERT INTO scan_descriptor_observation_state VALUES ('$gen','available')")
                    for(row in requireNotNull(rows[id])) {
                        execSQL("INSERT INTO scan_observation(generationId,documentId,parentDocumentId,mimeType,displayName,sizeBytes,lastModifiedMillis,flags) " +
                            "VALUES ('$gen','${row.documentId}','folder','application/octet-stream','${row.displayName}',${row.sizeBytes},1,0)")
                        val grammar=DescriptorEligibility.grammarForDisplayName(requireNotNull(row.displayName)) ?: continue
                        val digest=descriptorObservationEvidenceDigest(row.documentId,row.parentDocumentId,row.mimeType,row.displayName,row.sizeBytes,1,0)
                        execSQL("INSERT INTO scan_descriptor_observation VALUES ('$gen','${row.documentId}','$digest','${grammar.name}')")
                    }
                }
                execSQL("INSERT OR REPLACE INTO scan_admission_meta VALUES (1,${completedRoots+incompleteRoots+1})")
            }
            val membership=ScanActionMembership.forStore(store)
            var action=(membership.begin(UUID.randomUUID()) as ScanActionMembershipResult.Found).action
            while(action.phase=="collecting") action=(membership.captureNext(action.actionId,action.revision) as ScanActionMembershipResult.Found).action
            store.assetTransaction {
                repeat(completedRoots+incompleteRoots) { index ->
                    val complete=index<completedRoots
                    val generation=if(complete) "'${receipts[index].generationId}'" else if(phase=="failed") "'${UUID.randomUUID()}'" else "NULL"
                    execSQL("UPDATE scan_action_root SET phase='${if(complete) "completed" else phase}',requestedGenerationId=$generation," +
                        "receiptRevision=${if(complete) "1" else "NULL"} WHERE rootId='${root(index)}'")
                }
            }
            action=(ScanActionProgress.forStore(store).barrier(action.actionId,action.revision) as ScanActionProgressResult.Barrier).action
            assertEquals("partial",action.phase)
            fixture=Fixture(store,name,action,receipts,rows); test(fixture)
        } finally { (fixture?.store ?: store).close(); deleteTestDatabase(context,name) }
    }

    companion object {
        private fun root(index: Int)="root-${index.toString().padStart(5,'0')}"
        private val DATA="game.bin\n".toByteArray()
    }
}
