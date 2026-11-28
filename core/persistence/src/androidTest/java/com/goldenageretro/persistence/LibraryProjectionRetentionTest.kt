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

/** Actual old heads and fresh scans, preserving complete groups while publishing independent healthy changes. */
@RunWith(AndroidJUnit4::class)
class LibraryProjectionRetentionTest {
    @Test fun formatOneSnapshotReplacesWithFormatTwoWithoutChangingStableIdentities() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); val legacy=LibraryProjectionProgress.forTesting(f.store,projectionVersion=1)
            val old=toPhase(legacy,begin(f,legacy),"published"); assertEquals(1L,old.projectionVersion); legacy.close()
            val ids=effective(f,old).map { it.base.gameId }.toSet()
            f.extraOrdinaryDocuments=1
            val p=LibraryProjectionProgress.forStore(f.store); val next=toPhase(p,begin(f,p),"published")
            assertEquals(2L,next.projectionVersion); assertEquals(2L,head(f)?.revision)
            val rows=effective(f,next); assertTrue(rows.map { it.base.gameId }.containsAll(ids))
            assertTrue(rows.all { it.selection?.mode=="current" && it.base.buildId==next.buildId })
            assertEquals(3L,next.entryCount); assertEquals(2L,count(f,next).entryCount)
            assertEquals(1L,count(f,old).entryCount); assertEquals(ids,effective(f,old).map { it.base.gameId }.toSet()); p.close()
        }
    }

    @Test fun damagedOrMissingGroupRetainsEveryDependencyWhileHealthyGroupUpdates() = runBlocking {
        for(fault in listOf("parent","member","nested")) withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=1
            val independent="extra-0.rom\n".toByteArray()
            f.extraDescriptors=mapOf("independent.m3u" to independent)
            if(fault=="nested") { f.data="disc.cue\n".toByteArray(); f.extraDescriptors=f.extraDescriptors+("disc.cue" to cue()) }
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val old=toPhase(p,begin(f,p),"published")
            val oldRows=effective(f,old); val settings=f.store.snapshot()
            when(fault) {
                "parent" -> f.data="../broken.m3u\n".toByteArray()
                "member" -> f.omittedDocumentIds=setOf("root-0-bin")
                else -> f.extraDescriptors=f.extraDescriptors+("disc.cue" to "bad cue".toByteArray())
            }
            val next=toPhase(p,begin(f,p),"published"); val rows=effective(f,next)
            assertEquals(oldRows.map { it.base.gameId }.toSet(),rows.map { it.base.gameId }.toSet())
            for(row in rows) {
                val healthy=row.base.documentId in setOf("root-0-independent.m3u","root-0-extra-000")
                assertEquals(fault+row.toString(),if(healthy) next.buildId else old.buildId,row.base.buildId)
                assertEquals(if(healthy) "current" else "retained",row.selection?.mode)
            }
            assertEquals(2L,count(f,next).entryCount)
            assertEquals(if(fault=="member") 1L else 0L,count(f,next).unavailableCount)
            assertEquals(if(fault=="nested") 3 else 2,rows.count { it.disposition=="suppressed" })
            assertEquals(oldRows,effective(f,old)); assertEquals(settings,f.store.snapshot()); p.close()
        }
    }

    @Test fun sharedDiscRetainsAllDependentVariantsWithoutMergingTheirIdentities() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=1
            f.extraDescriptors=mapOf("Japan.m3u" to f.data,"Hack.m3u" to f.data,"independent.m3u" to "extra-0.rom\n".toByteArray())
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val old=toPhase(p,begin(f,p),"published")
            val oldRows=effective(f,old); f.data="../bad.m3u\n".toByteArray()
            val next=toPhase(p,begin(f,p),"published"); val rows=effective(f,next)
            assertEquals(4,rows.count { it.selection?.mode=="retained" }); assertEquals(2,rows.count { it.selection?.mode=="current" })
            assertEquals(4L,count(f,next).entryCount); assertEquals(2,rows.count { it.disposition=="suppressed" })
            assertEquals(oldRows.map { it.base.gameId }.toSet(),rows.map { it.base.gameId }.toSet())
            assertEquals(setOf("root-0-entry","root-0-Japan.m3u","root-0-Hack.m3u"),
                rows.filter { it.selection?.mode=="retained" && it.disposition!="suppressed" }.map { it.base.documentId }.toSet())
            p.close()
        }
    }

    @Test fun completedEmptyRescanKeepsUnavailableLogicalGameAndItsOriginalGraph() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val old=toPhase(p,begin(f,p),"published")
            f.includeDescriptor=false; val next=toPhase(p,begin(f,p),"published")
            assertEquals(0L,next.inputCount); assertEquals(2L,next.entryCount)
            assertEquals(1L,count(f,next).entryCount); assertEquals(1L,count(f,next).unavailableCount)
            assertTrue(effective(f,next).all { it.base.buildId==old.buildId && it.unavailable==1L })
            assertEquals(1L,next.coverageCount); assertEquals(0L,count(f,old).unavailableCount); p.close()
        }
    }

    @Test fun reviewOnlyGraphNeverReactivatesItsBaseEdgesAcrossRepeatedRescans() = runBlocking {
        withLibraryScanFixture { f ->
            f.overlap=true; f.outerPlaylist=true; f.entryDisplayName="game.rom"; f.innerBinSize=8192; f.extraOrdinaryDocuments=1
            f.outerData="inner/game.bin\ninner/extra-0.rom\n".toByteArray(); f.roots(2)
            val p=LibraryProjectionProgress.forStore(f.store); val first=toPhase(p,begin(f,p),"published")
            val outer=effective(f,first).single { it.base.documentId=="root-0-outer" }
            assertEquals("review",outer.selection?.mode)
            assertEquals(1L,f.count("library_projection_coverage","buildId='${first.buildId}' AND qualified=1"))
            assertEquals(0L,first.coverageCount)
            repeat(2) {
                val next=toPhase(p,begin(f,p),"published")
                val retained=effective(f,next).single { it.base.gameId==outer.base.gameId }
                assertEquals(first.buildId,retained.base.buildId); assertEquals("review",retained.disposition)
                assertEquals(0L,next.coverageCount); assertEquals(3L,count(f,next).entryCount)
            }
            p.close()
        }
    }

    @Test fun neighborPageResumesAfterReopenWithoutSplittingSharedComponent() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraDescriptors=(0..33).associate { "peer-$it.m3u" to f.data }; f.roots(1)
            val p=LibraryProjectionProgress.forStore(f.store); val old=toPhase(p,begin(f,p),"published")
            f.data="../broken.m3u\n".toByteArray(); var next=toPhase(p,begin(f,p),"select_expand")
            var cut=false
            repeat(200) {
                if(!cut) {
                    next=advance(p,next)
                    cut=f.count("library_projection_selection","buildId='${next.buildId}' AND afterNeighborId IS NOT NULL")>0
                }
            }
            assertTrue(cut); assertEquals(old.buildId,head(f)?.buildId); p.close(); f.store.close()
            val reopened=DurableStore.open(InstrumentationRegistry.getInstrumentation().targetContext,f.name)
            try {
                val resume=LibraryProjectionProgress.forStore(reopened); val fixture=LibraryScanFixture(reopened,f.name)
                assertEquals(LibraryProjectionResult.Found(next),resume.inspect(id(next)))
                next=toPhase(resume,next,"published")
                assertEquals(36L,next.entryCount); assertEquals(35L,count(fixture,next).entryCount)
                assertTrue(effective(fixture,next).all { it.base.buildId==old.buildId && it.selection?.pending==0L })
                resume.close()
            } finally { reopened.close() }
        }
    }

    @Test fun selectionWriteFailuresRollBackProgressAndPreservePublishedHead() = runBlocking {
        for(fault in listOf("ignore","alter","extra","source","close","growth")) withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val old=toPhase(p,begin(f,p),"published")
            val stage=toPhase(p,begin(f,p),"select_seed"); val output=epoch(f); val before=head(f)
            if(fault in listOf("ignore","alter","extra","source")) f.store.assetTransaction {
                val sql=when(fault) {
                    "ignore" -> "BEFORE INSERT ON library_projection_selection BEGIN SELECT RAISE(IGNORE); END"
                    "alter" -> "AFTER INSERT ON library_projection_selection BEGIN UPDATE library_projection_selection SET pending=1 WHERE buildId=NEW.buildId AND gameId=NEW.gameId; END"
                    "extra" -> "AFTER INSERT ON library_projection_selection BEGIN INSERT INTO library_projection_count VALUES (NEW.buildId,'review','',0,0,0,0); END"
                    else -> "AFTER INSERT ON library_projection_selection BEGIN UPDATE scan_observation SET sizeBytes=sizeBytes+1; END"
                }
                execSQL("CREATE TEMP TRIGGER selected_fault $sql")
            }
            var now=0L; lateinit var bad: LibraryProjectionProgress
            bad=LibraryProjectionProgress.forTesting(f.store,ReconciliationGrowthBudget({ true },{ now })) { _,cut ->
                if(cut=="selection") if(fault=="close") bad.close() else if(fault=="growth") now=30_000_000_001L
            }
            val result=bad.advance(id(stage),stage.buildRevision)
            assertTrue("$fault: $result",result !is LibraryProjectionResult.Found)
            assertEquals(output,epoch(f)); assertEquals(before,head(f)); assertEquals(0L,f.count("library_projection_selection","buildId='${stage.buildId}'"))
            assertEquals(LibraryProjectionResult.Found(stage),p.inspect(id(stage))); assertEquals(1L,count(f,old).entryCount)
            bad.close(); p.close()
        }
    }

    @Test fun finalReplacementHeadFailureKeepsOldRowsAndCountsVisible() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val old=toPhase(p,begin(f,p),"published")
            val oldRows=effective(f,old); val previous=head(f)
            f.extraOrdinaryDocuments=2; val ready=toPhase(p,begin(f,p),"ready"); val clock=epoch(f)
            assertEquals(3L,count(f,ready).entryCount)
            f.store.assetTransaction { execSQL("CREATE TEMP TRIGGER head_fault AFTER UPDATE ON library_projection_head BEGIN UPDATE library_projection_head SET revision=revision+1; END") }
            assertEquals(LibraryProjectionResult.ConstraintRefused,p.advance(id(ready),ready.buildRevision))
            assertEquals(previous,head(f)); assertEquals(clock,epoch(f)); assertEquals(oldRows,effective(f,old))
            assertEquals(LibraryProjectionResult.Found(ready),p.inspect(id(ready))); p.close()
        }
    }

    @Test fun newSharedParentStaysReviewUntilTheWholeComponentRecovers() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val old=toPhase(p,begin(f,p),"published")
            val good=f.data; f.data="../bad.m3u\n".toByteArray(); f.extraDescriptors=mapOf("new.m3u" to good)
            val retained=toPhase(p,begin(f,p),"published"); val rows=effective(f,retained)
            assertEquals(2,rows.count { it.selection?.mode=="retained" })
            assertEquals("review",rows.single { it.base.documentId=="root-0-new.m3u" }.selection?.mode)
            assertEquals(1L,retained.coverageCount); assertEquals(2L,count(f,retained).entryCount)
            f.data=good; val recovered=toPhase(p,begin(f,p),"published")
            assertTrue(effective(f,recovered).all { it.selection?.mode=="current" && it.base.buildId==recovered.buildId })
            assertEquals(rows.map { it.base.gameId }.toSet(),effective(f,recovered).map { it.base.gameId }.toSet())
            assertEquals(2L,recovered.coverageCount); assertEquals(2L,count(f,recovered).entryCount)
            assertEquals(1L,count(f,old).entryCount); assertEquals(rows,effective(f,retained)); p.close()
        }
    }

    @Test fun mixedOwnerNestedGraphRetainsOriginalOwnersWithoutCurrentProofReuse() = runBlocking {
        withLibraryScanFixture { f ->
            f.overlap=true; f.outerPlaylist=true; f.roots(2)
            val p=LibraryProjectionProgress.forStore(f.store); val old=toPhase(p,begin(f,p),"published")
            val before=effective(f,old); assertEquals(2,before.map { it.base.rootId }.toSet().size)
            f.data="../broken.m3u\n".toByteArray()
            val next=toPhase(p,begin(f,p),"published"); val rows=effective(f,next)
            assertEquals(before.map { it.base }.toSet(),rows.map { it.base }.toSet())
            assertTrue(rows.all { it.selection?.mode=="retained" }); assertEquals(1L,count(f,next).entryCount)
            assertEquals(old.coverageCount,next.coverageCount); p.close()
        }
    }

    @Test fun selectedCoverageFaultsRollBackEdgesStateAndHead() = runBlocking {
        for(fault in listOf("ignore","alter","extra","source","close","growth")) withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val old=toPhase(p,begin(f,p),"published")
            f.data="../bad.m3u\n".toByteArray(); var stage=toPhase(p,begin(f,p),"select_graph")
            // Advance leaf-only parents until the next page actually emits the original descriptor edge.
            while(f.store.assetTransaction { LibraryProjectionSelections.page(this,stage,1).single().let {
                    LibraryProjectionSelections.base(this,it).candidateGameId==null } }) stage=advance(p,stage)
            val clock=epoch(f); val before=head(f); val selections=effective(f,old)
            if(fault in listOf("ignore","alter","extra","source")) f.store.assetTransaction {
                val sql=when(fault) {
                    "ignore" -> "BEFORE INSERT ON library_projection_selected_coverage BEGIN SELECT RAISE(IGNORE); END"
                    "alter" -> "AFTER INSERT ON library_projection_selected_coverage BEGIN UPDATE library_projection_selected_coverage SET targetGameId=NULL WHERE buildId=NEW.buildId; END"
                    "extra" -> "AFTER INSERT ON library_projection_selected_coverage BEGIN INSERT INTO library_projection_count VALUES (NEW.buildId,'review','',0,0,0,0); END"
                    else -> "AFTER INSERT ON library_projection_selected_coverage BEGIN UPDATE scan_observation SET sizeBytes=sizeBytes+1; END"
                }
                execSQL("CREATE TEMP TRIGGER edge_fault $sql")
            }
            var now=0L; lateinit var bad: LibraryProjectionProgress
            bad=LibraryProjectionProgress.forTesting(f.store,ReconciliationGrowthBudget({ true },{ now })) { _,cut ->
                if(cut=="selectedCoverage") if(fault=="close") bad.close() else if(fault=="growth") now=30_000_000_001L
            }
            assertTrue("$fault",bad.advance(id(stage),stage.buildRevision) !is LibraryProjectionResult.Found)
            assertEquals(clock,epoch(f)); assertEquals(before,head(f)); assertEquals(selections,effective(f,old))
            assertEquals(0L,f.count("library_projection_selected_coverage","buildId='${stage.buildId}'"))
            assertEquals(LibraryProjectionResult.Found(stage),p.inspect(id(stage))); bad.close(); p.close()
        }
    }

    @Test fun everySelectionPhaseRejectsCancellationAndStaleSourceOrOutput() = runBlocking {
        for(phase in listOf("select_seed","select_expand","select_graph","select_validate"))
            for(fault in listOf("close","source","output")) withLibraryScanFixture { f ->
                f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val old=toPhase(p,begin(f,p),"published")
                f.data="../bad.m3u\n".toByteArray(); val stage=toPhase(p,begin(f,p),phase)
                val before=head(f); val rows=effective(f,old)
                if(fault!="close") f.store.assetTransaction { execSQL(if(fault=="source")
                    "UPDATE scan_observation SET sizeBytes=sizeBytes+1" else
                    "UPDATE library_projection_entry SET disposition=disposition WHERE buildId='${old.buildId}'") }
                val clock=epoch(f); lateinit var bad: LibraryProjectionProgress
                bad=LibraryProjectionProgress.forTesting(f.store) { _,cut -> if(cut=="state" && fault=="close") bad.close() }
                assertEquals(if(fault=="close") LibraryProjectionResult.Cancelled else LibraryProjectionResult.Changed,
                    bad.advance(id(stage),stage.buildRevision))
                assertEquals(clock,epoch(f)); assertEquals(before,head(f)); assertEquals(rows,effective(f,old))
                assertEquals(LibraryProjectionResult.Found(stage),p.inspect(id(stage))); bad.close(); p.close()
            }
    }

    @Test fun missingPrivateMemberDoesNotMarkEverySharedSiblingOffline() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=1; f.extraDescriptors=mapOf("sibling.m3u" to f.data)
            f.data="game.bin\nextra-0.rom\n".toByteArray(); f.roots(1)
            val p=LibraryProjectionProgress.forStore(f.store); val old=toPhase(p,begin(f,p),"published")
            f.omittedDocumentIds=setOf("root-0-extra-000")
            val next=toPhase(p,begin(f,p),"published"); val rows=effective(f,next)
            assertTrue(rows.all { it.base.buildId==old.buildId })
            assertEquals(1L,rows.single { it.base.documentId=="root-0-entry" }.unavailable)
            assertEquals(0L,rows.single { it.base.documentId=="root-0-sibling.m3u" }.unavailable)
            assertEquals(2L,count(f,next).entryCount); assertEquals(1L,count(f,next).unavailableCount); p.close()
        }
    }

    @Test fun retainedCoverageBeyondOnePageResumesAndStaysFlattenedAcrossRescans() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=34
            f.data=(listOf("game.bin")+(0..33).map { "extra-$it.rom" }).joinToString("\n",postfix="\n").toByteArray()
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val old=toPhase(p,begin(f,p),"published")
            assertEquals(35L,old.coverageCount); f.data="../bad.m3u\n".toByteArray()
            var stage=toPhase(p,begin(f,p),"select_graph")
            while(stage.currentGameId==null) stage=advance(p,stage)
            assertNotNull(stage.afterOrdinal); assertEquals(32L,stage.coverageCount)
            p.close(); f.store.close()
            val reopened=DurableStore.open(InstrumentationRegistry.getInstrumentation().targetContext,f.name)
            try {
                val fixture=LibraryScanFixture(reopened,f.name)
                fixture.extraOrdinaryDocuments=34; fixture.data=f.data
                val resume=LibraryProjectionProgress.forStore(reopened)
                stage=toPhase(resume,stage,"published")
                assertEquals(35L,stage.coverageCount); assertEquals(1L,count(fixture,stage).entryCount)
                val again=toPhase(resume,begin(fixture,resume),"published")
                assertEquals(35L,again.coverageCount); assertEquals(1L,count(fixture,again).entryCount)
                assertTrue(effective(fixture,again).all { it.base.buildId==old.buildId })
                resume.close()
            } finally { reopened.close() }
        }
    }

    private fun cue()="FILE \"game.bin\" BINARY\n TRACK 01 MODE1/2352\n INDEX 01 00:00:00\n".toByteArray()
    private fun id(s: LibraryProjectionBuildRow)=UUID.fromString(s.buildId)
    private fun found(r: LibraryProjectionResult): LibraryProjectionBuildRow {
        assertTrue("Expected progress: $r",r is LibraryProjectionResult.Found); return (r as LibraryProjectionResult.Found).state
    }
    private suspend fun advance(p: LibraryProjectionProgress,s: LibraryProjectionBuildRow): LibraryProjectionBuildRow {
        val r=p.advance(id(s),s.buildRevision)
        assertTrue("${s.phase} ${s.buildRevision}: $r",r is LibraryProjectionResult.Found); return found(r)
    }
    private suspend fun begin(f: LibraryScanFixture,p: LibraryProjectionProgress): LibraryProjectionBuildRow {
        val verifier=RootScopeProofVerifier { a,b ->
            check(f.overlap)
            if(a.treeDocumentId=="root-0" && b.treeDocumentId=="root-1") RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated
            else RootScopeRelation.SecondContainsFirst to RootScopeProofKind.ProviderValidated
        }
        assertEquals(LibraryScanStatus.PreparationFinished,f.controller(preparation={ LibraryPreparationCoordinator.forStore(f.store,verifier) }).scanGames())
        val action=(ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
        return found(p.begin(action.actionId))
    }
    private suspend fun toPhase(p: LibraryProjectionProgress,initial: LibraryProjectionBuildRow,phase: String): LibraryProjectionBuildRow {
        var s=initial
        repeat(1200) { if(s.phase==phase) return s; s=advance(p,s) }
        error("No $phase progress")
    }
    private suspend fun effective(f: LibraryScanFixture,s: LibraryProjectionBuildRow)=f.store.assetTransaction {
        val table=if(s.projectionVersion==1L) "library_projection_entry" else "library_projection_selection"
        val games=usePrepared("SELECT gameId FROM $table WHERE buildId=? ORDER BY gameId") {
            it.bindText(1,s.buildId); buildList { while(it.step()) add(it.getText(0)) }
        }
        games.map { requireNotNull(LibraryProjectionSelections.effective(this,s,it)) }
    }
    private suspend fun count(f: LibraryScanFixture,s: LibraryProjectionBuildRow)=f.store.assetTransaction {
        requireNotNull(LibraryProjectionCounts.read(this,s.buildId,"all"))
    }
    private suspend fun head(f: LibraryScanFixture)=f.store.assetTransaction { LibraryProjectionQueries.head(this) }
    private suspend fun epoch(f: LibraryScanFixture)=f.store.assetTransaction { requireNotNull(LibraryProjectionEpoch.current(this)) }
}
