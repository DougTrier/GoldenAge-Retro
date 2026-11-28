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

/** Real scan-to-head acceptance and rollback; prior dependency merging remains a separate required stage. */
@RunWith(AndroidJUnit4::class)
class LibraryProjectionPublicationTest {
    @Test fun groupedGamesAndVariantsPublishWithSeparateUnclassifiedAndPlatformTotals() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=3
            f.extraDescriptors=mapOf("Japan.m3u" to f.data,"Hack.m3u" to f.data)
            f.roots(1)
            val p=LibraryProjectionProgress.forStore(f.store)
            val initial=begin(f,p) {
                f.store.assetTransaction { execSQL("INSERT INTO platform VALUES ('psx',1)") }
                f.currentCandidates().forEach { f.mapping(it,ManualMappingScope.ContentSet,"psx") }
            }
            val settings=f.store.snapshot(); val source=source(f)
            val ready=toPhase(p,initial,"ready")
            assertEquals(0L,f.count("library_projection_head"))
            assertEquals(7L,ready.entryCount)
            assertCount(f,ready,"all",6,unclassified=3)
            assertCount(f,ready,"platform",3,id="psx")
            assertCount(f,ready,"review",0)
            val oldClock=epoch(f); val published=advance(p,ready)
            assertEquals("published",published.phase); assertNull(published.activeSlot)
            assertEquals(oldClock+2,epoch(f)); assertEquals(source,source(f)); assertEquals(settings,f.store.snapshot())
            assertEquals(LibraryProjectionHeadRow("local_library",published.buildId,1),head(f))
            assertEquals(LibraryProjectionResult.Changed,p.advance(id(published),published.buildRevision))
            assertEquals(1L,f.count("library_projection_entry","disposition='suppressed'")); p.close()
        }
    }

    @Test fun emptyCompletedScopePublishesExplicitZeroCounts() = runBlocking {
        withLibraryScanFixture { f ->
            f.includeDescriptor=false; f.roots(1)
            val p=LibraryProjectionProgress.forStore(f.store); val s=toPhase(p,begin(f,p),"published")
            assertEquals(0L,s.entryCount); assertEquals(0L,s.processedCount)
            assertCount(f,s,"all",0); assertCount(f,s,"review",0)
            assertEquals(2L,f.count("library_projection_count")); assertEquals(s.buildId,head(f)?.buildId); p.close()
        }
    }

    @Test fun countPagesResumeAtAPageBoundaryAndRetainPublishedDataAfterReopenAndSourceChanges() = runBlocking {
        val page=LibraryProjectionStages.PAGE
        for(total in listOf(page,page+1)) withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.extraOrdinaryDocuments=total-2; f.roots(1)
            val p=LibraryProjectionProgress.forStore(f.store)
            var s=toPhase(p,begin(f,p),"counts"); s=advance(p,s)
            assertEquals(page.toLong(),s.processedCount); assertEquals(if(total==page) "ready" else "counts",s.phase)
            assertCount(f,s,"all",page.toLong(),unclassified=page.toLong())
            p.close(); f.store.close()
            val reopened=DurableStore.open(InstrumentationRegistry.getInstrumentation().targetContext,f.name)
            try {
                val next=LibraryScanFixture(reopened,f.name); val resumed=LibraryProjectionProgress.forStore(reopened)
                assertEquals(LibraryProjectionResult.Found(s),resumed.inspect(id(s)))
                s=toPhase(resumed,s,"published"); assertCount(next,s,"all",total.toLong(),unclassified=total.toLong())
                reopened.assetTransaction { execSQL("UPDATE scan_observation SET lastModifiedMillis=lastModifiedMillis+1") }
                assertEquals(s.buildId,head(next)?.buildId); assertCount(next,s,"all",total.toLong(),unclassified=total.toLong())
                assertEquals(LibraryProjectionResult.Found(s),resumed.inspect(id(s))); resumed.close()
            } finally { reopened.close() }
        }
    }

    @Test fun conflictingObservationsNeverInflateTheLogicalGameTotal() = runBlocking {
        withLibraryScanFixture { f ->
            f.overlap=true; f.outerPlaylist=true; f.outerData="inner/game.bin\n".toByteArray()
            f.entryDisplayName="game.rom"; f.innerBinSize=8192; f.roots(2)
            val p=LibraryProjectionProgress.forStore(f.store); val s=toPhase(p,begin(f,p),"published")
            assertEquals(2L,s.reviewCount); assertCount(f,s,"all",2,unclassified=2)
            assertCount(f,s,"review",0,observations=2); assertEquals(s.buildId,head(f)?.buildId); p.close()
        }
    }

    @Test fun missingMappingAndMalformedDescriptorRemainVisibleWithoutInventedPlatform() = runBlocking {
        withLibraryScanFixture { f ->
            f.data="../bad.m3u\n".toByteArray(); f.roots(1)
            val p=LibraryProjectionProgress.forStore(f.store)
            val s=toPhase(p,begin(f,p),"published")
            assertCount(f,s,"all",2,unclassified=2); assertEquals(1L,f.count("library_projection_entry","reason IS NOT NULL")); p.close()
        }
        withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store)
            val s=toPhase(p,begin(f,p) { f.mapping(f.currentCandidates().single(),ManualMappingScope.ContentSet,"missing") },"published")
            assertCount(f,s,"all",1,unclassified=1); assertEquals(1L,f.count("library_projection_entry","disposition='review'")); p.close()
        }
    }

    @Test fun countInitializationAndUpdatesRejectIgnoredAlteredExtraAndSourceWrites() = runBlocking {
        for(initial in listOf(true,false)) for(fault in listOf("ignore","alter","extra","source")) withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store)
            val s=toPhase(p,begin(f,p),if(initial) "select_validate" else "counts")
            val clock=epoch(f); val source=source(f); val rows=f.count("library_projection_count")
            f.store.assetTransaction {
                val event=if(initial) "INSERT" else "UPDATE"
                val sql=when(fault) {
                    "ignore" -> "BEFORE $event ON library_projection_count BEGIN SELECT RAISE(IGNORE); END"
                    "alter" -> "AFTER $event ON library_projection_count BEGIN UPDATE library_projection_count SET entryCount=entryCount+1 WHERE buildId=NEW.buildId AND scopeKind=NEW.scopeKind; END"
                    "extra" -> "AFTER $event ON library_projection_count BEGIN INSERT INTO library_projection_count VALUES (NEW.buildId,'platform','extra',0,0,0,0); END"
                    else -> "AFTER $event ON library_projection_count BEGIN UPDATE scan_observation SET sizeBytes=sizeBytes+1; END"
                }
                execSQL("CREATE TEMP TRIGGER count_fault $sql")
            }
            assertEquals(if(fault=="source") LibraryProjectionResult.Changed else LibraryProjectionResult.ConstraintRefused,p.advance(id(s),s.buildRevision))
            assertEquals(clock,epoch(f)); assertEquals(source,source(f)); assertEquals(rows,f.count("library_projection_count"))
            assertEquals(LibraryProjectionResult.Found(s),p.inspect(id(s))); assertNull(head(f)); p.close()
        }
    }

    @Test fun ignoredAlteredExtraHeadAndAlteredStateRollBackPublication() = runBlocking {
        for(fault in listOf("ignore","alter","extra","state","source")) withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val s=toPhase(p,begin(f,p),"ready")
            val clock=epoch(f); val source=source(f)
            f.store.assetTransaction {
                val sql=when(fault) {
                    "ignore" -> "BEFORE INSERT ON library_projection_head BEGIN SELECT RAISE(IGNORE); END"
                    "alter" -> "AFTER INSERT ON library_projection_head BEGIN UPDATE library_projection_head SET revision=revision+1; END"
                    "extra" -> "AFTER INSERT ON library_projection_head BEGIN INSERT INTO library_projection_head VALUES ('unexpected',NEW.buildId,1); END"
                    "state" -> "AFTER INSERT ON library_projection_head BEGIN UPDATE library_projection_build SET phase='ready',activeSlot=1 WHERE buildId=NEW.buildId; END"
                    else -> "AFTER INSERT ON library_projection_head BEGIN UPDATE scan_observation SET sizeBytes=sizeBytes+1; END"
                }
                execSQL("CREATE TEMP TRIGGER head_fault $sql")
            }
            val result=p.advance(id(s),s.buildRevision)
            assertTrue("$fault: $result",result in listOf(LibraryProjectionResult.ConstraintRefused,LibraryProjectionResult.Ineligible,LibraryProjectionResult.Changed))
            assertEquals(clock,epoch(f)); assertEquals(source,source(f)); assertNull(head(f))
            assertEquals(LibraryProjectionResult.Found(s),p.inspect(id(s))); assertCount(f,s,"all",1,unclassified=1); p.close()
        }
    }

    @Test fun closeExpiredAndDeniedGrowthKeepCountsAndHeadUnpublished() = runBlocking {
        for(phase in listOf("select_validate","counts","ready")) for(fault in listOf("close","expiry","denied")) withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val s=toPhase(p,begin(f,p),phase)
            val clock=epoch(f); val rows=f.count("library_projection_count"); var now=0L
            lateinit var bad: LibraryProjectionProgress
            bad=LibraryProjectionProgress.forTesting(f.store,ReconciliationGrowthBudget({ fault!="denied" },{ now })) { _,cut ->
                if(cut==if(phase=="ready") "head" else "count") {
                    if(fault=="close") bad.close() else if(fault=="expiry") now=30_000_000_001L
                }
            }
            assertEquals(if(fault=="close") LibraryProjectionResult.Cancelled else LibraryProjectionResult.CapacityRefused,bad.advance(id(s),s.buildRevision))
            assertEquals(clock,epoch(f)); assertEquals(rows,f.count("library_projection_count")); assertNull(head(f))
            assertEquals(LibraryProjectionResult.Found(s),p.inspect(id(s))); p.close(); bad.close()
        }
    }

    @Test fun newIncompleteGraphRetainsAnExistingPublishedDependencyGroup() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val old=toPhase(p,begin(f,p),"published")
            val oldHead=head(f); val oldSource=old.sourceEvidenceRevision
            f.data="../missing.m3u\n".toByteArray()
            val next=toPhase(p,begin(f,p),"published"); assertTrue(next.sourceEvidenceRevision>oldSource)
            assertEquals(old.buildId,next.priorBuildId)
            assertEquals(2L,head(f)?.revision); assertNotEquals(oldHead,head(f))
            assertCount(f,old,"all",1,unclassified=1); assertCount(f,next,"all",1,unclassified=1)
            assertEquals(2L,f.count("library_projection_selection","buildId='${next.buildId}' AND originBuildId='${old.buildId}'"))
            assertEquals(LibraryProjectionResult.Found(old),p.inspect(id(old))); p.close()
        }
    }

    @Test fun sourceAndOutputChangesBeforeFinalPublicationRefuse() = runBlocking {
        for(source in listOf(true,false)) withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val s=toPhase(p,begin(f,p),"ready")
            f.store.assetTransaction { execSQL(if(source) "UPDATE scan_observation SET lastModifiedMillis=lastModifiedMillis+1"
                else "UPDATE library_projection_count SET entryCount=entryCount WHERE scopeKind='all'") }
            val clock=epoch(f)
            assertEquals(LibraryProjectionResult.Changed,p.advance(id(s),s.buildRevision))
            assertEquals(clock,epoch(f)); assertNull(head(f)); assertEquals(LibraryProjectionResult.Found(s),p.inspect(id(s))); p.close()
        }
    }

    @Test fun emptyScopeKeyIsExplicitAndAllOtherTypedTextRemainsStrict() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val s=toPhase(p,begin(f,p),"counts")
            f.store.assetTransaction {
                val strict=runCatching { ObservedOutcomeRows(this,kotlinx.coroutines.currentCoroutineContext()).read(
                    "library_projection_count",listOf(ObservedOutcomeRows.text("scopeId",256)),"buildId=? AND scopeKind='all'",listOf(s.buildId),1) }
                assertTrue(strict.exceptionOrNull() is ObservedOutcomeInvalid)
                val allowed=ObservedOutcomeRows(this,kotlinx.coroutines.currentCoroutineContext()).read(
                    "library_projection_count",listOf(ObservedOutcomeRows.text("scopeId",256,allowEmpty=true)),"buildId=? AND scopeKind='all'",listOf(s.buildId),1)
                assertEquals("",allowed.single().text(0))
            }
            p.close()
        }
    }

    @Test fun malformedCountsCannotBecomeMissingOrAcceptedValues() = runBlocking {
        for(change in listOf("entryCount='bad'","entryCount=-1","unavailableCount=1","unclassifiedCount=1",
            "reviewObservationCount=1","scopeKind=CAST(scopeKind AS BLOB)","scopeId=CAST(scopeId AS BLOB)")) withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val s=toPhase(p,begin(f,p),"counts")
            f.store.assetTransaction {
                execSQL("UPDATE library_projection_count SET $change WHERE scopeKind='all'")
                val result=runCatching { LibraryProjectionCounts.read(this,s.buildId,"all") }
                assertTrue("$change: $result",result.exceptionOrNull() is ObservedOutcomeInvalid || result.exceptionOrNull() is LibraryProjectionRejected)
            }
            p.close()
        }
    }

    private fun id(s: LibraryProjectionBuildRow)=UUID.fromString(s.buildId)
    private fun found(r: LibraryProjectionResult): LibraryProjectionBuildRow {
        assertTrue("Expected progress: $r",r is LibraryProjectionResult.Found); return (r as LibraryProjectionResult.Found).state
    }
    private suspend fun advance(p: LibraryProjectionProgress,s: LibraryProjectionBuildRow)=found(p.advance(id(s),s.buildRevision))
    private suspend fun begin(f: LibraryScanFixture,p: LibraryProjectionProgress,before: suspend () -> Unit = {}): LibraryProjectionBuildRow {
        val verifier=RootScopeProofVerifier { a,b ->
            check(f.overlap)
            if(a.treeDocumentId=="root-0" && b.treeDocumentId=="root-1") RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated
            else RootScopeRelation.SecondContainsFirst to RootScopeProofKind.ProviderValidated
        }
        assertEquals(LibraryScanStatus.PreparationFinished,f.controller(preparation={ before(); LibraryPreparationCoordinator.forStore(f.store,verifier) }).scanGames())
        val action=(ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
        return found(p.begin(action.actionId))
    }
    private suspend fun toPhase(p: LibraryProjectionProgress,initial: LibraryProjectionBuildRow,phase: String): LibraryProjectionBuildRow {
        var s=initial
        repeat(400) { if(s.phase==phase) return s; s=advance(p,s) }
        error("No $phase progress")
    }
    private suspend fun assertCount(f: LibraryScanFixture,s: LibraryProjectionBuildRow,kind: String,count: Long,
        id: String="",unclassified: Long=0,observations: Long=0) {
        assertEquals(LibraryProjectionCountRow(s.buildId,kind,id,count,0,unclassified,observations),
            f.store.assetTransaction { LibraryProjectionCounts.read(this,s.buildId,kind,id) })
    }
    private suspend fun head(f: LibraryScanFixture)=f.store.assetTransaction { LibraryProjectionQueries.head(this) }
    private suspend fun epoch(f: LibraryScanFixture)=f.store.assetTransaction { requireNotNull(LibraryProjectionEpoch.current(this)) }
    private suspend fun source(f: LibraryScanFixture)=f.store.assetTransaction { ProjectionEvidenceEpoch.current(this) }
}
