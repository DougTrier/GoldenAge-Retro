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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompletedScanObservationPagesTest {
    @Test fun allMixedObservationsHaveExactlyOnePlaceInBoundedPages() = runBlocking {
        for (count in listOf(0,64,65,193)) fixture(count) { f ->
            val before=f.store.snapshot(); val clock=f.clock()
            val owner=CompletedScanObservationPages.forStore(f.store)
            var page=owner.begin(f.action,f.receipt) as CompletedObservationPageResult.Page
            val found=mutableListOf<CompletedScanObservation>(); var pages=0
            while (true) {
                pages++; assertTrue(page.observations.size<=64)
                assertEquals(clock,page.fence.evidenceRevision)
                assertEquals("profile",page.fence.root.descriptor.androidProfile)
                found+=page.observations
                val next=page.nextToken ?: break
                page=owner.next(next) as CompletedObservationPageResult.Page
            }
            assertEquals(maxOf(1,(count+63)/64),pages)
            assertEquals(f.rows,found.map { it.metadata })
            assertEquals(f.rows.count { it.displayName?.endsWith(".cue")==true },found.count { it.descriptorGrammar!=null })
            assertEquals(CompletedObservationPageResult.Closed,owner.next(UUID.randomUUID()))
            assertEquals(before,f.store.snapshot()); assertEquals(clock,f.clock())
        }
    }

    @Test fun foreignRandomReplayAndEditedPageCannotSubstituteThePrivateCursor() = runBlocking {
        fixture(193) { f ->
            val owner=CompletedScanObservationPages.forStore(f.store); val other=CompletedScanObservationPages.forStore(f.store)
            val first=owner.begin(f.action,f.receipt) as CompletedObservationPageResult.Page
            val foreign=other.begin(f.action,f.receipt) as CompletedObservationPageResult.Page
            assertEquals(CompletedObservationPageResult.Changed,owner.next(requireNotNull(foreign.nextToken)))
            assertEquals(CompletedObservationPageResult.Changed,owner.next(UUID.randomUUID()))
            assertEquals(CompletedObservationPageResult.Closed,owner.begin(f.action,f.receipt))
            (first.observations as MutableList<CompletedScanObservation>).clear()
            val second=owner.next(requireNotNull(first.nextToken)) as CompletedObservationPageResult.Page
            assertEquals(f.rows[64],second.observations.first().metadata)
            assertEquals(CompletedObservationPageResult.Changed,owner.next(first.nextToken))
            assertTrue(owner.next(requireNotNull(second.nextToken)) is CompletedObservationPageResult.Page)
            other.close(); assertEquals(CompletedObservationPageResult.Closed,other.next(foreign.nextToken))
        }
    }

    @Test fun anyCapturedSourceChangeInvalidatesRemainingPages() = runBlocking {
        val mutations=listOf(
            "UPDATE scan_observation SET displayName='changed' WHERE documentId='id-00000'",
            "DELETE FROM scan_observation WHERE documentId='id-00000'",
            "UPDATE library_root SET androidProfile='other'",
            "UPDATE scan_publication_receipt SET receiptRevision=receiptRevision+1",
            "UPDATE scan_action SET actionRevision=actionRevision+1",
            "UPDATE scan_admission_meta SET nextSequence=nextSequence+1",
            "UPDATE projection_evidence_epoch SET revision=revision+1",
            "UPDATE store_meta SET generation='${UUID.randomUUID()}'",
        )
        for (sql in mutations) fixture(65) { f ->
            val owner=CompletedScanObservationPages.forStore(f.store)
            val first=owner.begin(f.action,f.receipt) as CompletedObservationPageResult.Page
            f.store.assetTransaction { execSQL(sql) }
            assertEquals(sql,CompletedObservationPageResult.Changed,owner.next(requireNotNull(first.nextToken)))
            assertEquals(CompletedObservationPageResult.Closed,owner.next(first.nextToken))
        }
    }

    @Test fun ordinarySettingsEditDoesNotInvalidateSourcePages() = runBlocking {
        fixture(65) { f ->
            val owner=CompletedScanObservationPages.forStore(f.store)
            val first=owner.begin(f.action,f.receipt) as CompletedObservationPageResult.Page
            val state=f.store.snapshot()
            assertTrue(f.store.edit(EditCommand(state.generation,state.epoch,UUID.randomUUID(),"manual",
                listOf(FieldEdit(SettingKey.ManualFollow,0,false)))) is EditResult.Durable)
            assertEquals(first.fence,(owner.next(requireNotNull(first.nextToken)) as CompletedObservationPageResult.Page).fence)
        }
    }

    @Test fun malformedLookaheadMetadataOrJournalCannotBecomeTruncatedSuccess() = runBlocking {
        val mutations=listOf(
            "UPDATE scan_observation SET sizeBytes=1.5 WHERE documentId='id-00064'",
            "UPDATE scan_observation SET lastModifiedMillis=-1 WHERE documentId='id-00064'",
            "UPDATE scan_observation SET flags='invalid' WHERE documentId='id-00064'",
            "UPDATE scan_observation SET displayName=char(0)||'bad' WHERE documentId='id-00064'",
            "UPDATE scan_observation SET displayName=hex(zeroblob(3000)) WHERE documentId='id-00064'",
            "UPDATE scan_observation SET mimeType=hex(zeroblob(257)) WHERE documentId='id-00064'",
            "UPDATE scan_observation SET parentDocumentId='' WHERE documentId='id-00064'",
            "UPDATE scan_descriptor_observation SET evidenceDigest='bad'",
            "DELETE FROM scan_descriptor_observation",
            "INSERT INTO scan_descriptor_observation SELECT generationId,documentId,'bad','Cue' FROM scan_observation WHERE documentId='id-00000'",
            "UPDATE library_root SET providerAuthority=''",
            "DROP TRIGGER projection_evidence_platform_insert",
        )
        for (sql in mutations) fixture(65) { f ->
            f.store.assetTransaction { execSQL(sql) }
            // The existing registry fence detects a changed root before decoding that root's metadata.
            val expected=if (sql.startsWith("UPDATE library_root")) CompletedObservationPageResult.Changed else CompletedObservationPageResult.Ineligible
            assertEquals(sql,expected,CompletedScanObservationPages.forStore(f.store).begin(f.action,f.receipt))
        }
    }

    @Test fun malformedNamespaceCapturedBeforeActionAndMaximumUnicodePagesRemainBounded() = runBlocking {
        fixture(0,badNamespace=true) { f ->
            assertEquals(CompletedObservationPageResult.Ineligible,CompletedScanObservationPages.forStore(f.store).begin(f.action,f.receipt))
        }
        fixture(65) { f ->
            val name="\uD83C\uDFAE".repeat(2048)
            f.store.assetTransaction {
                execSQL("DELETE FROM scan_descriptor_observation")
                for (row in f.rows) usePrepared("UPDATE scan_observation SET documentId=?,parentDocumentId=?,mimeType=?,displayName=? WHERE documentId=?") {
                    it.bindText(1,row.documentId+"i".repeat(4096-row.documentId.length))
                    it.bindText(2,"p".repeat(4096)); it.bindText(3,"m".repeat(512)); it.bindText(4,name); it.bindText(5,row.documentId); it.step()
                }
            }
            val owner=CompletedScanObservationPages.forStore(f.store)
            val first=owner.begin(f.action,f.receipt) as CompletedObservationPageResult.Page
            assertEquals(64,first.observations.size)
            assertTrue(first.observations.all { it.metadata.displayName==name && it.metadata.documentId.length==4096 })
            val last=owner.next(requireNotNull(first.nextToken)) as CompletedObservationPageResult.Page
            assertEquals(1,last.observations.size); assertNull(last.nextToken)
        }
    }

    @Test fun exactMetadataLimitsPreserveEmptyNullAndLongUnknownNames() = runBlocking {
        fixture(1) { f ->
            val id="i".repeat(4096); val name="n".repeat(4096); val parent="p".repeat(4096)
            f.store.assetTransaction {
                usePrepared("UPDATE scan_observation SET documentId=?,parentDocumentId=?,displayName=?,mimeType=?") {
                    it.bindText(1,id); it.bindText(2,parent); it.bindText(3,name); it.bindText(4,"m".repeat(512)); it.step()
                }
            }
            val page=CompletedScanObservationPages.forStore(f.store).begin(f.action,f.receipt) as CompletedObservationPageResult.Page
            assertEquals(id,page.observations.single().metadata.documentId)
            assertEquals(name,page.observations.single().metadata.displayName)
            assertEquals(parent,page.observations.single().metadata.parentDocumentId)
            assertNull(page.observations.single().metadata.sizeBytes)
            f.store.assetTransaction { execSQL("UPDATE scan_observation SET mimeType='',displayName='',sizeBytes=0,lastModifiedMillis=0,flags=0") }
            val empty=CompletedScanObservationPages.forStore(f.store).begin(f.action,f.receipt) as CompletedObservationPageResult.Page
            assertEquals("",empty.observations.single().metadata.displayName)
            assertEquals("",empty.observations.single().metadata.mimeType)
            assertEquals(0L,empty.observations.single().metadata.sizeBytes)
        }
    }

    @Test fun incompleteRootAndWrongReceiptNeverReadAsEmptyButCompletedPartialRootIsReadable() = runBlocking {
        fixture(0) { f ->
            assertEquals(CompletedObservationPageResult.Changed,CompletedScanObservationPages.forStore(f.store).begin(f.action,f.receipt.copy(receiptRevision=2)))
            f.store.assetTransaction { execSQL("UPDATE scan_action SET phase='partial'") }
            assertTrue(CompletedScanObservationPages.forStore(f.store).begin(f.action.copy(phase="partial"),f.receipt) is CompletedObservationPageResult.Page)
            f.store.assetTransaction { execSQL("UPDATE scan_generation SET state='staging'") }
            assertEquals(CompletedObservationPageResult.Changed,CompletedScanObservationPages.forStore(f.store).begin(f.action.copy(phase="partial"),f.receipt))
        }
    }

    @Test fun concurrentCloseAndCallerCancellationNeverExposeLatePages() = runBlocking {
        fixture(65) { f ->
            val entered=CompletableDeferred<Unit>(); val release=CompletableDeferred<Unit>()
            val owner=CompletedScanObservationPages.forTesting(f.store) { entered.complete(Unit); release.await() }
            val pending=async { owner.begin(f.action,f.receipt) }; entered.await()
            assertEquals(CompletedObservationPageResult.Busy,owner.next(UUID.randomUUID()))
            owner.close(); release.complete(Unit)
            assertEquals(CompletedObservationPageResult.Cancelled,pending.await())
            val job=Job(); var result: CompletedObservationPageResult?=null
            val cancelled=CompletedScanObservationPages.forTesting(f.store) { job.cancel() }
            try { withContext(job) { result=cancelled.begin(f.action,f.receipt) } } catch (_: CancellationException) { }
            assertEquals(CompletedObservationPageResult.Cancelled,result)
            assertEquals(CompletedObservationPageResult.Closed,cancelled.next(UUID.randomUUID()))
        }
    }

    private class Fixture(val store: DurableStore, val action: ScanActionSnapshot, val receipt: ScanPublicationReceipt, val rows: List<ScanObservation>) {
        suspend fun clock()=store.assetTransaction { requireNotNull(ProjectionEvidenceEpoch.current(this)) }
    }

    /** Controlled durable scan facts; actual scanner integration is covered separately. */
    private suspend fun fixture(count: Int, badNamespace: Boolean=false, test: suspend (Fixture) -> Unit) {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="persistence-test-complete-observations-${UUID.randomUUID()}.db"
        val store=DurableStore.open(context,name); val generation=UUID.randomUUID()
        val receipt=ScanPublicationReceipt("root",generation,1,1)
        val rows=(0 until count).map { index ->
            val names=listOf("opaque.unknown","game.bin","disc.cue","folder.cue","art.png","bios.bin","game (Hack).rom")
            ScanObservation("id-${index.toString().padStart(5,'0')}","root",if(index%7==3) "vnd.android.document/directory" else null,names[index%7],null,null,null)
        }
        try {
            store.assetTransaction {
                execSQL("INSERT INTO library_root VALUES ('root',NULL,'content://fixture/tree/root','available',1,'profile','fixture','root')")
                execSQL("INSERT INTO scan_generation(generationId,rootId,rootAvailabilityRevision,state,attempt,cleanupRevision,rootGrantUri,rootAndroidProfile,rootProviderAuthority,rootTreeDocumentId) VALUES ('$generation','root',1,'complete_staged',1,0,'content://fixture/tree/root','profile','fixture','root')")
                execSQL("INSERT INTO scan_publication_receipt VALUES ('root','$generation',1,1)")
                execSQL("INSERT INTO scan_admission_checkpoint(rootId,generationId,sequence,checkpointRevision,attemptsStarted,retryDelayMillis,phase,terminalReason) VALUES ('root','$generation',1,1,1,0,'terminal','completed_frontier')")
                execSQL("INSERT INTO scan_descriptor_observation_state VALUES ('$generation','available')")
                execSQL("INSERT OR REPLACE INTO scan_admission_meta VALUES (1,2)")
                for (row in rows) {
                    usePrepared("INSERT INTO scan_observation(generationId,documentId,parentDocumentId,mimeType,displayName) VALUES (?,?,'root',?,?)") {
                        it.bindText(1,generation.toString()); it.bindText(2,row.documentId)
                        row.mimeType?.let { mime -> it.bindText(3,mime) } ?: it.bindNull(3)
                        it.bindText(4,requireNotNull(row.displayName)); it.step()
                    }
                    val grammar=row.displayName?.let(DescriptorEligibility::grammarForDisplayName)
                    if (grammar!=null) {
                        val digest=descriptorObservationEvidenceDigest(row.documentId,row.parentDocumentId,row.mimeType,row.displayName,null,null,null)
                        execSQL("INSERT INTO scan_descriptor_observation VALUES ('$generation','${row.documentId}','$digest','${grammar.name}')")
                    }
                }
            }
            if (badNamespace) store.assetTransaction {
                execSQL("UPDATE library_root SET providerAuthority=''")
                execSQL("UPDATE scan_generation SET rootProviderAuthority=''")
            }
            val membership=ScanActionMembership.forStore(store)
            var action=(membership.begin(UUID.randomUUID()) as ScanActionMembershipResult.Found).action
            while (action.phase=="collecting") action=(membership.captureNext(action.actionId,action.revision) as ScanActionMembershipResult.Found).action
            store.assetTransaction { execSQL("UPDATE scan_action_root SET phase='completed',requestedGenerationId='$generation',receiptRevision=1") }
            action=(ScanActionProgress.forStore(store).barrier(action.actionId,action.revision) as ScanActionProgressResult.Barrier).action
            test(Fixture(store,action,receipt,rows))
        } finally { store.close(); deleteTestDatabase(context,name) }
    }
}
