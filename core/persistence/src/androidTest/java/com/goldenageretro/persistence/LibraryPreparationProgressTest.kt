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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryPreparationProgressTest {
    @Test fun pairedRootPagesAndEmptyRootsFinishExactlyOnce() = runBlocking {
        for (count in listOf(0,1,128,129)) fixture(count) { f ->
            val before = f.clock()
            val owner = LibraryPreparationProgress.forStore(f.store)
            var s = found(owner.begin(f.action.actionId))
            assertEquals(before+1,s.evidenceRevision)
            var steps = 1
            while (s.phase == "roots") { s = found(f.advance(owner,s)); steps++ }
            assertEquals(count.toLong(),s.capturedRootCount)
            assertNull(s.afterRootId)
            assertEquals(if (count > 128) 3 else 2,steps)
            while (s.phase != "complete") { s = found(f.advance(owner,s)); steps++ }
            assertEquals(count.toLong(),s.completedRootCount)
            assertEquals(0L,s.observationCount)
            assertEquals(before+steps,s.evidenceRevision)
            assertEquals(s,found(f.advance(owner,s)))
            assertEquals(s,found(owner.begin(f.action.actionId)))
            assertEquals(s.evidenceRevision,f.clock())
        }
    }

    @Test fun directoriesCommitWithCursorAcrossPageSizesAndSqlUnicodeOrder() = runBlocking {
        for (count in listOf(0,64,65,193)) fixture(1,count) { f ->
            val owner = LibraryPreparationProgress.forStore(f.store)
            var s = f.observations(owner)
            val ordered = f.store.assetTransaction {
                usePrepared("SELECT documentId FROM scan_observation ORDER BY documentId") {
                    buildList { while (it.step()) add(it.getText(0)) }
                }
            }
            for ((index,id) in ordered.withIndex()) {
                val prior=s
                s=found(f.advance(owner,s))
                assertEquals(id,s.afterDocumentId)
                assertEquals(index+1L,s.directoryCount)
                assertEquals(s.directoryCount,s.observationCount)
                assertEquals(prior.evidenceRevision+2,s.evidenceRevision)
                assertEquals(LibraryPreparationResult.Changed,f.advance(owner,prior))
            }
            while (s.phase != "complete") s=found(f.advance(owner,s))
            assertEquals(count.toLong(),f.count("library_preparation_item"))
            assertEquals(0L,f.count("game_identity"))
            assertEquals(count.toLong(),f.count("scan_observation"))
            assertEquals(0L,s.boundCount); assertEquals(0L,s.unresolvedCount)
        }
    }

    @Test fun ordinaryUnknownAndDescriptorFilesCannotSkipOwnership() = runBlocking {
        for (name in listOf("game.bin","mystery.unknown","playlist.m3u")) fixture(1,1,false,name) { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=f.observations(owner)
            val result=f.advance(owner,s) as LibraryPreparationResult.NeedsOwnership
            assertEquals(s,result.state); assertEquals(name,result.observation.metadata.displayName)
            assertEquals(s.evidenceRevision,f.clock())
            assertEquals(result,f.advance(owner,s))
            assertEquals(s,found(owner.inspect(f.action.actionId)))
            assertEquals(0L,f.count("library_preparation_item")); assertEquals(0L,f.count("game_identity"))
        }
    }

    @Test fun reopenedOwnerResumesAndExplicitRestartRetagsWithoutDuplicating() = runBlocking {
        fixture(1,2) { f ->
            var owner=LibraryPreparationProgress.forStore(f.store)
            val start=f.observations(owner)
            val first=found(f.advance(owner,start)); owner.close()
            assertEquals(LibraryPreparationResult.Closed,f.advance(owner,first))
            f.reopen(); owner=LibraryPreparationProgress.forStore(f.store)
            assertEquals(first,found(owner.inspect(f.action.actionId)))
            assertEquals(first,found(owner.begin(f.action.actionId)))
            var next=found(f.advance(owner,first))
            assertEquals(2L,next.directoryCount)
            assertEquals(LibraryPreparationResult.Changed,owner.restart(f.action.actionId,UUID.randomUUID(),next.preparationRevision))
            val oldAttempt=next.attemptId
            next=found(owner.restart(f.action.actionId,UUID.fromString(next.attemptId),next.preparationRevision))
            assertNotEquals(oldAttempt,next.attemptId); assertEquals(0L,next.observationCount)
            assertEquals(2L,f.count("library_preparation_item","attemptId='$oldAttempt'"))
            while (next.phase != "complete") next=found(f.advance(owner,next))
            assertEquals(2L,f.count("library_preparation_item")); assertEquals(0L,f.count("library_preparation_item","attemptId='$oldAttempt'"))
            assertEquals(2L,next.directoryCount)
        }
    }

    @Test fun omittedMembersAndPartialUnavailableOrIncompleteRootsNeverComplete() = runBlocking {
        val mutations=listOf("DELETE FROM scan_action_root WHERE rootId='root-00000'",
            "UPDATE scan_action SET phase='partial'", "UPDATE scan_action_root SET availability='unavailable'",
            "UPDATE scan_generation SET state='scanning'", "DELETE FROM scan_descriptor_observation_state",
            "UPDATE scan_action_root SET receiptRevision=1.5", "UPDATE scan_publication_receipt SET receiptRevision=2")
        for (sql in mutations) fixture(1) { f ->
            f.sql(sql)
            val owner=LibraryPreparationProgress.forStore(f.store)
            val begin=owner.begin(f.action.actionId)
            if (begin is LibraryPreparationResult.Found) {
                assertFalse(f.advance(owner,begin.state) is LibraryPreparationResult.Found)
                assertEquals(begin.state,found(owner.inspect(f.action.actionId)))
            } else assertFalse(begin is LibraryPreparationResult.NeedsOwnership)
            assertEquals(0L,f.count("library_preparation_item"))
        }
    }

    @Test fun sourceRegistryAllocatorActionAndEpochChangesRequireExplicitFreshAttempt() = runBlocking {
        val mutations=listOf("UPDATE scan_observation SET displayName='changed'", "UPDATE scan_admission_meta SET nextSequence=nextSequence+1",
            "UPDATE scan_action SET actionRevision=actionRevision+1", "UPDATE projection_evidence_epoch SET revision=revision+1")
        for (sql in mutations) fixture(1,1) { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=f.observations(owner)
            f.sql(sql)
            assertEquals(LibraryPreparationResult.Changed,f.advance(owner,s))
            assertEquals(LibraryPreparationResult.Changed,owner.begin(f.action.actionId))
            assertEquals(s,found(owner.inspect(f.action.actionId)))
            val fresh=found(owner.restart(f.action.actionId,UUID.fromString(s.attemptId),s.preparationRevision))
            assertNotEquals(s.attemptId,fresh.attemptId); assertEquals("roots",fresh.phase)
        }
        fixture(1) { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=found(owner.begin(f.action.actionId))
            f.sql("UPDATE library_root SET availabilityRevision=2")
            assertEquals(LibraryPreparationResult.Changed,f.advance(owner,s))
            assertEquals(LibraryPreparationResult.Changed,owner.restart(f.action.actionId,UUID.fromString(s.attemptId),s.preparationRevision))
        }
    }

    @Test fun malformedTypedProgressIsNotMissingOrRestartable() = runBlocking {
        val columns=listOf("attemptId='bad'", "ownerGeneration=zeroblob(36)", "preparationRevision=1.5", "registryRevision=-1",
            "afterRootId=zeroblob(2)", "afterDocumentId=zeroblob(2)", "currentReceiptRevision=1.5", "phase='complete'",
            "capturedRootCount=-1", "directoryCount=1", "observationCount=9223372036854775807,boundCount=9223372036854775807,directoryCount=1")
        for (change in columns) fixture(1) { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=found(owner.begin(f.action.actionId))
            // Complete is structurally valid only for an actually empty state; make the count disagree.
            f.sql("UPDATE library_preparation SET $change${if(change=="phase='complete'") ",capturedRootCount=1" else ""}")
            assertFalse(owner.inspect(f.action.actionId) is LibraryPreparationResult.Found)
            assertFalse(owner.restart(f.action.actionId,UUID.fromString(s.attemptId),s.preparationRevision) is LibraryPreparationResult.Found)
        }
    }

    @Test fun ignoredAbortedAlteredAndExtraStateWritesRollBack() = runBlocking {
        for (insert in listOf(true,false)) for (body in listOf("SELECT RAISE(IGNORE)","SELECT RAISE(ABORT,'injected')",
            "UPDATE library_preparation SET preparationRevision=preparationRevision+7 WHERE actionId=NEW.actionId",
            "UPDATE scan_admission_meta SET nextSequence=nextSequence+1")) fixture(1) { f ->
            val owner=LibraryPreparationProgress.forStore(f.store)
            val before=if(insert) null else found(owner.begin(f.action.actionId))
            val clock=f.clock()
            f.sql("CREATE TRIGGER preparation_failure ${if(body.startsWith("SELECT")) "BEFORE" else "AFTER"} ${if(insert) "INSERT" else "UPDATE"} ON library_preparation BEGIN $body; END")
            val result=if(before==null) owner.begin(f.action.actionId) else f.advance(owner,before)
            assertFalse("$insert / $body / $result",result is LibraryPreparationResult.Found)
            assertEquals(clock,f.clock())
            if(before==null) assertEquals(LibraryPreparationResult.Missing,owner.inspect(f.action.actionId))
            else assertEquals(before,found(owner.inspect(f.action.actionId)))
        }
    }

    @Test fun rejectedDirectoryOrLaterStateWriteLeavesNoItemAndNoCursor() = runBlocking {
        for ((table,event,body) in listOf(Triple("library_preparation_item","BEFORE INSERT","SELECT RAISE(IGNORE)"),
            Triple("library_preparation_item","BEFORE INSERT","SELECT RAISE(ABORT,'injected')"),
            Triple("library_preparation_item","AFTER INSERT","UPDATE library_preparation_item SET reason='altered'"),
            Triple("library_preparation","BEFORE UPDATE","SELECT RAISE(IGNORE)"),
            Triple("library_preparation","AFTER UPDATE","UPDATE scan_admission_meta SET nextSequence=nextSequence+1"))) fixture(1,1) { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=f.observations(owner)
            f.sql("CREATE TRIGGER preparation_failure $event ON $table BEGIN $body; END")
            assertFalse(f.advance(owner,s) is LibraryPreparationResult.Found)
            assertEquals(s,found(owner.inspect(f.action.actionId)))
            assertEquals(s.evidenceRevision,f.clock()); assertEquals(0L,f.count("library_preparation_item"))
        }
    }

    @Test fun closeAndCallerCancellationAtEveryWriteCutRollBack() = runBlocking {
        for (cut in listOf("validated","item","state","commit")) for (cancel in listOf(false,true)) fixture(1,1) { f ->
            val s=f.observations(LibraryPreparationProgress.forStore(f.store)); val job=Job()
            lateinit var owner: LibraryPreparationProgress
            owner=LibraryPreparationProgress.forTesting(f.store) { _, point -> if(point==cut) { if(cancel) job.cancel() else owner.close() } }
            var result: LibraryPreparationResult?=null
            if(cancel) try { withContext(job) { result=f.advance(owner,s) } } catch (_: CancellationException) { }
            else result=f.advance(owner,s)
            assertEquals(LibraryPreparationResult.Cancelled,result)
            assertEquals(s,found(LibraryPreparationProgress.forStore(f.store).inspect(f.action.actionId)))
            assertEquals(s.evidenceRevision,f.clock()); assertEquals(0L,f.count("library_preparation_item"))
        }
    }

    @Test fun busyAndLateStoreOrSourceMutationCannotCommit() = runBlocking {
        fixture(1,1) { f ->
            val s=f.observations(LibraryPreparationProgress.forStore(f.store))
            val entered=CompletableDeferred<Unit>(); val release=CompletableDeferred<Unit>()
            val owner=LibraryPreparationProgress.forTesting(f.store) { _, point -> if(point=="validated") { entered.complete(Unit); release.await() } }
            val pending=async { f.advance(owner,s) }; entered.await()
            assertEquals(LibraryPreparationResult.Busy,f.advance(owner,s))
            owner.close(); release.complete(Unit)
            assertEquals(LibraryPreparationResult.Cancelled,pending.await())
        }
        for (mutation in listOf("UPDATE scan_observation SET displayName='late'", "UPDATE store_meta SET generation='${UUID.randomUUID()}'")) fixture(1,1) { f ->
            val s=f.observations(LibraryPreparationProgress.forStore(f.store))
            val owner=LibraryPreparationProgress.forTesting(f.store) { db, point -> if(point=="commit") db.execSQL(mutation) }
            assertFalse(f.advance(owner,s) is LibraryPreparationResult.Found)
            assertEquals(s,found(owner.inspect(f.action.actionId)))
            assertEquals(s.evidenceRevision,f.clock()); assertEquals(0L,f.count("library_preparation_item"))
        }
    }

    @Test fun deniedExpiredAndOverflowGrowthNeverAdvances() = runBlocking {
        fixture(1,1) { f ->
            var sampled=0L
            val denied=LibraryPreparationProgress.forTesting(f.store,ReconciliationGrowthBudget({ sampled=it; false }))
            assertEquals(LibraryPreparationResult.CapacityRefused,denied.begin(f.action.actionId))
            assertEquals(8_126_464L,sampled)
            val s=f.observations(LibraryPreparationProgress.forStore(f.store))
            assertEquals(s,found(denied.begin(f.action.actionId)))
            assertEquals(LibraryPreparationResult.CapacityRefused,f.advance(denied,s))
            var now=1L
            val expired=LibraryPreparationProgress.forTesting(f.store,ReconciliationGrowthBudget({ true },{ now })) { _, point -> if(point=="state") now=30_000_000_002L }
            assertEquals(LibraryPreparationResult.CapacityRefused,f.advance(expired,s))
            assertEquals(s,found(denied.inspect(f.action.actionId))); assertEquals(0L,f.count("library_preparation_item"))
            f.sql("UPDATE library_preparation SET evidenceRevision=9223372036854775805")
            f.store.assetTransaction {
                val guard=usePrepared("SELECT sql FROM sqlite_master WHERE name='projection_evidence_guard_update'") { check(it.step()); it.getText(0) }
                execSQL("DROP TRIGGER projection_evidence_guard_update")
                execSQL("UPDATE projection_evidence_epoch SET revision=9223372036854775805")
                execSQL(guard)
            }
            val almost=found(denied.inspect(f.action.actionId))
            assertEquals(LibraryPreparationResult.CapacityRefused,f.advance(LibraryPreparationProgress.forStore(f.store),almost))
            assertEquals(almost,found(denied.inspect(f.action.actionId)))
        }
    }

    @Test fun foreignCasAndAlteredReturnedSnapshotCannotAdvanceTheSavedCursor() = runBlocking {
        fixture(1,2) { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=f.observations(owner)
            assertEquals(LibraryPreparationResult.Changed,owner.advance(f.action.actionId,UUID.randomUUID(),s.preparationRevision))
            assertEquals(LibraryPreparationResult.Changed,owner.advance(f.action.actionId,UUID.fromString(s.attemptId),s.preparationRevision+1))
            val copy=s.copy(afterDocumentId="zzzz",directoryCount=99,observationCount=99,evidenceRevision=Long.MAX_VALUE-1)
            val next=found(f.advance(owner,copy))
            assertEquals("\uE000",next.afterDocumentId)
            assertEquals(1L,next.directoryCount)
            assertEquals(s.evidenceRevision+2,next.evidenceRevision)
        }
    }

    @Test fun missingClockDefinitionsAndOldStoreOwnersAreRefused() = runBlocking {
        fixture(1,1) { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=f.observations(owner)
            f.sql("DROP TRIGGER projection_evidence_library_preparation_item_insert")
            assertEquals(LibraryPreparationResult.Ineligible,f.advance(owner,s))
            assertEquals(s,found(owner.inspect(f.action.actionId)))
            assertEquals(0L,f.count("library_preparation_item"))
        }
        fixture(1) { f ->
            val owner=LibraryPreparationProgress.forStore(f.store); val s=found(owner.begin(f.action.actionId))
            f.sql("UPDATE store_meta SET generation='${UUID.randomUUID()}'")
            assertEquals(LibraryPreparationResult.StoreChanged,f.advance(owner,s))
            val replacement=LibraryPreparationProgress.forStore(f.store)
            assertEquals(LibraryPreparationResult.StoreChanged,replacement.begin(f.action.actionId))
            val next=found(replacement.restart(f.action.actionId,UUID.fromString(s.attemptId),s.preparationRevision))
            assertNotEquals(s.ownerGeneration,next.ownerGeneration)
            assertNotEquals(s.attemptId,next.attemptId)
        }
    }

    @Test fun realControlledScannerFeedsPreparationWithoutAdditionalProviderCalls() = runBlocking {
        withLibraryScanFixture { f ->
            f.includeDescriptor=false; f.folderDepth=2; f.roots(2)
            val controller=f.controller()
            try {
                controller.scanGames()
                val action=(ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
                assertEquals("ready",action.phase)
                val queries=f.queries.get(); val opens=f.opens.get()
                val owner=LibraryPreparationProgress.forStore(f.store)
                var s=found(owner.begin(action.actionId))
                while(s.phase!="complete") s=found(owner.advance(action.actionId,UUID.fromString(s.attemptId),s.preparationRevision))
                assertEquals(4L,s.directoryCount); assertEquals(2L,s.completedRootCount)
                assertEquals(queries,f.queries.get()); assertEquals(opens,f.opens.get()); assertEquals(0L,f.count("game_identity"))
            } finally { controller.stop() }
        }
    }

    private fun found(result: LibraryPreparationResult): LibraryPreparationRow {
        assertTrue("Expected Found, got $result",result is LibraryPreparationResult.Found)
        return (result as LibraryPreparationResult.Found).state
    }
    private inner class Fixture(var store: DurableStore, val name: String, val action: ScanActionSnapshot) {
        suspend fun advance(owner: LibraryPreparationProgress, s: LibraryPreparationRow) = owner.advance(action.actionId,UUID.fromString(s.attemptId),s.preparationRevision)
        suspend fun observations(owner: LibraryPreparationProgress): LibraryPreparationRow {
            var s=found(owner.begin(action.actionId))
            while(s.phase!="observations") s=found(advance(owner,s))
            return s
        }
        suspend fun sql(sql: String) { store.assetTransaction { execSQL(sql) } }
        suspend fun clock()=store.assetTransaction { requireNotNull(ProjectionEvidenceEpoch.current(this)) }
        suspend fun count(table: String, where: String="1=1")=store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM $table WHERE $where") { check(it.step()); it.getLong(0) }
        }
        suspend fun reopen() { store.close(); store=DurableStore.open(InstrumentationRegistry.getInstrumentation().targetContext,name) }
    }
    /** Controlled completed source facts; the scanner integration above qualifies the actual intake boundary. */
    private suspend fun fixture(roots: Int, documents: Int=0, directories: Boolean=true, displayName: String="folder", test: suspend (Fixture) -> Unit) {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="persistence-test-preparation-${UUID.randomUUID()}.db"
        val store=DurableStore.open(context,name)
        var fixture: Fixture?=null
        try {
            store.assetTransaction {
                execSQL("INSERT OR REPLACE INTO scan_admission_meta VALUES (1,${roots+1})")
                repeat(roots) { index ->
                    val root="root-${index.toString().padStart(5,'0')}"; val generation=UUID.randomUUID()
                    execSQL("INSERT INTO library_root VALUES ('$root',NULL,'content://fixture/tree/$root','available',1,'profile','fixture','$root')")
                    execSQL("INSERT INTO scan_generation(generationId,rootId,rootAvailabilityRevision,state,attempt,cleanupRevision,rootGrantUri,rootAndroidProfile,rootProviderAuthority,rootTreeDocumentId) VALUES ('$generation','$root',1,'complete_staged',1,0,'content://fixture/tree/$root','profile','fixture','$root')")
                    execSQL("INSERT INTO scan_publication_receipt VALUES ('$root','$generation',1,1)")
                    execSQL("INSERT INTO scan_admission_checkpoint(rootId,generationId,sequence,checkpointRevision,attemptsStarted,retryDelayMillis,phase,terminalReason) VALUES ('$root','$generation',${index+1},1,1,0,'terminal','completed_frontier')")
                    execSQL("INSERT INTO scan_descriptor_observation_state VALUES ('$generation','available')")
                    repeat(documents) { ordinal ->
                        val document=when(ordinal) { 0 -> "\uE000"; 1 -> "\uD800\uDC00"; else -> "doc-${ordinal.toString().padStart(5,'0')}" }
                        val mime=if(directories) "vnd.android.document/directory" else null
                        usePrepared("INSERT INTO scan_observation(generationId,documentId,parentDocumentId,mimeType,displayName) VALUES (?,?,?,?,?)") {
                            it.bindText(1,generation.toString()); it.bindText(2,document); it.bindText(3,root)
                            if(mime==null) it.bindNull(4) else it.bindText(4,mime)
                            it.bindText(5,displayName); it.step()
                        }
                        val grammar=DescriptorEligibility.grammarForDisplayName(displayName)
                        if(grammar!=null) {
                            val digest=descriptorObservationEvidenceDigest(document,root,mime,displayName,null,null,null)
                            usePrepared("INSERT INTO scan_descriptor_observation VALUES (?,?,?,?)") {
                                it.bindText(1,generation.toString()); it.bindText(2,document); it.bindText(3,digest); it.bindText(4,grammar.name); it.step()
                            }
                        }
                    }
                }
            }
            val membership=ScanActionMembership.forStore(store)
            var action=(membership.begin(UUID.randomUUID()) as ScanActionMembershipResult.Found).action
            while(action.phase=="collecting") action=(membership.captureNext(action.actionId,action.revision) as ScanActionMembershipResult.Found).action
            store.assetTransaction { execSQL("UPDATE scan_action_root SET phase='completed',receiptRevision=1,requestedGenerationId=(SELECT generationId FROM scan_publication_receipt r WHERE r.rootId=scan_action_root.rootId)") }
            action=(ScanActionProgress.forStore(store).barrier(action.actionId,action.revision) as ScanActionProgressResult.Barrier).action
            fixture=Fixture(store,name,action); test(fixture)
        } finally { (fixture?.store ?: store).close(); deleteTestDatabase(context,name) }
    }
}
