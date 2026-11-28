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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Actual scanner and descriptor/preparation pipeline; incomplete providers supply no replacement evidence. */
@RunWith(AndroidJUnit4::class)
class LibraryPartialPublicationTest {
    @Test fun freshZeroRootActionPublishesCompleteEmptyWithoutInventedWork() = runBlocking {
        withLibraryScanFixture { f ->
            val empty=publish(f)
            assertEquals(1L,empty.completeScope); assertEquals(0L,empty.rootCount)
            assertEquals(0L,counts(f,empty).entryCount); assertTrue(snapshot(f).completeScope)
            assertEquals(0L,f.count("scan_generation")); assertEquals(0L,f.count("scan_admission_checkpoint"))
            assertEquals(1L,f.store.assetTransaction { ScanAdmissionSequence.observe(this) })
            assertEquals(0,f.queries.get()); assertEquals(0,f.opens.get())
        }
    }

    @Test fun presentParentPreservesUnavailableStateWhileChosenChildOwnerRemainsUnknown() = runBlocking {
        withLibraryScanFixture { f ->
            f.overlap=true; f.outerPlaylist=true; f.roots(2)
            val original=publish(f)
            assertEquals(1L,counts(f,original).entryCount)
            availability(f,"root-1","unavailable")
            val absent=publish(f)
            assertEquals(1L,counts(f,absent).unavailableCount)
            val parent=rows(f,absent).single { it.base.documentId=="root-0-outer" }
            assertEquals(1L,parent.unavailable)
            availability(f,"root-1","available"); f.deniedRoots=setOf("root-1")
            val unknown=publish(f)
            val retained=rows(f,unknown).single { it.base.gameId==parent.base.gameId }
            assertEquals(1L,retained.unavailable); assertEquals(original.buildId,retained.base.buildId)
            assertEquals(1L,counts(f,unknown).unavailableCount)
            f.deniedRoots=emptySet(); assertEquals(0L,counts(f,publish(f)).unavailableCount)
        }
    }

    @Test fun independentHealthyRootUpdatesWhileFailedRootRetainsItsOriginalGroup() = runBlocking {
        withLibraryScanFixture { f ->
            f.separateAuthorities=true; f.roots(2)
            val old=publish(f); val oldRows=rows(f,old); val settings=f.store.snapshot()
            f.deniedRoots=setOf("root-1"); f.extraOrdinaryDocuments=1
            val next=publish(f); val current=rows(f,next)
            assertEquals(0L,next.completeScope); assertEquals(3L,counts(f,next).entryCount)
            assertEquals(0L,counts(f,next).unavailableCount)
            assertEquals(2,current.count { it.selection?.mode=="retained" })
            assertTrue(current.filter { it.base.documentId.startsWith("root-0-") }.all { it.base.buildId==next.buildId })
            assertTrue(current.filter { it.base.documentId.startsWith("root-1-") }.all { it.base.buildId==old.buildId })
            assertEquals(oldRows,rows(f,old)); assertEquals(settings,f.store.snapshot())
            assertRetainRoot(f,next,"root-1","available")
            assertEquals(0L,f.count("library_projection_input","buildId='${next.buildId}' AND rootId IN (SELECT rootId FROM library_root WHERE treeDocumentId='root-1')"))
            assertFalse(snapshot(f).completeScope)
            f.deniedRoots=emptySet()
            val recovered=publish(f)
            assertEquals(1L,recovered.completeScope); assertTrue(snapshot(f).completeScope)
            assertEquals(4L,counts(f,recovered).entryCount)
            assertTrue(rows(f,recovered).all { it.selection?.mode=="current" })
        }
    }

    @Test fun confirmedUnavailableIsDistinctFromUnknownAndRecoversWithActualEvidence() = runBlocking {
        withLibraryScanFixture { f ->
            f.separateAuthorities=true; f.roots(2); val old=publish(f)
            availability(f,"root-1","unavailable")
            val partial=publish(f)
            assertEquals(2L,counts(f,partial).entryCount); assertEquals(1L,counts(f,partial).unavailableCount)
            assertTrue(rows(f,partial).filter { it.base.documentId.startsWith("root-1-") }.all { it.unavailable==1L && it.base.buildId==old.buildId })
            assertRetainRoot(f,partial,"root-1","unavailable")
            availability(f,"root-1","available"); f.deniedRoots=setOf("root-1")
            val unknown=publish(f)
            assertEquals(1L,counts(f,unknown).unavailableCount)
            assertTrue(rows(f,unknown).filter { it.base.documentId.startsWith("root-1-") }.all { it.selection?.reason=="ReplacementIncomplete" })
            f.deniedRoots=emptySet(); val recovered=publish(f)
            assertEquals(0L,counts(f,recovered).unavailableCount); assertEquals(1L,recovered.completeScope)
        }
    }

    @Test fun unknownPreservesPriorMissingDependencyStateAcrossRepeatedPartialHeads() = runBlocking {
        withLibraryScanFixture { f ->
            f.separateAuthorities=true; f.roots(2); val original=publish(f)
            f.omittedDocumentIds=setOf("root-1-bin"); val missing=publish(f)
            assertEquals(1L,counts(f,missing).unavailableCount)
            f.omittedDocumentIds=emptySet(); f.deniedRoots=setOf("root-1")
            repeat(2) {
                val partial=publish(f)
                assertEquals(1L,counts(f,partial).unavailableCount)
                assertTrue(rows(f,partial).filter { it.base.documentId.startsWith("root-1-") }.all { it.base.buildId==original.buildId && it.unavailable==1L })
            }
            f.deniedRoots=emptySet(); assertEquals(0L,counts(f,publish(f)).unavailableCount)
        }
    }

    @Test fun sameNamespaceIncompletePeerRetainsPriorLibraryWithoutInventingOwnership() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(2); val old=publish(f); val original=rows(f,old)
            f.deniedRoots=setOf("root-1"); f.extraOrdinaryDocuments=1
            val partial=publish(f); val current=rows(f,partial)
            assertEquals(original.map { it.base.gameId }.toSet(),current.map { it.base.gameId }.toSet())
            assertTrue(current.all { it.base.buildId==old.buildId && it.selection?.mode=="retained" })
            assertEquals(2L,counts(f,partial).entryCount); assertEquals(0L,counts(f,partial).unavailableCount)
            assertEquals(3L,partial.reviewCount)
            assertEquals(0L,f.count("reconciliation_outcome","generationId IN (SELECT requestedGenerationId FROM scan_action_root WHERE actionId='${partial.actionId}')"))
        }
    }

    @Test fun allUnavailableFirstHeadIsExplicitlyPartialEmptyThenReadyEmptyIsComplete() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(2); sql(f,"UPDATE library_root SET availability='unavailable',availabilityRevision=availabilityRevision+1")
            val partial=publish(f)
            assertEquals(0L,partial.completeScope); assertEquals(0L,partial.inputCount)
            assertEquals(0L,counts(f,partial).entryCount); assertEquals(0,f.queries.get()); assertEquals(0,f.opens.get())
            assertFalse(snapshot(f).completeScope)
            sql(f,"UPDATE library_root SET availability='available',availabilityRevision=availabilityRevision+1")
            f.includeDescriptor=false; val complete=publish(f)
            assertEquals(1L,complete.completeScope); assertEquals(0L,counts(f,complete).entryCount); assertTrue(snapshot(f).completeScope)
        }
    }

    @Test fun successfulRootCanEstablishMissingWhileIndependentFailedRootStaysUnknown() = runBlocking {
        withLibraryScanFixture { f ->
            f.separateAuthorities=true; f.roots(2); publish(f)
            f.omittedDocumentIds=setOf("root-0-bin"); f.deniedRoots=setOf("root-1")
            val partial=publish(f); val current=rows(f,partial)
            assertEquals(1L,counts(f,partial).unavailableCount)
            assertEquals(1L,current.single { it.base.documentId=="root-0-entry" }.unavailable)
            assertEquals(0L,current.single { it.base.documentId=="root-1-entry" }.unavailable)
        }
    }

    @Test fun partialScopeFlagCannotBeChangedToCompleteAtAnyWriterStage() = runBlocking {
        for(phase in listOf("roots","inputs","entries","select_seed","select_graph","ready")) withLibraryScanFixture { f ->
            f.roots(1); availability(f,"root-0","unavailable"); val action=prepare(f)
            val p=LibraryProjectionProgress.forStore(f.store)
            val stage=toPhase(p,found(p.begin(action.actionId)),phase)
            sql(f,"UPDATE library_projection_build SET completeScope=1 WHERE buildId='${stage.buildId}'")
            assertEquals(LibraryProjectionResult.Changed,p.advance(UUID.fromString(stage.buildId),stage.buildRevision))
            assertEquals(0L,f.count("library_projection_head")); p.close()
        }
    }

    @Test fun surplusPreparedOrProjectionInputsForRetainRootCannotReachPublication() = runBlocking {
        for(table in listOf("library_preparation_item","library_projection_input")) withLibraryScanFixture { f ->
            f.separateAuthorities=true; f.roots(2); val old=publish(f)
            f.deniedRoots=setOf("root-1"); val action=prepare(f)
            val p=LibraryProjectionProgress.forStore(f.store)
            val stage=toPhase(p,found(p.begin(action.actionId)),"inputs")
            val root=rootId(f,"root-1")
            val insert=if(table=="library_preparation_item")
                "INSERT INTO library_preparation_item SELECT '${stage.actionId}',rootId,documentId,'${stage.preparationAttemptId}'," +
                    "generationId,kind,rootAvailabilityRevision,receiptRevision,reason,gameId,ownerRootId FROM library_preparation_item " +
                    "WHERE actionId='${old.actionId}' AND rootId='$root'"
            else "INSERT INTO library_projection_input SELECT '${stage.buildId}',rootId,documentId,generationId,rootAvailabilityRevision," +
                "receiptRevision,kind,reason,gameId,ownerRootId FROM library_projection_input WHERE buildId='${old.buildId}' AND rootId='$root'"
            sql(f,insert)
            assertEquals(LibraryProjectionResult.Changed,p.advance(UUID.fromString(stage.buildId),stage.buildRevision))
            assertEquals(UUID.fromString(old.buildId),snapshot(f).buildId); p.close()
        }
    }

    @Test fun closeDuringRetainRootCommitRollsBackItsCursorAndSnapshot() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); availability(f,"root-0","unavailable"); val action=prepare(f)
            var armed=false; lateinit var p: LibraryProjectionProgress
            p=LibraryProjectionProgress.forTesting(f.store,checkpoint={ _,stage -> if(armed && stage=="root") p.close() })
            val start=found(p.begin(action.actionId)); armed=true
            assertEquals(LibraryProjectionResult.Cancelled,p.advance(UUID.fromString(start.buildId),start.buildRevision))
            assertEquals(0L,f.count("library_projection_root")); assertEquals(0L,f.count("library_projection_head"))
            val saved=f.store.assetTransaction { LibraryProjectionQueries.read(this,UUID.fromString(start.buildId)) }
            assertEquals(start,saved)
        }
    }

    @Test fun retainedRootPagesResumeAfterStoreReopenWithoutProviderWork() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(129); sql(f,"UPDATE library_root SET availability='unavailable',availabilityRevision=availabilityRevision+1")
            val action=prepare(f); val p=LibraryProjectionProgress.forStore(f.store)
            val first=advance(p,found(p.begin(action.actionId)))
            assertEquals("roots",first.phase); assertEquals(128L,first.rootCount); p.close(); f.store.close()
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val reopened=DurableStore.open(context,f.name)
            try {
                val next=LibraryProjectionProgress.forStore(reopened)
                val state=toPhase(next,found(next.begin(action.actionId)),"published")
                assertEquals(129L,state.rootCount); assertEquals(0L,state.inputCount); assertEquals(0L,state.completeScope)
                next.close()
            } finally { reopened.close() }
            assertEquals(0,f.queries.get()); assertEquals(0,f.opens.get())
        }
    }

    @Test fun pinnedCompleteScopeAndCountsSurviveAReplacementPartialHead() = runBlocking {
        withLibraryScanFixture { f ->
            f.separateAuthorities=true; f.extraOrdinaryDocuments=34; f.roots(2)
            val original=publish(f); val reader=LibraryPublishedReader.forStore(f.store)
            val first=reader.begin() as LibraryPublishedResult.Page
            assertTrue(first.snapshot.completeScope); assertNotNull(first.nextToken)
            f.deniedRoots=setOf("root-1"); val partial=publish(f)
            assertEquals(0L,partial.completeScope); assertFalse(snapshot(f).completeScope)
            var page=first
            while(page.nextToken!=null) {
                page=reader.next(requireNotNull(page.nextToken)) as LibraryPublishedResult.Page
                assertEquals(first.snapshot,page.snapshot); assertEquals(UUID.fromString(original.buildId),page.snapshot.buildId)
            }
            reader.close()
        }
    }

    @Test fun legacyPublisherStillRefusesActualPartialScope() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); availability(f,"root-0","unavailable"); val action=prepare(f)
            val legacy=LibraryProjectionProgress.forTesting(f.store,projectionVersion=1)
            assertEquals(LibraryProjectionResult.Ineligible,legacy.begin(action.actionId)); legacy.close()
            assertEquals(0L,f.count("library_projection_build"))
        }
    }

    @Test fun lateSourceChangeRollsBackPartialRootPageAndPreservesOldHead() = runBlocking {
        withLibraryScanFixture { f ->
            f.separateAuthorities=true; f.roots(2); val original=publish(f)
            f.deniedRoots=setOf("root-1"); val action=prepare(f)
            var armed=false
            val p=LibraryProjectionProgress.forTesting(f.store,checkpoint={ db,stage ->
                if(armed && stage=="root") db.execSQL("UPDATE library_root SET androidProfile='changed' WHERE treeDocumentId='root-1'")
            })
            val start=found(p.begin(action.actionId)); armed=true
            assertEquals(LibraryProjectionResult.Changed,p.advance(UUID.fromString(start.buildId),start.buildRevision))
            assertEquals(0L,f.count("library_projection_root","buildId='${start.buildId}'"))
            assertEquals(UUID.fromString(original.buildId),snapshot(f).buildId); p.close()
        }
    }

    @Test fun ignoredPartialHeadWriteCannotPublishCountsOrAcknowledgeSuccess() = runBlocking {
        withLibraryScanFixture { f ->
            f.separateAuthorities=true; f.roots(2); val original=publish(f)
            f.deniedRoots=setOf("root-1"); val action=prepare(f)
            val p=LibraryProjectionProgress.forStore(f.store)
            val ready=toPhase(p,found(p.begin(action.actionId)),"ready")
            sql(f,"CREATE TEMP TRIGGER ignore_partial_head BEFORE UPDATE ON library_projection_head BEGIN SELECT RAISE(IGNORE); END")
            assertEquals(LibraryProjectionResult.ConstraintRefused,p.advance(UUID.fromString(ready.buildId),ready.buildRevision))
            assertEquals(LibraryProjectionResult.Found(ready),p.inspect(UUID.fromString(ready.buildId)))
            assertEquals(UUID.fromString(original.buildId),snapshot(f).buildId); p.close()
        }
    }

    private suspend fun prepare(f: LibraryScanFixture): ScanActionSnapshot {
        val controller=f.controller()
        val status=controller.scanGames()
        assertTrue("Scan: $status",status in setOf(LibraryScanStatus.DescriptorChecksFinished,LibraryScanStatus.StagedPartial,LibraryScanStatus.NoAvailableFolders))
        val action=(ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
        val descriptors=f.descriptors()
        try { assertEquals(LibraryScanStatus.DescriptorChecksFinished,descriptors.run(action)) } finally { descriptors.close() }
        val preparation=LibraryPreparationCoordinator.forStore(f.store,RootScopeProofVerifier { _, _ -> error("No proof needed for independent keys") })
        try { assertEquals(LibraryScanStatus.PreparationFinished,preparation.run(action)) } finally { preparation.close() }
        return action
    }
    private suspend fun publish(f: LibraryScanFixture): LibraryProjectionBuildRow {
        val action=prepare(f); val p=LibraryProjectionProgress.forStore(f.store)
        return try { toPhase(p,found(p.begin(action.actionId)),"published") } finally { p.close() }
    }
    private fun found(result: LibraryProjectionResult): LibraryProjectionBuildRow {
        assertTrue("Projection: $result",result is LibraryProjectionResult.Found)
        return (result as LibraryProjectionResult.Found).state
    }
    private suspend fun advance(p: LibraryProjectionProgress,s: LibraryProjectionBuildRow)=found(p.advance(UUID.fromString(s.buildId),s.buildRevision))
    private suspend fun toPhase(p: LibraryProjectionProgress,initial: LibraryProjectionBuildRow,phase: String): LibraryProjectionBuildRow {
        var s=initial
        repeat(2000) { if(s.phase==phase) return s; s=advance(p,s) }
        error("No $phase progress")
    }
    private suspend fun rows(f: LibraryScanFixture,s: LibraryProjectionBuildRow)=f.store.assetTransaction {
        val ids=usePrepared("SELECT gameId FROM library_projection_selection WHERE buildId=? ORDER BY gameId") {
            it.bindText(1,s.buildId); buildList { while(it.step()) add(it.getText(0)) }
        }
        ids.map { requireNotNull(LibraryProjectionSelections.effective(this,s,it)) }
    }
    private suspend fun counts(f: LibraryScanFixture,s: LibraryProjectionBuildRow)=f.store.assetTransaction {
        requireNotNull(LibraryProjectionCounts.read(this,s.buildId,"all"))
    }
    private suspend fun snapshot(f: LibraryScanFixture): LibraryPublishedSnapshot {
        val reader=LibraryPublishedReader.forStore(f.store)
        return try { (reader.begin() as LibraryPublishedResult.Page).snapshot } finally { reader.close() }
    }
    private suspend fun assertRetainRoot(f: LibraryScanFixture,s: LibraryProjectionBuildRow,id: String,availability: String) {
        val actualId=rootId(f,id)
        val root=f.store.assetTransaction { LibraryProjectionQueries.root(this,s.buildId,actualId) }
        assertEquals("retain",root.disposition); assertEquals(availability,root.availability)
        assertNull(root.generationId); assertNull(root.receiptRevision)
    }
    private suspend fun rootId(f: LibraryScanFixture,tree: String)=f.store.assetTransaction {
        usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId=?") { it.bindText(1,tree); check(it.step()); it.getText(0) }
    }
    private suspend fun availability(f: LibraryScanFixture,root: String,value: String)=sql(f,
        "UPDATE library_root SET availability='$value',availabilityRevision=availabilityRevision+1 WHERE treeDocumentId='$root'")
    private suspend fun sql(f: LibraryScanFixture,value: String) { f.store.assetTransaction { execSQL(value) } }
}
