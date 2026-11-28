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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryPreparationIdentityTest {
    @Test fun ordinaryAndUnknownFilesCreateAtomicBirthItemCursorWithoutProviderCalls() = runBlocking {
        for (name in listOf("game.rom","mystery.unknown","game.m3u")) fixture(name) { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); var s=start(f,owner)
            val queries=f.queries.get(); val opens=f.opens.get(); val settings=f.store.snapshot()
            var files=0
            while(s.phase!="complete") {
                val step=advance(owner,s)
                if(step is LibraryPreparationResult.NeedsOwnership) {
                    val source=source(f,step.receipt,step.observation.metadata.documentId)
                    val next=found(bind(owner,s,source)); files++
                    assertEquals(s.evidenceRevision+4,next.evidenceRevision)
                    assertEquals(s.observationCount+1,next.observationCount); assertEquals(files.toLong(),next.boundCount)
                    assertEquals(LibraryPreparationResult.Changed,bind(owner,s,source))
                    assertTrue(SourceObservationOwnership.forStore(f.store).read(source) is SourceObservationOwnershipResult.SourceRefused)
                    s=next
                } else s=found(step)
            }
            assertEquals(2,files); assertEquals(2L,s.boundCount)
            assertEquals(2L,f.count("game_identity","kind='local_library'")); assertEquals(2L,f.count("local_library_source_identity"))
            assertEquals(2L,f.count("library_preparation_item","kind='bound'")); assertEquals(settings,f.store.snapshot())
            assertEquals(queries,f.queries.get()); assertEquals(opens,f.opens.get())
        }
    }

    @Test fun reusedBirthRetainsBytesAcrossRestartAndRescanWithOnlyItemStateWrites() = runBlocking {
        fixture { f ->
            val original=(LocalLibraryIdentities.forStore(f.store).bind(source(f,receipt(f,"root-0"),"root-0-bin")) as LocalLibraryIdentityResult.Created).value
            val bytes=origin(f,original.gameId)
            var owner=LibraryPreparationProgress.forStore(f.store); var s=start(f,owner)
            val first=need(owner,s); s=found(bind(owner,s,source(f,first.receipt,first.observation.metadata.documentId)))
            assertEquals(first.state.evidenceRevision+2,s.evidenceRevision)
            assertEquals(original.gameId,itemGame(f,"root-0-bin")); assertArrayEquals(bytes,origin(f,original.gameId))
            s=finish(f,owner,s)
            val originalIds=games(f)
            s=found(owner.restart(UUID.fromString(s.actionId),UUID.fromString(s.attemptId),s.preparationRevision))
            s=finish(f,owner,s,existing=true)
            assertEquals(2L,s.boundCount); assertEquals(2L,f.count("library_preparation_item")); assertEquals(originalIds,games(f))
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
            owner=LibraryPreparationProgress.forStore(f.store); s=finish(f,owner,start(f,owner),existing=true)
            assertEquals(2L,s.boundCount); assertEquals(originalIds,games(f)); assertArrayEquals(bytes,origin(f,original.gameId))
        }
    }

    @Test fun descriptorBirthIsReusedWithoutRewritingItsOriginalMap() = runBlocking {
        fixture("game.m3u") { f ->
            val candidate=f.currentCandidates().single()
            val original=(LocalLibraryIdentities.forStore(f.store).bind(candidate) as LocalLibraryIdentityResult.Created).value
            val owner=LibraryPreparationProgress.forStore(f.store)
            val s=finish(f,owner,start(f,owner))
            assertEquals(2L,s.boundCount); assertEquals(original.gameId,itemGame(f,"root-0-entry"))
            assertEquals(1L,f.count("local_library_identity")); assertEquals(1L,f.count("local_library_source_identity"))
            assertEquals(LocalLibraryIdentityResult.Found(original),LocalLibraryIdentities.forStore(f.store).find(original.source))
        }
    }

    @Test fun provedChildOwnsEveryPeerObservationInEitherTraversalOrder() = runBlocking {
        for(parentFirst in listOf(true,false)) overlap(parentFirst,true) { f ->
            val child=receipt(f,"root-1")
            val owner=LibraryPreparationProgress.forStore(f.store); var s=start(f,owner)
            while(s.phase!="complete") {
                val step=advance(owner,s)
                s=if(step is LibraryPreparationResult.NeedsOwnership) {
                    val source=source(f,child,step.observation.metadata.documentId)
                    val before=f.count("local_library_source_identity")
                    val next=found(bind(owner,s,source))
                    val created=f.count("local_library_source_identity")>before
                    assertEquals(s.evidenceRevision+if(created) 4 else 2,next.evidenceRevision)
                    next
                } else found(step)
            }
            assertEquals(2L,s.completedRootCount); assertEquals(1L,s.directoryCount); assertEquals(4L,s.boundCount)
            assertEquals(2L,f.count("game_identity","kind='local_library'"))
            assertEquals(4L,f.count("library_preparation_item","kind='bound' AND ownerRootId='${child.rootId}'"))
            for(id in games(f)) {
                val birth=requireNotNull(SourceBirthCodec.decode(origin(f,id)))
                assertEquals(child,birth.evidence.discovery.candidateReceipt)
                assertEquals(2,birth.evidence.discovery.entries.size); assertEquals(1,birth.evidence.proofs.size)
            }
        }
    }

    @Test fun missingProofAndConflictingPeerMetadataNeverAdvanceOrCreateIdentity() = runBlocking {
        for(conflict in listOf(false,true)) overlap(true,conflict) { f ->
            val child=receipt(f,"root-1")
            if(conflict) f.store.assetTransaction {
                usePrepared("UPDATE scan_observation SET displayName='conflicting' WHERE generationId=? AND documentId='root-1-bin'") {
                    it.bindText(1,child.generationId.toString()); it.step()
                }
            }
            val owner=LibraryPreparationProgress.forStore(f.store); var s=start(f,owner)
            var step=advance(owner,s)
            while(step is LibraryPreparationResult.Found) { s=step.state; step=advance(owner,s) }
            val need=step as LibraryPreparationResult.NeedsOwnership
            val result=bind(owner,s,source(f,child,need.observation.metadata.documentId))
            assertTrue(result is LibraryPreparationResult.IdentityRefused)
            assertEquals(s,found(owner.inspect(UUID.fromString(s.actionId))))
            assertEquals(s.evidenceRevision,epoch(f)); assertEquals(0L,f.count("game_identity","kind='local_library'"))
            assertEquals(0L,f.count("library_preparation_item","kind='bound'"))
        }
    }

    @Test fun malformedRetainedProofStopsPreparationWithoutExceptionOrIdentity() = runBlocking {
        for(change in listOf("relation='invalid'","proofKind=zeroblob(4)","proofRevision=1.5","firstAndroidProfile=zeroblob(1)")) overlap(true,true) { f ->
            f.store.assetTransaction { execSQL("UPDATE root_scope_relation SET $change") }
            val owner=LibraryPreparationProgress.forStore(f.store); var s=start(f,owner)
            var step=advance(owner,s)
            while(step is LibraryPreparationResult.Found) { s=step.state; step=advance(owner,s) }
            val needed=step as LibraryPreparationResult.NeedsOwnership
            val result=bind(owner,s,source(f,receipt(f,"root-1"),needed.observation.metadata.documentId))
            assertEquals(LibraryPreparationResult.IdentityRefused(LocalLibraryIdentityResult.ObservationRefused(
                SourceObservationOwnershipResult.OwnershipUnresolved)),result)
            assertEquals(s,found(owner.inspect(UUID.fromString(s.actionId)))); assertEquals(s.evidenceRevision,epoch(f))
            assertEquals(0L,f.count("game_identity","kind='local_library'")); assertEquals(0L,f.count("library_preparation_item","kind='bound'"))
            assertEquals(1L,f.count("root_scope_relation"))
        }
    }

    @Test fun unrelatedNextDocumentForeignDiscoveryAndClosedDiscoveryCannotBeBound() = runBlocking {
        fixture { f -> fixture { other ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner)
            val unrelated=source(f,receipt(f,"root-0"),"root-0-entry")
            assertEquals(LibraryPreparationResult.Changed,bind(owner,s,unrelated))
            val foreign=source(other,receipt(other,"root-0"),"root-0-bin")
            assertTrue(bind(owner,s,foreign) is LibraryPreparationResult.IdentityRefused)
            val closed=source(f,receipt(f,"root-0"),"root-0-bin"); closed.close()
            assertTrue(bind(owner,s,closed) is LibraryPreparationResult.IdentityRefused)
            assertEquals(s,found(owner.inspect(UUID.fromString(s.actionId))))
            assertEquals(0L,f.count("game_identity")); assertEquals(0L,f.count("library_preparation_item"))
        } }
    }

    @Test fun everyIgnoredAbortedAlteredAndAdditionalWriteRollsBackAllFourRows() = runBlocking {
        val faults=listOf(
            "BEFORE INSERT ON game_identity BEGIN SELECT RAISE(IGNORE); END",
            "BEFORE INSERT ON local_library_source_identity BEGIN SELECT RAISE(ABORT,'fixture'); END",
            "AFTER INSERT ON local_library_source_identity BEGIN UPDATE local_library_source_identity SET origin=X'00'; END",
            "BEFORE INSERT ON library_preparation_item BEGIN SELECT RAISE(IGNORE); END",
            "BEFORE INSERT ON library_preparation_item BEGIN SELECT RAISE(ABORT,'fixture'); END",
            "AFTER INSERT ON library_preparation_item BEGIN UPDATE library_preparation_item SET ownerRootId=NULL; END",
            "AFTER INSERT ON library_preparation_item BEGIN UPDATE store_meta SET revision=revision+1; END",
            "BEFORE UPDATE ON library_preparation BEGIN SELECT RAISE(IGNORE); END",
            "AFTER UPDATE ON library_preparation BEGIN UPDATE game_identity SET tombstoned=1; END")
        for(fault in faults) fixture { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner); val needed=need(owner,s)
            val source=source(f,needed.receipt,needed.observation.metadata.documentId); val settings=f.store.snapshot()
            f.store.assetTransaction { execSQL("CREATE TRIGGER preparation_identity_failure $fault") }
            val result=bind(owner,s,source)
            assertFalse("$fault: $result",result is LibraryPreparationResult.Found)
            assertEquals(s,found(owner.inspect(UUID.fromString(s.actionId)))); assertEquals(s.evidenceRevision,epoch(f))
            assertEquals(0L,f.count("game_identity")); assertEquals(0L,f.count("local_library_source_identity")); assertEquals(0L,f.count("library_preparation_item"))
            assertEquals(settings,f.store.snapshot())
        }
    }

    @Test fun originalCallerProgressCloseAndDiscoveryCloseAtEveryCutRollBack() = runBlocking {
        val cuts=listOf("identity_validated","identity_game","identity_binding","identity_commit","validated","item","state","commit")
        for(cut in cuts) for(mode in listOf("caller","progress","source")) fixture { f ->
            val priorOwner=LibraryPreparationProgress.forStore(f.store); val s=start(f,priorOwner); val needed=need(priorOwner,s)
            val source=source(f,needed.receipt,needed.observation.metadata.documentId); val job=Job()
            lateinit var owner: LibraryPreparationProgress
            owner=LibraryPreparationProgress.forTesting(f.store) { _, point -> if(point==cut) when(mode) {
                "caller" -> job.cancel(); "progress" -> owner.close(); else -> source.close()
            } }
            var result: LibraryPreparationResult?=null
            if(mode=="caller") try { withContext(job) { result=bind(owner,s,source) } } catch (_: CancellationException) { }
            else result=bind(owner,s,source)
            assertFalse("$cut/$mode/$result",result is LibraryPreparationResult.Found)
            assertEquals(s,found(priorOwner.inspect(UUID.fromString(s.actionId)))); assertEquals(s.evidenceRevision,epoch(f))
            assertEquals(0L,f.count("game_identity")); assertEquals(0L,f.count("local_library_source_identity")); assertEquals(0L,f.count("library_preparation_item"))
        }
    }

    @Test fun deniedReuseAndExpiredNewIdentityAllowanceCannotAdvance() = runBlocking {
        fixture { f ->
            val original=(LocalLibraryIdentities.forStore(f.store).bind(source(f,receipt(f,"root-0"),"root-0-bin")) as LocalLibraryIdentityResult.Created).value
            val prior=LibraryPreparationProgress.forStore(f.store); val s=start(f,prior); val needed=need(prior,s)
            val denied=LibraryPreparationProgress.forTesting(f.store,ReconciliationGrowthBudget({ false }))
            assertEquals(LibraryPreparationResult.CapacityRefused,bind(denied,s,source(f,needed.receipt,needed.observation.metadata.documentId)))
            assertEquals(s,found(prior.inspect(UUID.fromString(s.actionId)))); assertEquals(original.gameId,games(f).single())
            assertEquals(0L,f.count("library_preparation_item"))
        }
        for(cut in listOf("identity_binding","item","state")) fixture { f ->
            val prior=LibraryPreparationProgress.forStore(f.store); val s=start(f,prior); val needed=need(prior,s)
            var now=1L
            val expired=LibraryPreparationProgress.forTesting(f.store,ReconciliationGrowthBudget({ true },{ now })) { _,point -> if(point==cut) now=30_000_000_002L }
            assertFalse(bind(expired,s,source(f,needed.receipt,needed.observation.metadata.documentId)) is LibraryPreparationResult.Found)
            assertEquals(s,found(prior.inspect(UUID.fromString(s.actionId)))); assertEquals(s.evidenceRevision,epoch(f))
            assertEquals(0L,f.count("game_identity")); assertEquals(0L,f.count("library_preparation_item"))
        }
    }

    @Test fun exactTwoOrFourWriteHeadroomRefusesBeforeAnyPartialIdentity() = runBlocking {
        for(existing in listOf(false,true)) for(enough in listOf(false,true)) fixture { f ->
            if(existing) LocalLibraryIdentities.forStore(f.store).bind(source(f,receipt(f,"root-0"),"root-0-bin"))
            val owner=LibraryPreparationProgress.forStore(f.store); val first=start(f,owner)
            val writes=if(existing) 2L else 4L
            val start=Long.MAX_VALUE-writes-if(enough) 1 else 0
            f.store.assetTransaction {
                execSQL("UPDATE library_preparation SET evidenceRevision=$start")
                val guard=usePrepared("SELECT sql FROM sqlite_master WHERE name='projection_evidence_guard_update'") { check(it.step()); it.getText(0) }
                execSQL("DROP TRIGGER projection_evidence_guard_update"); execSQL("UPDATE projection_evidence_epoch SET revision=$start"); execSQL(guard)
            }
            val s=found(owner.inspect(UUID.fromString(first.actionId))); val needed=need(owner,s)
            val result=bind(owner,s,source(f,needed.receipt,needed.observation.metadata.documentId))
            if(enough) {
                assertEquals(Long.MAX_VALUE-1,found(result).evidenceRevision); assertEquals(1L,f.count("library_preparation_item"))
            } else {
                assertEquals(LibraryPreparationResult.CapacityRefused,result); assertEquals(s,found(owner.inspect(UUID.fromString(s.actionId))))
                assertEquals(0L,f.count("library_preparation_item"))
            }
            assertEquals(if(existing || enough) 1L else 0L,f.count("game_identity"))
        }
    }

    private suspend fun fixture(name: String="game.rom", test: suspend (LibraryScanFixture) -> Unit) = withLibraryScanFixture { f ->
        f.entryDisplayName=name; f.roots(1)
        assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames()); test(f)
    }
    private suspend fun overlap(parentFirst: Boolean, proof: Boolean, test: suspend (LibraryScanFixture) -> Unit) = withLibraryScanFixture { f ->
        f.entryDisplayName="game.rom"; f.overlap=true; f.roots(2)
        val first="00000000-0000-0000-0000-000000000001"; val second="00000000-0000-0000-0000-000000000002"
        f.store.assetTransaction {
            execSQL("UPDATE library_root SET rootId=CASE WHEN treeDocumentId='root-0' THEN '${if(parentFirst) first else second}' ELSE '${if(parentFirst) second else first}' END")
        }
        assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
        if(proof) assertTrue(f.store.rootScopeRelations().record(receipt(f,"root-0").rootId,receipt(f,"root-1").rootId,
            RootScopeRelation.FirstContainsSecond,RootScopeProofKind.ProviderValidated,null) is RootScopeRelationResult.Recorded)
        test(f)
    }
    private suspend fun action(f: LibraryScanFixture)=(ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
    private suspend fun receipt(f: LibraryScanFixture, tree: String)=f.store.assetTransaction {
        val root=usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId=?") { it.bindText(1,tree); check(it.step()); it.getText(0) }
        requireNotNull(ScanPublicationReceiptTransactions.receipt(this,root))
    }
    private suspend fun source(f: LibraryScanFixture, receipt: ScanPublicationReceipt, document: String): SourceObservationDiscovery {
        val owner=SourceObservationDiscovery.forStore(f.store)
        var result=owner.begin(action(f),receipt,document)
        while(result is ActionDocumentDiscoveryResult.More) result=owner.next(result.token)
        assertTrue("Discovery: $result",result is ActionDocumentDiscoveryResult.Found)
        return owner
    }
    private suspend fun start(f: LibraryScanFixture, owner: LibraryPreparationProgress): LibraryPreparationRow {
        var s=found(owner.begin(action(f).actionId))
        while(s.phase!="observations") s=found(advance(owner,s))
        return s
    }
    private suspend fun finish(f: LibraryScanFixture, owner: LibraryPreparationProgress, initial: LibraryPreparationRow, existing: Boolean=false): LibraryPreparationRow {
        var s=initial
        while(s.phase!="complete") {
            val step=advance(owner,s)
            s=if(step is LibraryPreparationResult.NeedsOwnership) {
                val next=found(bind(owner,s,source(f,step.receipt,step.observation.metadata.documentId)))
                if(existing) assertEquals(s.evidenceRevision+2,next.evidenceRevision)
                next
            } else found(step)
        }
        return s
    }
    private fun found(result: LibraryPreparationResult): LibraryPreparationRow {
        assertTrue("Expected Found: $result",result is LibraryPreparationResult.Found)
        return (result as LibraryPreparationResult.Found).state
    }
    private suspend fun advance(owner: LibraryPreparationProgress, s: LibraryPreparationRow)=owner.advance(UUID.fromString(s.actionId),UUID.fromString(s.attemptId),s.preparationRevision)
    private suspend fun bind(owner: LibraryPreparationProgress, s: LibraryPreparationRow, source: SourceObservationDiscovery)=owner.bind(UUID.fromString(s.actionId),UUID.fromString(s.attemptId),s.preparationRevision,source)
    private suspend fun need(owner: LibraryPreparationProgress, s: LibraryPreparationRow)=advance(owner,s) as LibraryPreparationResult.NeedsOwnership
    private suspend fun epoch(f: LibraryScanFixture)=f.store.assetTransaction { requireNotNull(ProjectionEvidenceEpoch.current(this)) }
    private suspend fun games(f: LibraryScanFixture)=f.store.assetTransaction {
        usePrepared("SELECT gameId FROM game_identity WHERE kind='local_library' ORDER BY gameId") { buildList { while(it.step()) add(UUID.fromString(it.getText(0))) } }
    }
    private suspend fun itemGame(f: LibraryScanFixture, doc: String)=f.store.assetTransaction {
        usePrepared("SELECT gameId FROM library_preparation_item WHERE documentId=?") { it.bindText(1,doc); check(it.step()); UUID.fromString(it.getText(0)) }
    }
    private suspend fun origin(f: LibraryScanFixture, id: UUID)=f.store.assetTransaction {
        usePrepared("SELECT origin FROM local_library_source_identity WHERE gameId=?") { it.bindText(1,id.toString()); check(it.step()); it.getBlob(0) }
    }
}
