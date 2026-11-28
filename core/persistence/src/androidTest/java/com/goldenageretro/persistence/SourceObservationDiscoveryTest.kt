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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceObservationDiscoveryTest {
    @Test fun missingCapturedRootCannotDisappearFromFreshCompleteCoverage() = runBlocking {
        for (matches in listOf(setOf(0),setOf(0,1))) fixture(2,matches) { store,action,receipts ->
            store.assetTransaction { execSQL("DELETE FROM scan_action_root WHERE rootId='${receipts[1].rootId}'") }
            assertEquals(ActionDocumentDiscoveryResult.Ineligible,
                SourceObservationDiscovery.forStore(store).begin(action,receipts[0],DOCUMENT))
        }
    }

    @Test fun membershipOmissionsAtLookaheadAndLaterPagesNeverFinishCoverage() = runBlocking {
        for (missing in listOf(127,128,256)) fixture(257,setOf(0)) { store,action,receipts ->
            store.assetTransaction { execSQL("DELETE FROM scan_action_root WHERE rootId='${receipts[missing].rootId}'") }
            val owner=SourceObservationDiscovery.forStore(store)
            var result=owner.begin(action,receipts[0],DOCUMENT)
            while (result is ActionDocumentDiscoveryResult.More) result=owner.next(result.token)
            assertEquals(ActionDocumentDiscoveryResult.Ineligible,result)
        }
    }

    @Test fun sourceOwnershipRequiresEveryCurrentProofToChooseThisCandidate() = runBlocking {
        fixture(1,setOf(0)) { store,action,receipts ->
            val owner=SourceObservationDiscovery.forStore(store)
            owner.begin(action,receipts[0],DOCUMENT)
            val ready=SourceObservationOwnership.forStore(store).read(owner) as SourceObservationOwnershipResult.Ready
            val birth=SourceBirth(UUID.randomUUID(),ready.value)
            assertEquals(birth,SourceBirthCodec.decode(requireNotNull(SourceBirthCodec.encode(birth))))
            assertTrue(ready.value.proofs.isEmpty())
            assertEquals(LocalLibrarySourceKey("profile","fixture",DOCUMENT),ready.value.key)
        }
        for ((relation,index) in listOf(RootScopeRelation.Equal to 0,RootScopeRelation.FirstContainsSecond to 1,
            RootScopeRelation.SecondContainsFirst to 0)) fixture(3,setOf(0,1,2)) { store,action,receipts ->
            val candidate=receipts[index]
            val relations=store.rootScopeRelations()
            for (peer in receipts.filter { it!=candidate }) {
                val actual=if(relation==RootScopeRelation.Equal) RootScopeRelation.Equal else RootScopeRelation.SecondContainsFirst
                assertTrue(relations.record(candidate.rootId,peer.rootId,actual,RootScopeProofKind.ProviderValidated,null) is RootScopeRelationResult.Recorded)
            }
            val owner=SourceObservationDiscovery.forStore(store)
            owner.begin(action,candidate,DOCUMENT)
            val before=store.snapshot()
            val ready=SourceObservationOwnership.forStore(store).read(owner) as SourceObservationOwnershipResult.Ready
            val birth=SourceBirth(UUID.randomUUID(),ready.value)
            assertEquals(birth,SourceBirthCodec.decode(requireNotNull(SourceBirthCodec.encode(birth))))
            assertEquals(2,ready.value.proofs.size)
            assertEquals(candidate,ready.value.discovery.candidateReceipt)
            assertEquals(before,store.snapshot())
            val other=SourceObservationDiscovery.forStore(store)
            other.begin(action,receipts.first { it!=candidate },DOCUMENT)
            assertEquals(SourceObservationOwnershipResult.OwnershipUnresolved,SourceObservationOwnership.forStore(store).read(other))
        }
    }

    @Test fun missingDisjointUnknownNonProviderAndMalformedProofNeverAuthorizeOwnership() = runBlocking {
        val cases=listOf(null,RootScopeRelation.Disjoint to RootScopeProofKind.ProviderValidated,
            RootScopeRelation.Unknown to RootScopeProofKind.Unsupported,RootScopeRelation.Equal to RootScopeProofKind.Failed,
            RootScopeRelation.Equal to RootScopeProofKind.ProviderValidated)
        for (proof in cases) fixture(2,setOf(0,1)) { store,action,receipts ->
            if(proof!=null) {
                store.rootScopeRelations().record(receipts[0].rootId,receipts[1].rootId,proof.first,proof.second,null)
                if(proof==cases.last()) store.assetTransaction { execSQL("UPDATE root_scope_relation SET proofRevision=1.5") }
            }
            val owner=SourceObservationDiscovery.forStore(store)
            owner.begin(action,receipts[0],DOCUMENT)
            assertEquals(SourceObservationOwnershipResult.OwnershipUnresolved,SourceObservationOwnership.forStore(store).read(owner))
        }
    }

    @Test fun conflictingPeerMetadataAndProofCreatedAfterDiscoveryCannotBeHiddenByEditedResults() = runBlocking {
        for (value in listOf("25","NULL")) fixture(2,setOf(0,1)) { store,action,receipts ->
            store.rootScopeRelations().record(receipts[0].rootId,receipts[1].rootId,RootScopeRelation.Equal,RootScopeProofKind.ProviderValidated,null)
            store.assetTransaction { execSQL("UPDATE scan_observation SET sizeBytes=$value WHERE generationId='${receipts[1].generationId}'") }
            val owner=SourceObservationDiscovery.forStore(store)
            val found=owner.begin(action,receipts[0],DOCUMENT) as ActionDocumentDiscoveryResult.Found
            (found.value.entries as MutableList<ActionDocumentEntry>).removeAt(1)
            assertEquals(SourceObservationOwnershipResult.ConflictingMetadata,SourceObservationOwnership.forStore(store).read(owner))
        }
        fixture(2,setOf(0,1)) { store,action,receipts ->
            val stale=SourceObservationDiscovery.forStore(store); stale.begin(action,receipts[0],DOCUMENT)
            store.rootScopeRelations().record(receipts[0].rootId,receipts[1].rootId,RootScopeRelation.Equal,RootScopeProofKind.ProviderValidated,null)
            assertEquals(SourceObservationOwnershipResult.SourceRefused(ActionDocumentDiscoveryResult.Changed),SourceObservationOwnership.forStore(store).read(stale))
            val current=SourceObservationDiscovery.forStore(store); current.begin(action,receipts[0],DOCUMENT)
            assertTrue(SourceObservationOwnership.forStore(store).read(current) is SourceObservationOwnershipResult.Ready)
        }
    }

    @Test fun foreignStoreAndClosedDiscoveryCannotAuthorizeSourceIdentity() = runBlocking {
        fixture(1,setOf(0)) { first,action,receipts ->
            val owner=SourceObservationDiscovery.forStore(first); owner.begin(action,receipts[0],DOCUMENT)
            fixture(1,setOf(0)) { second,_,_ ->
                assertEquals(SourceObservationOwnershipResult.SourceRefused(ActionDocumentDiscoveryResult.StoreChanged),SourceObservationOwnership.forStore(second).read(owner))
            }
            val closed=SourceObservationDiscovery.forStore(first); closed.begin(action,receipts[0],DOCUMENT); closed.close()
            assertEquals(SourceObservationOwnershipResult.SourceRefused(ActionDocumentDiscoveryResult.Closed),SourceObservationOwnership.forStore(first).read(closed))
        }
    }

    @Test fun ordinaryUnknownDirectoryAndDescriptorObservationsKeepDistinctTypedCoverage() = runBlocking {
        for (name in listOf("game.rom","unknown","art.png","bios.bin","disc.cue","folder.cue")) {
            val mime=if(name=="folder.cue") "vnd.android.document/directory" else null
            fixture(1,setOf(0),displayName=name,mime=mime) { store,action,receipts ->
                val owner=SourceObservationDiscovery.forStore(store)
                val found=owner.begin(action,receipts[0],DOCUMENT) as ActionDocumentDiscoveryResult.Found
                assertNotNull(found.value.evidenceRevision)
                assertEquals(name,found.value.entries.single().observation.displayName)
                assertEquals(mime,found.value.entries.single().observation.mimeType)
                assertEquals(found,validate(store,owner))
                if(name!="disc.cue") assertFalse(ActionDocumentDiscovery.forStore(store).begin(action,receipts[0],DOCUMENT) is ActionDocumentDiscoveryResult.Found)
            }
        }
    }

    @Test fun allRootPagesAndSeventeenMatchesRemainBounded() = runBlocking {
        for (matches in listOf(1,17,18)) fixture(257,(0 until matches-1).toSet()+256) { store,action,receipts ->
            var visits=0
            val owner=SourceObservationDiscovery.forTesting(store,rootCheckpoint={ visits++ })
            var result=owner.begin(action,receipts.last(),DOCUMENT); var pages=1
            while(result is ActionDocumentDiscoveryResult.More) { result=owner.next(result.token); pages++ }
            if(matches==18) assertEquals(ActionDocumentDiscoveryResult.CapacityRefused,result)
            else {
                assertEquals(3,pages); assertEquals(257,visits)
                assertEquals(matches,(result as ActionDocumentDiscoveryResult.Found).value.entries.size)
                visits=0; assertEquals(result,validate(store,owner)); assertEquals(matches,visits)
            }
        }
    }

    @Test fun sourceClockInvalidatesChangedNegativeCoverageBetweenPagesAndAfterCompletion() = runBlocking {
        for (duringPages in listOf(true,false)) fixture(129,setOf(0)) { store,action,receipts ->
            val owner=SourceObservationDiscovery.forStore(store)
            var result=owner.begin(action,receipts[0],DOCUMENT) as ActionDocumentDiscoveryResult.More
            if(!duringPages) assertTrue(owner.next(result.token) is ActionDocumentDiscoveryResult.Found)
            store.assetTransaction {
                execSQL("INSERT INTO scan_observation(generationId,documentId,displayName) VALUES ('${receipts.last().generationId}','$DOCUMENT','new.rom')")
            }
            assertEquals(ActionDocumentDiscoveryResult.Changed,if(duringPages) owner.next(result.token) else validate(store,owner))
            assertEquals(ActionDocumentDiscoveryResult.Closed,validate(store,owner))
        }
    }

    @Test fun retainedSourceCoverageIsDefensiveAndCannotBeFabricatedByAnotherOwner() = runBlocking {
        fixture(2,setOf(0,1)) { store,action,receipts ->
            val owner=SourceObservationDiscovery.forStore(store); val fresh=SourceObservationDiscovery.forStore(store)
            val found=owner.begin(action,receipts[0],DOCUMENT) as ActionDocumentDiscoveryResult.Found
            (found.value.entries as MutableList<ActionDocumentEntry>).clear()
            val retained=validate(store,owner) as ActionDocumentDiscoveryResult.Found
            assertEquals(receipts,retained.value.entries.map { it.receipt })
            (retained.value.entries as MutableList<ActionDocumentEntry>).removeAt(0)
            assertEquals(2,(validate(store,owner) as ActionDocumentDiscoveryResult.Found).value.entries.size)
            assertEquals(ActionDocumentDiscoveryResult.Closed,validate(store,fresh))
            owner.close(); assertEquals(ActionDocumentDiscoveryResult.Closed,validate(store,owner))
        }
    }

    @Test fun genericWrapperCannotTurnDescriptorOwnerIntoGenericAuthority() = runBlocking {
        fixture(1,setOf(0),displayName="disc.cue",mime="application/x-cue") { store,action,receipts ->
            val descriptor=ActionDocumentDiscovery.forStore(store)
            val found=descriptor.begin(action,receipts[0],DOCUMENT) as ActionDocumentDiscoveryResult.Found
            assertNull(found.value.evidenceRevision)
            assertEquals(ActionDocumentDiscoveryResult.Ineligible,validate(store,SourceObservationDiscovery(descriptor)))
            val caller=currentCoroutineContext()
            assertTrue(store.assetTransaction { meta -> descriptor.validateCompletedInTransaction(this,meta,caller) } is ActionDocumentDiscoveryResult.Found)
            val generic=ActionDocumentDiscovery.forTesting(store,sourceMode=true)
            assertTrue(generic.begin(action,receipts[0],DOCUMENT) is ActionDocumentDiscoveryResult.Found)
            assertEquals(ActionDocumentDiscoveryResult.Ineligible,
                store.assetTransaction { meta -> generic.validateCompletedInTransaction(this,meta,caller) })
            assertTrue(store.assetTransaction { meta -> generic.validateSourceCompletedInTransaction(this,meta,caller) } is ActionDocumentDiscoveryResult.Found)
        }
    }

    @Test fun knownOtherNamespaceIsUnrelatedButMalformedOrOrphanEvidenceRefuses() = runBlocking {
        for (profile in listOf("other","profile","")) fixture(2,setOf(0,1),secondProfile=profile) { store,action,receipts ->
            val result=SourceObservationDiscovery.forStore(store).begin(action,receipts[0],DOCUMENT)
            if(profile.isEmpty()) assertEquals(ActionDocumentDiscoveryResult.Ineligible,result)
            else assertEquals(1,(result as ActionDocumentDiscoveryResult.Found).value.entries.size)
        }
        fixture(2,setOf(0)) { store,action,receipts ->
            store.assetTransaction { execSQL("INSERT INTO scan_descriptor_observation VALUES ('${receipts[1].generationId}','$DOCUMENT','bad','Cue')") }
            assertEquals(ActionDocumentDiscoveryResult.Changed,SourceObservationDiscovery.forStore(store).begin(action,receipts[0],DOCUMENT))
        }
        for (sql in listOf("UPDATE scan_observation SET sizeBytes=1.5", "UPDATE scan_observation SET displayName=char(0)",
            "DROP TRIGGER projection_evidence_platform_insert")) fixture(1,setOf(0)) { store,action,receipts ->
            store.assetTransaction { execSQL(sql) }
            assertEquals(ActionDocumentDiscoveryResult.Ineligible,SourceObservationDiscovery.forStore(store).begin(action,receipts[0],DOCUMENT))
        }
    }

    @Test fun wrongReplayedTokensAndIncompleteScopeCannotProvideCoverage() = runBlocking {
        fixture(257,setOf(0)) { store,action,receipts ->
            val owner=SourceObservationDiscovery.forStore(store); val other=SourceObservationDiscovery.forStore(store)
            val first=owner.begin(action,receipts[0],DOCUMENT) as ActionDocumentDiscoveryResult.More
            val foreign=other.begin(action,receipts[0],DOCUMENT) as ActionDocumentDiscoveryResult.More
            assertEquals(ActionDocumentDiscoveryResult.Changed,owner.next(foreign.token))
            assertEquals(ActionDocumentDiscoveryResult.Changed,owner.next(UUID.randomUUID()))
            assertEquals(ActionDocumentDiscoveryResult.Closed,validate(store,owner))
            val second=owner.next(first.token) as ActionDocumentDiscoveryResult.More
            assertEquals(ActionDocumentDiscoveryResult.Changed,owner.next(first.token))
            assertTrue(owner.next(second.token) is ActionDocumentDiscoveryResult.Found)
            store.assetTransaction { execSQL("UPDATE scan_action SET phase='partial'") }
            assertEquals(ActionDocumentDiscoveryResult.Ineligible,SourceObservationDiscovery.forStore(store).begin(action.copy(phase="partial"),receipts[0],DOCUMENT))
            other.close()
        }
    }

    @Test fun settingsDoNotInvalidateSourceButActionAllocatorReceiptAndStoreDo() = runBlocking {
        fixture(1,setOf(0)) { store,action,receipts ->
            val owner=SourceObservationDiscovery.forStore(store)
            val found=owner.begin(action,receipts[0],DOCUMENT)
            val state=store.snapshot()
            assertTrue(store.edit(EditCommand(state.generation,state.epoch,UUID.randomUUID(),"manual",listOf(FieldEdit(SettingKey.ManualFollow,0,false)))) is EditResult.Durable)
            assertEquals(found,validate(store,owner))
        }
        val changes=listOf("UPDATE scan_action SET actionRevision=actionRevision+1", "UPDATE scan_admission_meta SET nextSequence=nextSequence+1",
            "UPDATE scan_publication_receipt SET receiptRevision=receiptRevision+1", "UPDATE store_meta SET generation='${UUID.randomUUID()}'")
        for (sql in changes) fixture(1,setOf(0)) { store,action,receipts ->
            val owner=SourceObservationDiscovery.forStore(store); assertTrue(owner.begin(action,receipts[0],DOCUMENT) is ActionDocumentDiscoveryResult.Found)
            store.assetTransaction { execSQL(sql) }
            val expected=if(sql.startsWith("UPDATE store_meta")) ActionDocumentDiscoveryResult.StoreChanged else ActionDocumentDiscoveryResult.Changed
            assertEquals(expected,validate(store,owner))
        }
    }

    @Test fun busyCancellationAndCloseKeepActualDiscoveryOwnership() = runBlocking {
        fixture(1,setOf(0)) { store,action,receipts ->
            val entered=CompletableDeferred<Unit>(); val release=CompletableDeferred<Unit>()
            val owner=SourceObservationDiscovery.forTesting(store,beforePage={ entered.complete(Unit); release.await() })
            val pending=async { owner.begin(action,receipts[0],DOCUMENT) }; entered.await()
            assertEquals(ActionDocumentDiscoveryResult.Busy,validate(store,owner))
            owner.close(); release.complete(Unit)
            assertEquals(ActionDocumentDiscoveryResult.Cancelled,pending.await())
            val job=Job(); var result: ActionDocumentDiscoveryResult?=null
            val cancelled=SourceObservationDiscovery.forTesting(store,beforePage={ job.cancel() })
            try { withContext(job) { result=cancelled.begin(action,receipts[0],DOCUMENT) } } catch (_: CancellationException) { }
            assertEquals(ActionDocumentDiscoveryResult.Cancelled,result)
            assertEquals(ActionDocumentDiscoveryResult.Closed,validate(store,cancelled))
        }
    }

    private suspend fun validate(store: DurableStore, owner: SourceObservationDiscovery): ActionDocumentDiscoveryResult {
        val caller=currentCoroutineContext()
        return store.assetTransaction { meta -> owner.validateCompletedInTransaction(this,meta,caller) }
    }

    private suspend fun fixture(count: Int, matches: Set<Int>, secondProfile: String? = null, displayName: String = "unknown.rom", mime: String? = null,
        test: suspend (DurableStore, ScanActionSnapshot, List<ScanPublicationReceipt>) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-source-discovery-${UUID.randomUUID()}.db"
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
                        val digest = descriptorObservationEvidenceDigest(DOCUMENT, null, mime, displayName, 24, 99, 0)
                        usePrepared("INSERT INTO scan_observation(generationId,documentId,mimeType,displayName,sizeBytes,lastModifiedMillis,flags) VALUES (?,?,?,?,24,99,0)") {
                            it.bindText(1,generation.toString()); it.bindText(2,DOCUMENT)
                            mime?.let { value -> it.bindText(3,value) } ?: it.bindNull(3)
                            it.bindText(4,displayName); it.step()
                        }
                        DescriptorEligibility.grammarForDisplayName(displayName)?.let { grammar ->
                            execSQL("INSERT INTO scan_descriptor_observation VALUES ('$generation','$DOCUMENT','$digest','${grammar.name}')")
                        }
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

    companion object { private const val DOCUMENT="opaque:source" }
}
