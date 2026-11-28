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
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryPreparationDecisionTest {
    @Test fun singleRootDecisionIsReadOnlyAndOriginalDiscoveryCanBind() = runBlocking {
        fixture(1) { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner); val source=source(f,s)
            val queries=f.queries.get(); val opens=f.opens.get()
            val decision=resolve(owner,s,source) as LibraryPreparationResult.NeedsBinding
            assertEquals(s,decision.state); assertEquals(s.currentRootId,decision.receipt.rootId)
            assertEquals(s.evidenceRevision,epoch(f)); assertEquals(0L,f.count("library_preparation_item","kind='unresolved'"))
            assertEquals(1L,found(owner.bind(id(s.actionId),id(s.attemptId),s.preparationRevision,source)).boundCount)
            assertEquals(queries,f.queries.get()); assertEquals(opens,f.opens.get())
        }
    }

    @Test fun missingProofCannotSkipButCompletedUnknownCommitsUnresolvedAndCursorTogether() = runBlocking {
        fixture(2) { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner)
            val needed=resolve(owner,s,source(f,s)) as LibraryPreparationResult.NeedsProof
            assertEquals(root(0),needed.firstRootId); assertEquals(root(1),needed.secondRootId)
            assertEquals(s.evidenceRevision,epoch(f)); assertEquals(0L,f.count("library_preparation_item","kind='unresolved'"))
            val proof=owner.prove(id(s.actionId),id(s.attemptId),s.preparationRevision,source(f,s),needed.firstRootId,needed.secondRootId,
                RootScopeProofVerifier { _,_ -> RootScopeRelation.Unknown to RootScopeProofKind.Unsupported }) as LibraryPreparationResult.ProofChecked
            val done=found(resolve(owner,proof.state,source(f,proof.state)))
            assertEquals(proof.state.evidenceRevision+2,done.evidenceRevision)
            assertEquals(proof.state.observationCount+1,done.observationCount); assertEquals(1L,done.unresolvedCount)
            assertUnresolved(f,done,"OwnershipUnresolved"); assertEquals(0L,f.count("game_identity"))
            assertEquals(LibraryPreparationResult.Changed,resolve(owner,proof.state,source(f,done)))
        }
    }

    @Test fun readyChildOwnerDoesNotRequireUnrelatedPeerProofs() = runBlocking {
        for(count in listOf(3,17)) fixture(count) { f ->
            val chosen=root(count-1)
            for(index in 0 until count) if(index!=count-1) {
                assertTrue(f.store.rootScopeRelations().record(root(index),chosen,RootScopeRelation.FirstContainsSecond,
                    RootScopeProofKind.ProviderValidated,null) is RootScopeRelationResult.Recorded)
            }
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner)
            val decision=resolve(owner,s,source(f,s)) as LibraryPreparationResult.NeedsBinding
            assertEquals(chosen,decision.receipt.rootId); assertEquals(s.evidenceRevision,epoch(f))
            assertEquals(count-1L,f.count("root_scope_relation")); assertEquals(0L,f.count("library_preparation_proof"))
            val bound=found(owner.bind(id(s.actionId),id(s.attemptId),s.preparationRevision,source(f,s,decision.receipt)))
            assertEquals(1L,bound.boundCount); assertEquals(1L,f.count("game_identity"))
        }
    }

    @Test fun qualifiedDisjointAndConflictingMetadataAreDistinctDerivedReasons() = runBlocking {
        for(conflict in listOf(false,true)) fixture(2) { f ->
            if(conflict) conflict(f) else f.store.rootScopeRelations().record(root(0),root(1),RootScopeRelation.Disjoint,RootScopeProofKind.ProviderValidated,null)
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner)
            val done=found(resolve(owner,s,source(f,s)))
            assertEquals(s.evidenceRevision+2,done.evidenceRevision)
            assertUnresolved(f,done,if(conflict) "ConflictingMetadata" else "OwnershipUnresolved")
            assertEquals(0L,f.count("game_identity")); assertEquals(0L,f.count("library_preparation_proof"))
        }
    }

    @Test fun oldAttemptFactsCannotSuppressFreshVerificationOrOverwritePriorItems() = runBlocking {
        fixture(2) { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner)
            val proof=owner.prove(id(s.actionId),id(s.attemptId),s.preparationRevision,source(f,s),root(0),root(1),
                RootScopeProofVerifier { _,_ -> RootScopeRelation.Unknown to RootScopeProofKind.Failed }) as LibraryPreparationResult.ProofChecked
            val done=found(resolve(owner,proof.state,source(f,proof.state)))
            val next=untilFile(owner,found(owner.restart(id(done.actionId),id(done.attemptId),done.preparationRevision)))
            assertTrue(resolve(owner,next,source(f,next)) is LibraryPreparationResult.NeedsProof)
            assertEquals(1L,f.count("library_preparation_item","kind='unresolved'")); assertEquals(0L,next.unresolvedCount)
            assertEquals(next.evidenceRevision,epoch(f))
        }
    }

    @Test fun onlyActualEighteenthMatchBecomesLimitAndNeverOwnership() = runBlocking {
        for(count in listOf(17,18)) fixture(count) { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner); val source=source(f,s)
            val prepared=f.store.assetTransaction { meta -> source.validatePreparationInTransaction(this,meta,currentCoroutineContext()) }
            if(count==17) {
                assertTrue(prepared is SourcePreparationEvidence.Complete)
                assertTrue(resolve(owner,s,source) is LibraryPreparationResult.NeedsProof)
                assertEquals(0L,f.count("library_preparation_item","kind='unresolved'"))
            } else {
                assertTrue(prepared is SourcePreparationEvidence.MatchLimit); assertFalse(source.retainsCompletion())
                assertTrue(SourceObservationOwnership.forStore(f.store).read(source) is SourceObservationOwnershipResult.SourceRefused)
                val done=found(resolve(owner,s,source))
                assertUnresolved(f,done,"MatchLimitReached"); assertEquals(s.evidenceRevision+2,done.evidenceRevision)
                assertEquals(0L,f.count("game_identity")); assertEquals(0L,f.count("library_preparation_proof"))
            }
        }
    }

    @Test fun limitWitnessCanCrossRootPageAndKeepCandidateOutsideOverflowPrefix() = runBlocking {
        fixture(131) { f ->
            f.store.assetTransaction {
                // Keep only the last19 roots matching this document, so the eighteenth match is on page two.
                execSQL("UPDATE scan_observation SET documentId='local-'||generationId||'-'||documentId WHERE generationId IN " +
                    "(SELECT requestedGenerationId FROM scan_action_root WHERE rootId<'${root(112)}')")
            }
            val receipt=receipt(f,root(130)); val owner=SourceObservationDiscovery.forStore(f.store)
            val first=owner.begin(action(f),receipt,"root-1-bin")
            assertTrue(first is ActionDocumentDiscoveryResult.More)
            assertEquals(ActionDocumentDiscoveryResult.CapacityRefused,owner.next((first as ActionDocumentDiscoveryResult.More).token))
            val evidence=f.store.assetTransaction { meta -> owner.validatePreparationInTransaction(this,meta,currentCoroutineContext()) }
            assertTrue("$evidence",evidence is SourcePreparationEvidence.MatchLimit)
            assertEquals(receipt,(evidence as SourcePreparationEvidence.MatchLimit).candidate.receipt)
            assertFalse(owner.retainsCompletion()); owner.close(); assertFalse(owner.retainsPreparationEvidence())
        }
    }

    @Test fun lostStaleAndClosedDuringValidationLimitWitnessCannotAdvance() = runBlocking {
        for(mode in listOf("closed","changed","during")) fixture(18) { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner)
            var closeDuring=false
            lateinit var source: SourceObservationDiscovery
            source=source(f,s,beforeRoot={ if(closeDuring) source.close() })
            when(mode) {
                "closed" -> source.close()
                "changed" -> f.store.assetTransaction { execSQL("UPDATE library_root SET treeDocumentId='changed' WHERE rootId='${root(17)}'") }
                else -> closeDuring=true
            }
            assertFalse("$mode",resolve(owner,s,source) is LibraryPreparationResult.Found)
            assertEquals(s,found(owner.inspect(id(s.actionId))))
            assertEquals(0L,f.count("library_preparation_item","kind='unresolved'")); assertEquals(0L,f.count("game_identity"))
        }
    }

    @Test fun malformedRetainedProofAndOperationalGrowthRefusalNeverBecomeUnresolved() = runBlocking {
        fixture(2) { f ->
            f.store.rootScopeRelations().record(root(0),root(1),RootScopeRelation.FirstContainsSecond,RootScopeProofKind.ProviderValidated,null)
            f.store.assetTransaction { execSQL("UPDATE root_scope_relation SET relation='Invalid'") }
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner)
            assertEquals(LibraryPreparationResult.ConstraintRefused,resolve(owner,s,source(f,s)))
            assertEquals(s.evidenceRevision,epoch(f)); assertEquals(0L,f.count("library_preparation_item","kind='unresolved'"))
        }
        fixture(18) { f ->
            val initial=LibraryPreparationProgress.forStore(f.store); val s=start(f,initial)
            val denied=LibraryPreparationProgress.forTesting(f.store,ReconciliationGrowthBudget({ false }))
            assertEquals(LibraryPreparationResult.CapacityRefused,resolve(denied,s,source(f,s)))
            assertEquals(s.evidenceRevision,epoch(f)); assertEquals(0L,f.count("library_preparation_item","kind='unresolved'"))
        }
    }

    @Test fun originalEvidenceAndProgressCloseRollBackEveryUnresolvedWriteCut() = runBlocking {
        for(cut in listOf("decision","validated","item","state","commit")) for(mode in listOf("source","owner")) fixture(2) { f ->
            conflict(f); val initial=LibraryPreparationProgress.forStore(f.store); val s=start(f,initial); val source=source(f,s)
            lateinit var owner: LibraryPreparationProgress
            owner=LibraryPreparationProgress.forTesting(f.store) { _,point -> if(point==cut) {
                if(mode=="owner") owner.close() else source.close()
            } }
            assertFalse("$cut/$mode",resolve(owner,s,source) is LibraryPreparationResult.Found)
            assertEquals(s,found(initial.inspect(id(s.actionId)))); assertEquals(s.evidenceRevision,epoch(f))
            assertEquals(0L,f.count("library_preparation_item","kind='unresolved'")); assertEquals(0L,f.count("game_identity"))
        }
    }

    @Test fun ignoredAlteredExtraAndExpiredUnresolvedWritesCannotAcknowledgeProgress() = runBlocking {
        for(sql in listOf(
            "CREATE TEMP TRIGGER broken_item BEFORE INSERT ON library_preparation_item BEGIN SELECT RAISE(IGNORE); END",
            "CREATE TEMP TRIGGER broken_item AFTER INSERT ON library_preparation_item BEGIN UPDATE library_preparation_item SET reason='Other'; END",
            "CREATE TEMP TRIGGER broken_item AFTER INSERT ON library_preparation_item BEGIN UPDATE library_preparation_item SET receiptRevision=1.5; END",
            "CREATE TEMP TRIGGER broken_item AFTER INSERT ON library_preparation_item BEGIN UPDATE library_preparation SET preparationRevision=preparationRevision; END",
        )) fixture(2) { f ->
            conflict(f); val initial=LibraryPreparationProgress.forStore(f.store); val s=start(f,initial)
            val owner=LibraryPreparationProgress.forTesting(f.store) { db,point -> if(point=="validated") db.execSQL(sql) }
            assertFalse(resolve(owner,s,source(f,s)) is LibraryPreparationResult.Found)
            assertEquals(s,found(initial.inspect(id(s.actionId)))); assertEquals(s.evidenceRevision,epoch(f))
            assertEquals(0L,f.count("library_preparation_item","kind='unresolved'"))
        }
        fixture(2) { f ->
            conflict(f); val initial=LibraryPreparationProgress.forStore(f.store); val s=start(f,initial); var now=1L
            val owner=LibraryPreparationProgress.forTesting(f.store,ReconciliationGrowthBudget({ true },{ now })) { _,point -> if(point=="item") now=30_000_000_002L }
            assertEquals(LibraryPreparationResult.CapacityRefused,resolve(owner,s,source(f,s)))
            assertEquals(s.evidenceRevision,epoch(f)); assertEquals(0L,f.count("library_preparation_item","kind='unresolved'"))
        }
    }

    private suspend fun fixture(count: Int, test: suspend (LibraryScanFixture) -> Unit) = withLibraryScanFixture { f ->
        f.entryDisplayName="game.rom"; f.overlap=count>1; f.roots(count)
        f.store.assetTransaction { repeat(count) { index -> execSQL("UPDATE library_root SET rootId='${root(index)}' WHERE treeDocumentId='root-$index'") } }
        assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
        // Controlled equal-metadata overlap fixture; this is not physical-provider qualification.
        if(count>1) f.store.assetTransaction {
            execSQL("UPDATE scan_observation SET parentDocumentId='root-1' WHERE documentId IN ('root-1-bin','root-1-entry')")
        }
        test(f)
    }
    private suspend fun conflict(f: LibraryScanFixture) = f.store.assetTransaction {
        execSQL("UPDATE scan_observation SET displayName='different.bin' WHERE generationId=(SELECT requestedGenerationId FROM scan_action_root WHERE rootId='${root(1)}') AND documentId='root-1-bin'")
    }
    private suspend fun action(f: LibraryScanFixture)=(ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
    private suspend fun receipt(f: LibraryScanFixture, root: String)=f.store.assetTransaction { requireNotNull(ScanPublicationReceiptTransactions.receipt(this,root)) }
    private suspend fun start(f: LibraryScanFixture, owner: LibraryPreparationProgress)=untilFile(owner,found(owner.begin(action(f).actionId)))
    private suspend fun untilFile(owner: LibraryPreparationProgress, initial: LibraryPreparationRow): LibraryPreparationRow {
        var s=initial
        while(true) when(val result=owner.advance(id(s.actionId),id(s.attemptId),s.preparationRevision)) {
            is LibraryPreparationResult.NeedsOwnership -> return result.state
            else -> s=found(result)
        }
    }
    private suspend fun source(f: LibraryScanFixture, s: LibraryPreparationRow, selected: ScanPublicationReceipt?=null,
        beforeRoot: (String) -> Unit={}): SourceObservationDiscovery {
        val receipt=LibraryPreparationQueries.receipt(s)
        val row=f.store.assetTransaction { requireNotNull(CompletedScanObservationQueries.next(this,receipt,s.afterDocumentId)) }
        val owner=SourceObservationDiscovery.forTesting(f.store,rootCheckpoint=beforeRoot)
        var result=owner.begin(action(f),selected ?: receipt,row.metadata.documentId)
        while(result is ActionDocumentDiscoveryResult.More) result=owner.next(result.token)
        assertTrue("$result",result is ActionDocumentDiscoveryResult.Found || result==ActionDocumentDiscoveryResult.CapacityRefused)
        return owner
    }
    private suspend fun assertUnresolved(f: LibraryScanFixture, s: LibraryPreparationRow, reason: String) = f.store.assetTransaction {
        usePrepared("SELECT reason,gameId,ownerRootId,attemptId FROM library_preparation_item WHERE actionId=? AND rootId=? AND documentId=?") {
            it.bindText(1,s.actionId); it.bindText(2,requireNotNull(s.currentRootId)); it.bindText(3,requireNotNull(s.afterDocumentId)); check(it.step())
            assertEquals(reason,it.getText(0)); assertTrue(it.isNull(1)); assertTrue(it.isNull(2)); assertEquals(s.attemptId,it.getText(3)); assertFalse(it.step())
        }
    }
    private fun found(result: LibraryPreparationResult): LibraryPreparationRow {
        assertTrue("Expected Found: $result",result is LibraryPreparationResult.Found); return (result as LibraryPreparationResult.Found).state
    }
    private suspend fun resolve(owner: LibraryPreparationProgress,s: LibraryPreparationRow,source: SourceObservationDiscovery)=owner.resolve(id(s.actionId),id(s.attemptId),s.preparationRevision,source)
    private suspend fun epoch(f: LibraryScanFixture)=f.store.assetTransaction { requireNotNull(ProjectionEvidenceEpoch.current(this)) }
    private fun id(value: String)=UUID.fromString(value)
    private fun root(index: Int)=UUID(0,index+1L).toString()
}
