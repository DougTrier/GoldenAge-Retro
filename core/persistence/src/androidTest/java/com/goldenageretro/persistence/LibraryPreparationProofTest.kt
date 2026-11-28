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
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryPreparationProofTest {
    @Test fun canonicalPositiveProofCommitsSixWritesThenFreshDiscoveryBindsWithoutRestart() = runBlocking {
        fixture { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner); val original=source(f,s)
            var calls=0
            val done=checked(prove(owner,s,original,RootScopeProofVerifier { a,b ->
                calls++; assertEquals("root-0",a.treeDocumentId); assertEquals("root-1",b.treeDocumentId)
                RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated
            },reverse=true))
            assertEquals(1,calls); assertEquals(s.evidenceRevision+6,done.state.evidenceRevision)
            assertEquals(s.preparationRevision+2,done.state.preparationRevision)
            assertEquals(s.afterDocumentId,done.state.afterDocumentId); assertEquals(s.observationCount,done.state.observationCount)
            assertEquals(1L,done.fact.proofRevision); assertEquals(1L,f.count("root_scope_relation")); assertEquals(1L,f.count("library_preparation_proof"))
            assertEquals(0L,f.count("library_preparation_proof_claim"))
            assertFalse(bind(owner,done.state,original) is LibraryPreparationResult.Found)
            assertEquals(LibraryPreparationResult.IdentityRefused(LocalLibraryIdentityResult.ObservationRefused(
                SourceObservationOwnershipResult.OwnershipUnresolved)),bind(owner,done.state,source(f,done.state)))
            val bound=found(bind(owner,done.state,source(f,done.state,SECOND)))
            assertEquals(done.state.evidenceRevision+4,bound.evidenceRevision); assertEquals(1L,bound.boundCount)
            assertEquals(1L,f.count("game_identity")); assertEquals(1L,f.count("library_preparation_item","kind='bound'"))
        }
    }

    @Test fun completedUnknownIsOncePerAttemptAndExplicitRestartMayRetry() = runBlocking {
        for(kind in listOf(RootScopeProofKind.Unsupported,RootScopeProofKind.Failed,RootScopeProofKind.TimedOut,
            RootScopeProofKind.Inconsistent,RootScopeProofKind.Capacity,RootScopeProofKind.CrossNamespace)) fixture { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner); var calls=0
            val verifier=RootScopeProofVerifier { _,_ -> calls++; RootScopeRelation.Unknown to kind }
            val first=checked(prove(owner,s,source(f,s),verifier))
            assertEquals(s.evidenceRevision+5,first.state.evidenceRevision); assertNull(first.fact.proofRevision)
            assertEquals(kind.name,first.fact.proofKind); assertEquals(0L,f.count("root_scope_relation"))
            assertEquals(first,prove(owner,first.state,source(f,first.state),verifier)); assertEquals(1,calls)
            val restarted=found(owner.restart(id(s.actionId),id(s.attemptId),first.state.preparationRevision))
            val next=untilFile(owner,restarted)
            val second=checked(prove(owner,next,source(f,next),verifier))
            assertEquals(2,calls); assertNotEquals(first.fact.attemptId,second.fact.attemptId)
            assertEquals(1L,f.count("library_preparation_proof")); assertEquals(0L,f.count("library_preparation_proof_claim"))
        }
    }

    @Test fun currentQualifiedProofIncludingDisjointRequiresOnlyJournalAndState() = runBlocking {
        for(relation in listOf(RootScopeRelation.FirstContainsSecond,RootScopeRelation.Disjoint)) fixture { f ->
            assertTrue(f.store.rootScopeRelations().record(FIRST,SECOND,relation,RootScopeProofKind.ProviderValidated,null) is RootScopeRelationResult.Recorded)
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner)
            val done=checked(prove(owner,s,source(f,s),RootScopeProofVerifier { _,_ -> error("Must reuse") }))
            assertEquals(s.evidenceRevision+2,done.state.evidenceRevision); assertEquals(s.preparationRevision+1,done.state.preparationRevision)
            assertEquals(relation.name,done.fact.relation); assertEquals(0L,f.count("library_preparation_proof_claim"))
        }
    }

    @Test fun cancellationAtEveryBeginCutRollsBackClaimAndNeverCallsProvider() = runBlocking {
        for(cut in listOf("claim_validated","claim","claim_state","claim_commit")) fixture { f ->
            val initial=LibraryPreparationProgress.forStore(f.store); val s=start(f,initial)
            lateinit var owner: LibraryPreparationProgress
            owner=LibraryPreparationProgress.forTesting(f.store) { _,point -> if(point==cut) owner.close() }
            val result=prove(owner,s,source(f,s),RootScopeProofVerifier { _,_ -> error("Uncommitted claim") })
            assertEquals(cut,LibraryPreparationResult.Cancelled,result)
            assertEquals(s,found(initial.inspect(id(s.actionId)))); assertEquals(s.evidenceRevision,epoch(f))
            assertEquals(0L,f.count("library_preparation_proof_claim")); assertEquals(0L,f.count("library_preparation_proof"))
        }
    }

    @Test fun interruptedFinishKeepsOnlyDurableClaimAtEveryCut() = runBlocking {
        for(cut in listOf("proof_validated","proof","proof_journal","claim_released","proof_state","proof_commit")) fixture { f ->
            val inspector=LibraryPreparationProgress.forStore(f.store); val s=start(f,inspector)
            lateinit var owner: LibraryPreparationProgress
            owner=LibraryPreparationProgress.forTesting(f.store) { _,point -> if(point==cut) owner.close() }
            assertEquals(cut,LibraryPreparationResult.Cancelled,prove(owner,s,source(f,s),positive()))
            val pending=found(inspector.inspect(id(s.actionId)))
            assertEquals(s.copy(evidenceRevision=s.evidenceRevision+2,preparationRevision=s.preparationRevision+1),pending)
            assertEquals(pending.evidenceRevision,epoch(f)); assertEquals(1L,f.count("library_preparation_proof_claim"))
            assertEquals(0L,f.count("root_scope_relation")); assertEquals(0L,f.count("library_preparation_proof"))
            assertEquals(LibraryPreparationResult.VerificationInterrupted(pending),inspector.begin(id(s.actionId)))
            assertEquals(LibraryPreparationResult.VerificationInterrupted(pending),advance(inspector,pending))
            assertEquals(LibraryPreparationResult.VerificationInterrupted(pending),bind(inspector,pending,source(f,pending)))
            assertEquals(LibraryPreparationResult.VerificationInterrupted(pending),prove(inspector,pending,source(f,pending),RootScopeProofVerifier { _,_ -> error("Uncertain retry") }))
        }
    }

    @Test fun closeRetainsLiveInvocationUntilVerifierQuiescesThenOnlyExplicitRestartRetries() = runBlocking {
        fixture { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val inspector=LibraryPreparationProgress.forStore(f.store)
            val s=start(f,owner); val source=source(f,s); val entered=CompletableDeferred<Unit>(); val release=CompletableDeferred<Unit>()
            var calls=0
            val pending=async { prove(owner,s,source,RootScopeProofVerifier { _,_ ->
                calls++; entered.complete(Unit); withContext(NonCancellable) { release.await() }
                RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated
            }) }
            entered.await()
            assertEquals(LibraryPreparationResult.Busy,owner.begin(id(s.actionId)))
            val saved=found(inspector.inspect(id(s.actionId)))
            assertEquals(LibraryPreparationResult.VerificationInterrupted(saved),inspector.begin(id(s.actionId)))
            owner.close(); assertFalse(pending.isCompleted); assertEquals(1,calls)
            release.complete(Unit); assertEquals(LibraryPreparationResult.Cancelled,pending.await())
            assertEquals(0L,f.count("library_preparation_proof")); assertEquals(1L,f.count("library_preparation_proof_claim"))
            val next=untilFile(inspector,found(inspector.restart(id(s.actionId),id(s.attemptId),saved.preparationRevision)))
            checked(prove(inspector,next,source(f,next),positive())); assertEquals(0L,f.count("library_preparation_proof_claim"))
        }
    }

    @Test fun parentCancellationDrainsVerifierAndCannotCommitAResult() = runBlocking {
        fixture { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val inspector=LibraryPreparationProgress.forStore(f.store)
            val s=start(f,owner); val source=source(f,s); val entered=CompletableDeferred<Unit>(); val release=CompletableDeferred<Unit>()
            val pending=async { prove(owner,s,source,RootScopeProofVerifier { _,_ ->
                entered.complete(Unit); withContext(NonCancellable) { release.await() }
                RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated
            }) }
            entered.await(); pending.cancel(); assertFalse(pending.isCompleted)
            assertEquals(LibraryPreparationResult.Busy,owner.begin(id(s.actionId)))
            release.complete(Unit); pending.join()
            val saved=found(inspector.inspect(id(s.actionId)))
            assertEquals(s.evidenceRevision+2,saved.evidenceRevision)
            assertEquals(1L,f.count("library_preparation_proof_claim")); assertEquals(0L,f.count("library_preparation_proof"))
            assertEquals(0L,f.count("root_scope_relation")); assertEquals(LibraryPreparationResult.VerificationInterrupted(saved),owner.begin(id(s.actionId)))
        }
    }

    @Test fun expiredFinishCaptureRollsBackResultAndUnknownHasNoProofWrite() = runBlocking {
        fixture { f ->
            val initial=LibraryPreparationProgress.forStore(f.store); val s=start(f,initial); var now=1L
            val owner=LibraryPreparationProgress.forTesting(f.store,ReconciliationGrowthBudget({ true },{ now })) { _,point ->
                if(point=="proof_journal") now=30_000_000_002L
            }
            assertEquals(LibraryPreparationResult.CapacityRefused,prove(owner,s,source(f,s),RootScopeProofVerifier { _,_ -> RootScopeRelation.Unknown to RootScopeProofKind.TimedOut }))
            assertEquals(1L,f.count("library_preparation_proof_claim")); assertEquals(0L,f.count("library_preparation_proof"))
            assertEquals(0L,f.count("root_scope_relation")); assertEquals(s.evidenceRevision+2,epoch(f))
        }
    }

    @Test fun reopenOnlyReadsInterruptedStateAndMakesNoUncertainCall() = runBlocking {
        fixture { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner)
            assertEquals(LibraryPreparationResult.Unavailable,prove(owner,s,source(f,s),RootScopeProofVerifier { _,_ -> throw IOException("interrupted") }))
            val saved=found(owner.inspect(id(s.actionId))); f.store.close()
            val reopened=DurableStore.open(InstrumentationRegistry.getInstrumentation().targetContext,f.name)
            try {
                val current=LibraryPreparationProgress.forStore(reopened)
                assertEquals(saved,found(current.inspect(id(s.actionId))))
                assertEquals(LibraryPreparationResult.VerificationInterrupted(saved),current.begin(id(s.actionId)))
                val reopenedFixture=LibraryScanFixture(reopened,f.name)
                assertEquals(LibraryPreparationResult.VerificationInterrupted(saved),prove(current,saved,source(reopenedFixture,saved),RootScopeProofVerifier { _,_ -> error("No permit on reopen") }))
                assertEquals(saved.evidenceRevision,epoch(reopenedFixture))
            } finally { reopened.close() }
        }
    }

    @Test fun ignoredAlteredAndExtraWritesRollBackBeginOrFinishWithoutFalseAcknowledgment() = runBlocking {
        val mutations=listOf(
            "claim_validated" to "CREATE TEMP TRIGGER broken_claim BEFORE INSERT ON library_preparation_proof_claim BEGIN SELECT RAISE(IGNORE); END",
            "claim_validated" to "CREATE TEMP TRIGGER broken_claim AFTER INSERT ON library_preparation_proof_claim BEGIN UPDATE library_preparation_proof_claim SET claimId='bad'; END",
            "proof_validated" to "CREATE TEMP TRIGGER broken_proof BEFORE INSERT ON root_scope_relation BEGIN SELECT RAISE(IGNORE); END",
            "proof_validated" to "CREATE TEMP TRIGGER broken_journal BEFORE INSERT ON library_preparation_proof BEGIN SELECT RAISE(IGNORE); END",
            "proof_validated" to "CREATE TEMP TRIGGER broken_journal AFTER INSERT ON library_preparation_proof BEGIN UPDATE library_preparation_proof SET firstAvailabilityRevision=1.5; END",
            "proof_validated" to "CREATE TEMP TRIGGER broken_delete BEFORE DELETE ON library_preparation_proof_claim BEGIN SELECT RAISE(IGNORE); END",
            "proof_validated" to "CREATE TEMP TRIGGER extra_proof AFTER INSERT ON library_preparation_proof BEGIN UPDATE library_preparation SET preparationRevision=preparationRevision; END",
        )
        for((cut,sql) in mutations) fixture { f ->
            val prior=LibraryPreparationProgress.forStore(f.store); val s=start(f,prior); var calls=0
            val owner=LibraryPreparationProgress.forTesting(f.store) { db,point -> if(point==cut) db.execSQL(sql) }
            val result=prove(owner,s,source(f,s),RootScopeProofVerifier { _,_ -> calls++; RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated })
            assertFalse("$cut: $result",result is LibraryPreparationResult.ProofChecked)
            val started=if(cut=="claim_validated") 0 else 1
            assertEquals(started,calls); assertEquals(started.toLong(),f.count("library_preparation_proof_claim"))
            assertEquals(0L,f.count("library_preparation_proof")); assertEquals(0L,f.count("root_scope_relation"))
            assertEquals(s.evidenceRevision+2*started,epoch(f))
        }
    }

    @Test fun sourceLifetimeRootChangesAndExpiredFinishAllowanceCannotPublishResult() = runBlocking {
        for(mode in listOf("source","root","growth")) fixture { f ->
            val initial=LibraryPreparationProgress.forStore(f.store); val s=start(f,initial); val source=source(f,s)
            var allow=true
            val owner=LibraryPreparationProgress.forTesting(f.store,ReconciliationGrowthBudget({ allow }))
            val result=prove(owner,s,source,RootScopeProofVerifier { _,_ ->
                when(mode) {
                    "source" -> source.close()
                    "root" -> f.store.assetTransaction { execSQL("UPDATE library_root SET treeDocumentId='changed' WHERE rootId='$SECOND'") }
                    else -> allow=false
                }
                RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated
            })
            assertFalse("$mode: $result",result is LibraryPreparationResult.ProofChecked)
            assertEquals(1L,f.count("library_preparation_proof_claim")); assertEquals(0L,f.count("library_preparation_proof")); assertEquals(0L,f.count("root_scope_relation"))
        }
    }

    @Test fun sixWriteHeadroomAndGrowthAreCheckedBeforeProvider() = runBlocking {
        for(enough in listOf(false,true)) fixture { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner)
            val start=Long.MAX_VALUE-6-if(enough) 1 else 0
            f.store.assetTransaction {
                execSQL("UPDATE library_preparation SET evidenceRevision=$start")
                val guard=usePrepared("SELECT sql FROM sqlite_master WHERE name='projection_evidence_guard_update'") { check(it.step()); it.getText(0) }
                execSQL("DROP TRIGGER projection_evidence_guard_update"); execSQL("UPDATE projection_evidence_epoch SET revision=$start"); execSQL(guard)
            }
            val current=found(owner.inspect(id(s.actionId))); var calls=0
            val result=prove(owner,current,source(f,current),RootScopeProofVerifier { _,_ -> calls++; RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated })
            assertEquals(if(enough) 1 else 0,calls)
            if(enough) assertEquals(Long.MAX_VALUE-1,checked(result).state.evidenceRevision)
            else { assertEquals(LibraryPreparationResult.CapacityRefused,result); assertEquals(0L,f.count("library_preparation_proof_claim")) }
        }
        fixture { f ->
            val initial=LibraryPreparationProgress.forStore(f.store); val s=start(f,initial)
            val denied=LibraryPreparationProgress.forTesting(f.store,ReconciliationGrowthBudget({ false }))
            assertEquals(LibraryPreparationResult.CapacityRefused,prove(denied,s,source(f,s),RootScopeProofVerifier { _,_ -> error("Denied growth") }))
            assertEquals(s.evidenceRevision,epoch(f)); assertEquals(0L,f.count("library_preparation_proof_claim"))
        }
    }

    @Test fun unopenedDiscoveryMissingPairAndWrongAttemptCannotReserveClaim() = runBlocking {
        fixture { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner)
            val unopened=SourceObservationDiscovery.forStore(f.store)
            assertTrue(prove(owner,s,unopened,positive()) is LibraryPreparationResult.ProofSourceRefused)
            val original=source(f,s)
            assertEquals(LibraryPreparationResult.Ineligible,owner.prove(id(s.actionId),id(s.attemptId),s.preparationRevision,original,FIRST,"missing",positive()))
            assertEquals(LibraryPreparationResult.Changed,owner.prove(id(s.actionId),UUID.randomUUID(),s.preparationRevision,original,FIRST,SECOND,positive()))
            assertEquals(0L,f.count("library_preparation_proof_claim")); assertEquals(s.evidenceRevision,epoch(f))
        }
    }

    @Test fun strictClaimAndCompletedFactReadsRefuseMalformedPresentRows() = runBlocking {
        val claims=listOf("claimId='bad'","claimId=X'00ff'","claimId=char(0)","claimId=printf('%04000d',1)","attemptId='BAD'")
        val facts=listOf("relation='Invented'","proofKind='Invented'","firstAvailabilityRevision=1.5",
            "secondAvailabilityRevision=0","proofRevision=1.5,relation='Equal'","proofRevision=1,relation='Unknown'","proofKind=X'00ff'")
        fixture { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner)
            for(change in claims) f.store.assetTransaction {
                execSQL("DELETE FROM library_preparation_proof_claim")
                execSQL("INSERT INTO library_preparation_proof_claim VALUES ('${s.actionId}','$FIRST','$SECOND','${s.attemptId}','${UUID.randomUUID()}')")
                execSQL("UPDATE library_preparation_proof_claim SET $change")
                val before=LibraryPreparationQueries.totalChanges(this)
                assertEquals(change,LibraryPreparationResult.Ineligible,rejected { LibraryPreparationProofQueries.claim(this,s.actionId,FIRST,SECOND) })
                assertEquals(before,LibraryPreparationQueries.totalChanges(this))
            }
            for(change in facts) f.store.assetTransaction {
                execSQL("DELETE FROM library_preparation_proof")
                execSQL("INSERT INTO library_preparation_proof VALUES ('${s.actionId}','$FIRST','$SECOND','${s.attemptId}','Unknown','Unsupported',1,1,NULL)")
                execSQL("UPDATE library_preparation_proof SET $change")
                val before=LibraryPreparationQueries.totalChanges(this)
                assertEquals(change,LibraryPreparationResult.Ineligible,rejected { LibraryPreparationProofQueries.fact(this,s.actionId,FIRST,SECOND) })
                assertEquals(before,LibraryPreparationQueries.totalChanges(this))
            }
        }
    }

    @Test fun pendingAndCompletedSameAttemptIsAnInconsistencyNotAResult() = runBlocking {
        fixture { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner)
            f.store.assetTransaction {
                execSQL("INSERT INTO library_preparation_proof_claim VALUES ('${s.actionId}','$FIRST','$SECOND','${s.attemptId}','${UUID.randomUUID()}')")
                execSQL("INSERT INTO library_preparation_proof VALUES ('${s.actionId}','$FIRST','$SECOND','${s.attemptId}','Unknown','Unsupported',1,1,NULL)")
                assertEquals(LibraryPreparationResult.ConstraintRefused,rejected { LibraryPreparationProofQueries.requireNoPending(this,s) })
            }
        }
    }

    @Test fun boundedPairCapacityCountsClaimAndCompletedOverlapOnce() = runBlocking {
        fixture { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner)
            f.store.assetTransaction {
                repeat(1024) { index ->
                    val root="z${index.toString().padStart(4,'0')}"; val old=UUID.randomUUID().toString()
                    execSQL("INSERT INTO library_root VALUES ('$root',NULL,NULL,'offline',1,NULL,NULL,NULL)")
                    execSQL("INSERT INTO scan_action_root VALUES ('${s.actionId}','$root',1,'offline','unavailable',NULL,NULL)")
                    execSQL("INSERT INTO library_preparation_proof_claim VALUES ('${s.actionId}','$FIRST','$root','$old','${UUID.randomUUID()}')")
                    execSQL("INSERT INTO library_preparation_proof VALUES ('${s.actionId}','$FIRST','$root','$old','Unknown','Unsupported',1,1,NULL)")
                }
                LibraryPreparationProofQueries.capacity(this,s.actionId,true)
                assertEquals(LibraryPreparationResult.CapacityRefused,rejected { LibraryPreparationProofQueries.capacity(this,s.actionId,false) })
                execSQL("INSERT INTO library_preparation_proof VALUES ('${s.actionId}','$FIRST','$SECOND','${UUID.randomUUID()}','Unknown','Unsupported',1,1,NULL)")
                assertEquals(LibraryPreparationResult.CapacityRefused,rejected { LibraryPreparationProofQueries.capacity(this,s.actionId,true) })
            }
        }
    }

    @Test fun capacityRejectsOversizedOrBlobKeysBeforeUnionMaterialization() = runBlocking {
        for(key in listOf("printf('%01025d',1)","X'616263'")) fixture { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=start(f,owner)
            f.store.assetTransaction {
                execSQL("INSERT INTO library_root VALUES ($key,NULL,NULL,'offline',1,NULL,NULL,NULL)")
                execSQL("INSERT INTO scan_action_root VALUES ('${s.actionId}',$key,1,'offline','unavailable',NULL,NULL)")
                execSQL("INSERT INTO library_preparation_proof_claim VALUES ('${s.actionId}','$FIRST',$key,'${UUID.randomUUID()}','${UUID.randomUUID()}')")
                val before=LibraryPreparationQueries.totalChanges(this)
                assertEquals(LibraryPreparationResult.Ineligible,rejected { LibraryPreparationProofQueries.capacity(this,s.actionId,true) })
                assertEquals(before,LibraryPreparationQueries.totalChanges(this))
            }
        }
    }

    private suspend fun rejected(block: suspend () -> Unit): LibraryPreparationResult? =
        try { block(); null } catch(failure: LibraryPreparationRejected) { failure.result }

    private suspend fun fixture(test: suspend (LibraryScanFixture) -> Unit) = withLibraryScanFixture { f ->
        f.entryDisplayName="game.rom"; f.overlap=true; f.roots(2)
        f.store.assetTransaction { execSQL("UPDATE library_root SET rootId=CASE WHEN treeDocumentId='root-0' THEN '$FIRST' ELSE '$SECOND' END") }
        assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames()); test(f)
    }
    private suspend fun start(f: LibraryScanFixture, owner: LibraryPreparationProgress): LibraryPreparationRow {
        val action=(ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
        return untilFile(owner,found(owner.begin(action.actionId)))
    }
    private suspend fun untilFile(owner: LibraryPreparationProgress, initial: LibraryPreparationRow): LibraryPreparationRow {
        var s=initial
        while(true) when(val next=advance(owner,s)) {
            is LibraryPreparationResult.NeedsOwnership -> return next.state
            else -> s=found(next)
        }
    }
    private suspend fun source(f: LibraryScanFixture, s: LibraryPreparationRow, selectedRoot: String?=null): SourceObservationDiscovery {
        val action=(ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
        val receipt=LibraryPreparationQueries.receipt(s)
        val row=f.store.assetTransaction { requireNotNull(CompletedScanObservationQueries.next(this,receipt,s.afterDocumentId)) }
        val owner=SourceObservationDiscovery.forStore(f.store)
        val selected=if(selectedRoot == null) receipt else f.store.assetTransaction { requireNotNull(ScanPublicationReceiptTransactions.receipt(this,selectedRoot)) }
        var result=owner.begin(action,selected,row.metadata.documentId)
        while(result is ActionDocumentDiscoveryResult.More) result=owner.next(result.token)
        assertTrue("Discovery: $result",result is ActionDocumentDiscoveryResult.Found)
        return owner
    }
    private fun checked(result: LibraryPreparationResult): LibraryPreparationResult.ProofChecked {
        assertTrue("Expected ProofChecked: $result",result is LibraryPreparationResult.ProofChecked); return result as LibraryPreparationResult.ProofChecked
    }
    private fun found(result: LibraryPreparationResult): LibraryPreparationRow {
        assertTrue("Expected Found: $result",result is LibraryPreparationResult.Found); return (result as LibraryPreparationResult.Found).state
    }
    private fun positive()=RootScopeProofVerifier { _,_ -> RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated }
    private fun id(value: String)=UUID.fromString(value)
    private suspend fun advance(owner: LibraryPreparationProgress,s: LibraryPreparationRow)=owner.advance(id(s.actionId),id(s.attemptId),s.preparationRevision)
    private suspend fun bind(owner: LibraryPreparationProgress,s: LibraryPreparationRow,source: SourceObservationDiscovery)=owner.bind(id(s.actionId),id(s.attemptId),s.preparationRevision,source)
    private suspend fun prove(owner: LibraryPreparationProgress,s: LibraryPreparationRow,source: SourceObservationDiscovery,verifier: RootScopeProofVerifier,reverse: Boolean=false)=
        owner.prove(id(s.actionId),id(s.attemptId),s.preparationRevision,source,if(reverse) SECOND else FIRST,if(reverse) FIRST else SECOND,verifier)
    private suspend fun epoch(f: LibraryScanFixture)=f.store.assetTransaction { requireNotNull(ProjectionEvidenceEpoch.current(this)) }
    companion object {
        private const val FIRST="00000000-0000-0000-0000-000000000001"
        private const val SECOND="00000000-0000-0000-0000-000000000002"
    }
}
