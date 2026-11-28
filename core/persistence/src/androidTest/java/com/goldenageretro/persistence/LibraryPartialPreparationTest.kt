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
class LibraryPartialPreparationTest {
    @Test fun independentCompletedRootsBindAlongsideFailedOrUnavailableScopes() = runBlocking {
        for(phase in listOf("failed","unavailable")) for(domain in listOf("profile","authority")) fixture(phase,domain) { f ->
            assertEquals(LibraryScanStatus.PreparationFinished,f.run())
            val state=f.state()
            assertEquals(2L,state.capturedRootCount); assertEquals(2L,state.completedRootCount)
            assertEquals(1L,state.observationCount); assertEquals(1L,state.boundCount); assertEquals(0L,state.unresolvedCount)
            assertEquals(1L,f.count("game_identity")); assertEquals(0L,f.count("library_preparation_proof"))
            assertEquals(0L,f.count("library_preparation_item","rootId='root-00001'"))
        }
    }

    @Test fun sameOrUnknownIncompleteNamespaceIsReviewWithoutIdentityOrProof() = runBlocking {
        for(phase in listOf("failed","unavailable")) for(domain in listOf("same","unknown")) fixture(phase,domain) { f ->
            assertEquals(LibraryScanStatus.PreparationFinished,f.run())
            val state=f.state()
            assertEquals(2L,state.completedRootCount); assertEquals(1L,state.unresolvedCount); assertEquals(0L,state.boundCount)
            assertEquals(0L,f.count("game_identity")); assertEquals(0L,f.count("library_preparation_proof_claim"))
            assertEquals(1L,f.count("library_preparation_item","kind='unresolved' AND reason='OwnershipUnresolved'"))
        }
    }

    @Test fun allIncompleteRootsTraverseMultiplePagesWithoutInventedItems() = runBlocking {
        fixture("unavailable","unknown",257,false) { f ->
            assertEquals(LibraryScanStatus.PreparationFinished,f.run())
            val state=f.state()
            assertEquals(257L,state.capturedRootCount); assertEquals(257L,state.completedRootCount)
            assertEquals(0L,state.observationCount); assertEquals(0L,f.count("library_preparation_item"))
            assertEquals(0L,f.count("game_identity"))
        }
    }

    @Test fun missingCapturedRootsIncludingLookaheadNeverBecomeNegativeCoverage() = runBlocking {
        for(index in listOf(0,127,128,256)) fixture("unavailable","profile",257) { f ->
            f.sql("DELETE FROM scan_action_root WHERE rootId='${root(index)}'")
            assertEquals(LibraryScanStatus.StoreChanged,f.run())
            assertEquals(0L,f.count("game_identity"))
        }
    }

    @Test fun malformedAndNonterminalIncompleteMembersCannotBeSkipped() = runBlocking {
        val mutations=listOf("phase='requested'","requestedGenerationId=NULL","receiptRevision=1",
            "availabilityRevision=1.5","phase='unknown'","requestedGenerationId='not-a-uuid'")
        for(mutation in mutations) fixture("failed","profile") { f ->
            f.sql("UPDATE scan_action_root SET $mutation WHERE rootId='root-00001'")
            assertEquals(LibraryScanStatus.StoreChanged,f.run())
            assertEquals(0L,f.count("game_identity"))
        }
    }

    @Test fun failedGenerationRequiresActualTerminalFailureWhenItExists() = runBlocking {
        for(reason in listOf<String?>(null,"completed_frontier","provider_unavailable")) fixture("failed","profile") { f ->
            val id=f.failedGeneration
            f.sql("INSERT INTO scan_generation(generationId,rootId,rootAvailabilityRevision,state,attempt,cleanupRevision) " +
                "VALUES ('$id','root-00001',1,'staging',1,0)")
            if(reason!=null) f.sql("INSERT INTO scan_admission_checkpoint(rootId,generationId,sequence,checkpointRevision," +
                "attemptsStarted,retryDelayMillis,phase,terminalReason) VALUES ('root-00001','$id',2,1,1,0,'terminal','$reason')")
            val result=f.run()
            assertEquals(if(reason=="provider_unavailable") LibraryScanStatus.PreparationFinished else LibraryScanStatus.StoreChanged,result)
            assertEquals(if(reason=="provider_unavailable") 1L else 0L,f.count("game_identity"))
        }
    }

    @Test fun incompleteWitnessCannotBeConsumedAsOwnershipOrAfterClose() = runBlocking {
        fixture("failed","same") { f ->
            val source=f.discovery()
            assertTrue(source.retainsPreparationEvidence()); assertFalse(source.retainsCompletion())
            assertEquals(SourceObservationOwnershipResult.SourceRefused(ActionDocumentDiscoveryResult.Closed),
                SourceObservationOwnership.forStore(f.store).read(source))
            assertTrue(f.validate(source) is SourcePreparationEvidence.IncompleteScope)
            source.close()
            assertEquals(SourcePreparationEvidence.Refused(ActionDocumentDiscoveryResult.Closed),f.validate(source))
        }
    }

    @Test fun incompleteWitnessRechecksEverySourceEpochAndStoreOwner() = runBlocking {
        val changes=listOf("UPDATE scan_action SET actionRevision=actionRevision+1",
            "UPDATE library_root SET availabilityRevision=availabilityRevision+1 WHERE rootId='root-00001'",
            "UPDATE scan_observation SET sizeBytes=99", "UPDATE store_meta SET generation='${UUID.randomUUID()}'")
        for(sql in changes) fixture("failed","same") { f ->
            val source=f.discovery(); f.sql(sql)
            val expected=when {
                sql.startsWith("UPDATE store_meta") -> ActionDocumentDiscoveryResult.StoreChanged
                sql.startsWith("UPDATE library_root") -> ActionDocumentDiscoveryResult.RegistryChanged
                else -> ActionDocumentDiscoveryResult.Changed
            }
            assertEquals(SourcePreparationEvidence.Refused(expected),f.validate(source))
            assertFalse(source.retainsPreparationEvidence())
        }
    }

    @Test fun closingPrivateWitnessDuringResolutionRollsBackAndLeavesCursor() = runBlocking {
        fixture("failed","same") { f ->
            lateinit var source: SourceObservationDiscovery
            val owner=LibraryPreparationProgress.forTesting(f.store,checkpoint={ _, point -> if(point=="decision") source.close() })
            val state=f.observations(owner); source=f.discovery()
            val before=f.clock()
            assertEquals(LibraryPreparationResult.PreparationSourceRefused(ActionDocumentDiscoveryResult.Closed),
                owner.resolve(f.action.actionId,UUID.fromString(state.attemptId),state.preparationRevision,source))
            assertEquals(state,f.state()); assertEquals(before,f.clock()); assertEquals(0L,f.count("library_preparation_item"))
            owner.close()
        }
    }

    @Test fun lateRootWriteRollsBackBeforeAcknowledgingUnresolvedItem() = runBlocking {
        fixture("failed","same") { f ->
            val owner=LibraryPreparationProgress.forTesting(f.store,checkpoint={ db,point ->
                if(point=="decision") db.execSQL("UPDATE library_root SET availabilityRevision=2 WHERE rootId='root-00001'")
            })
            val state=f.observations(owner); val source=f.discovery(); val before=f.clock()
            assertEquals(LibraryPreparationResult.Changed,
                owner.resolve(f.action.actionId,UUID.fromString(state.attemptId),state.preparationRevision,source))
            assertEquals(state,f.state()); assertEquals(before,f.clock()); assertEquals(0L,f.count("library_preparation_item"))
            source.close(); owner.close()
        }
    }

    @Test fun skippedRootProgressSurvivesReopenAndChangedScopeRefusesResume() = runBlocking {
        fixture("unavailable","unknown",3,false) { f ->
            val owner=LibraryPreparationProgress.forStore(f.store)
            var state=(owner.begin(f.action.actionId) as LibraryPreparationResult.Found).state
            repeat(2) { state=(owner.advance(f.action.actionId,UUID.fromString(state.attemptId),state.preparationRevision) as LibraryPreparationResult.Found).state }
            assertEquals(1L,state.completedRootCount); owner.close(); f.reopen()
            assertEquals(LibraryScanStatus.PreparationFinished,f.run()); assertEquals(3L,f.state().completedRootCount)
        }
        fixture("unavailable","unknown",3,false) { f ->
            val owner=LibraryPreparationProgress.forStore(f.store)
            val state=(owner.begin(f.action.actionId) as LibraryPreparationResult.Found).state
            f.sql("UPDATE library_root SET availabilityRevision=2 WHERE rootId='root-00001'")
            assertEquals(LibraryPreparationResult.Changed,owner.advance(f.action.actionId,UUID.fromString(state.attemptId),state.preparationRevision))
            assertEquals(state,f.state()); owner.close()
        }
    }

    @Test fun partialPreparationDoesNotBypassLegacyPublicationGate() = runBlocking {
        fixture("failed","profile") { f ->
            assertEquals(LibraryScanStatus.PreparationFinished,f.run())
            val publisher=LibraryProjectionProgress.forTesting(f.store,projectionVersion=1)
            assertEquals(LibraryProjectionResult.Ineligible,publisher.begin(f.action.actionId))
            publisher.close(); assertEquals(0L,f.count("library_projection_head"))
        }
    }

    private inner class Fixture(var store: DurableStore, val name: String, val action: ScanActionSnapshot,
        val receipt: ScanPublicationReceipt, val failedGeneration: UUID) {
        suspend fun run()=LibraryPreparationCoordinator.forStore(store,RootScopeProofVerifier { _, _ -> error("No provider authority for incomplete scopes") }).run(action)
        suspend fun state()=store.assetTransaction { requireNotNull(LibraryPreparationQueries.read(this,action.actionId)) }
        suspend fun sql(value: String) { store.assetTransaction { execSQL(value) } }
        suspend fun count(table: String, where: String="1")=store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM $table WHERE $where") { check(it.step()); it.getLong(0) }
        }
        suspend fun clock()=store.assetTransaction { ProjectionEvidenceEpoch.current(this) }
        suspend fun discovery(): SourceObservationDiscovery {
            val source=SourceObservationDiscovery.forStore(store)
            assertEquals(ActionDocumentDiscoveryResult.IncompleteScope,source.begin(action,receipt,"opaque:source"))
            return source
        }
        suspend fun validate(source: SourceObservationDiscovery): SourcePreparationEvidence {
            val caller=currentCoroutineContext()
            return store.assetTransaction { meta -> source.validatePreparationInTransaction(this,meta,caller) }
        }
        suspend fun observations(owner: LibraryPreparationProgress): LibraryPreparationRow {
            var state=(owner.begin(action.actionId) as LibraryPreparationResult.Found).state
            while(state.phase!="observations") state=(owner.advance(action.actionId,UUID.fromString(state.attemptId),state.preparationRevision) as LibraryPreparationResult.Found).state
            return state
        }
        suspend fun reopen() { store.close(); store=DurableStore.open(InstrumentationRegistry.getInstrumentation().targetContext,name) }
    }

    /** Controlled completed and terminal action facts; no failed generation supplies source observations. */
    private suspend fun fixture(phase: String, domain: String, roots: Int=2, completed: Boolean=true, test: suspend (Fixture) -> Unit) {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="persistence-test-partial-preparation-${UUID.randomUUID()}.db"
        val store=DurableStore.open(context,name)
        val receipt=ScanPublicationReceipt(root(0),UUID.randomUUID(),1,1)
        val failed=UUID.randomUUID()
        var fixture: Fixture?=null
        try {
            store.assetTransaction {
                repeat(roots) { index ->
                    val id=root(index); val isComplete=completed && index==0
                    val availability=if(isComplete || phase=="failed") "available" else "unavailable"
                    val profile=if(!isComplete && domain=="unknown") "NULL" else if(!isComplete && domain=="profile") "'other'" else "'profile'"
                    val authority=if(!isComplete && domain=="unknown") "NULL" else if(!isComplete && domain=="authority") "'other'" else "'fixture'"
                    execSQL("INSERT INTO library_root VALUES ('$id',NULL,'content://fixture/tree/$id','$availability',1,$profile,$authority,'$id')")
                }
                if(completed) {
                    val id=receipt.rootId; val gen=receipt.generationId
                    execSQL("INSERT INTO scan_generation(generationId,rootId,rootAvailabilityRevision,state,attempt,cleanupRevision,rootGrantUri,rootAndroidProfile,rootProviderAuthority,rootTreeDocumentId) " +
                        "VALUES ('$gen','$id',1,'complete_staged',1,0,'content://fixture/tree/$id','profile','fixture','$id')")
                    execSQL("INSERT INTO scan_publication_receipt VALUES ('$id','$gen',1,1)")
                    execSQL("INSERT INTO scan_admission_checkpoint(rootId,generationId,sequence,checkpointRevision,attemptsStarted,retryDelayMillis,phase,terminalReason) " +
                        "VALUES ('$id','$gen',1,1,1,0,'terminal','completed_frontier')")
                    execSQL("INSERT INTO scan_descriptor_observation_state VALUES ('$gen','available')")
                    execSQL("INSERT INTO scan_observation(generationId,documentId,parentDocumentId,mimeType,displayName,sizeBytes,lastModifiedMillis,flags) " +
                        "VALUES ('$gen','opaque:source','$id','application/octet-stream','game.rom',24,99,0)")
                }
                execSQL("INSERT OR REPLACE INTO scan_admission_meta VALUES (1,${roots+1})")
            }
            val membership=ScanActionMembership.forStore(store)
            var action=(membership.begin(UUID.randomUUID()) as ScanActionMembershipResult.Found).action
            while(action.phase=="collecting") action=(membership.captureNext(action.actionId,action.revision) as ScanActionMembershipResult.Found).action
            store.assetTransaction {
                repeat(roots) { index ->
                    val complete=completed && index==0
                    val status=if(complete) "completed" else phase
                    val generation=if(complete) "'${receipt.generationId}'" else if(phase=="failed") "'$failed'" else "NULL"
                    execSQL("UPDATE scan_action_root SET phase='$status',requestedGenerationId=$generation,receiptRevision=${if(complete) "1" else "NULL"} WHERE rootId='${root(index)}'")
                }
            }
            action=(ScanActionProgress.forStore(store).barrier(action.actionId,action.revision) as ScanActionProgressResult.Barrier).action
            assertEquals("partial",action.phase)
            fixture=Fixture(store,name,action,receipt,failed); test(fixture)
        } finally { (fixture?.store ?: store).close(); deleteTestDatabase(context,name) }
    }

    companion object { private fun root(index: Int)="root-${index.toString().padStart(5,'0')}" }
}
