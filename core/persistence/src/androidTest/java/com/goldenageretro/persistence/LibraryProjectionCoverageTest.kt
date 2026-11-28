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

/** Actual scan graphs and atomic coverage/suppression cuts; retained merge and head publication remain open. */
@RunWith(AndroidJUnit4::class)
class LibraryProjectionCoverageTest {
    @Test fun completePlaylistSuppressesOnlyItsRawMemberAndKeepsIdentities() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=2; f.roots(1)
            val p=LibraryProjectionProgress.forStore(f.store); val initial=begin(f,p); val identities=f.count("game_identity"); val s=finish(p,initial)
            val rows=entries(f,s); assertEquals(4L,s.entryCount); assertEquals(1L,s.coverageCount)
            assertEquals("root-0-bin",rows.single { it.disposition=="suppressed" }.documentId)
            assertEquals(3,rows.count { it.disposition=="visible" }); assertEquals(identities,f.count("game_identity"))
            assertEquals(1L,f.count("library_projection_coverage","qualified=1 AND role='member'"))
            assertUnpublished(f); p.close()
        }
    }

    @Test fun nestedChildIsHiddenButIndependentPlaylistsSharingItRemainDistinct() = runBlocking {
        withLibraryScanFixture { f ->
            f.data="disc.cue\n".toByteArray()
            f.extraDescriptors=mapOf("disc.cue" to cue(),"Japan Rev 1.m3u" to f.data,"Hack.m3u" to f.data)
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val initial=begin(f,p); val identities=f.count("game_identity"); val s=finish(p,initial)
            val rows=entries(f,s)
            assertEquals(5L,s.entryCount); assertEquals(7L,s.coverageCount)
            assertEquals(setOf("root-0-bin","root-0-disc.cue"),rows.filter { it.disposition=="suppressed" }.map { it.documentId }.toSet())
            assertEquals(3,rows.count { it.disposition=="visible" }); assertEquals(identities,f.count("game_identity"))
            assertEquals(3L,f.count("library_projection_coverage","qualified=1 AND role='descriptor'"))
            assertUnpublished(f); p.close()
        }
    }

    @Test fun invalidDescriptorAndItsUnverifiedMembersRemainVisibleForReview() = runBlocking {
        withLibraryScanFixture { f ->
            f.data="disc.cue\n".toByteArray(); f.extraDescriptors=mapOf("disc.cue" to "not a cue".toByteArray())
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val s=finish(p,begin(f,p))
            val rows=entries(f,s); assertEquals(0L,s.coverageCount)
            assertTrue(rows.none { it.disposition=="suppressed" }); assertEquals(2,rows.count { it.disposition=="review" })
            assertUnpublished(f); p.close()
        }
    }

    @Test fun missingPlatformDoesNotTurnValidGraphIntoBadEvidence() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store)
            val s=finish(p,begin(f,p) { f.mapping(f.currentCandidates().single(),ManualMappingScope.ContentSet,"missing-platform") })
            val rows=entries(f,s)
            assertEquals("MappingUnavailable",rows.single { it.candidateGameId!=null }.classification)
            assertEquals("review",rows.single { it.candidateGameId!=null }.disposition)
            assertEquals("suppressed",rows.single { it.candidateGameId==null }.disposition)
            assertEquals(1L,f.count("manual_mapping_revision")); assertUnpublished(f); p.close()
        }
    }

    @Test fun overlappingRootObservationsDoNotDuplicateCoverageOrLogicalEntries() = runBlocking {
        withLibraryScanFixture { f ->
            f.overlap=true; f.roots(2); val p=LibraryProjectionProgress.forStore(f.store)
            val initial=begin(f,p); val identities=f.count("game_identity"); val s=finish(p,initial); val rows=entries(f,s)
            assertEquals(2L,s.entryCount); assertEquals(1L,s.coverageCount)
            assertEquals(1,rows.count { it.disposition=="suppressed" }); assertEquals(identities,f.count("game_identity"))
            assertUnpublished(f); p.close()
        }
    }

    @Test fun sixtyFiveCoveredDocumentsResumeAtExactOrdinalAfterStoreReopen() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=63; f.extraDescriptors=mapOf("disc.cue" to cue())
            f.data=((0..62).joinToString("\n") { "extra-$it.rom" }+"\ndisc.cue\n").toByteArray(); f.roots(1)
            val p=LibraryProjectionProgress.forStore(f.store); var s=begin(f,p)
            repeat(200) { if(s.currentGameId==null) s=advance(p,s) }
            assertEquals("coverage",s.phase); assertEquals(63L,s.afterOrdinal)
            val parent=requireNotNull(s.currentGameId); val before=s.coverageCount
            p.close(); f.store.close()
            val reopened=DurableStore.open(InstrumentationRegistry.getInstrumentation().targetContext,f.name)
            try {
                val resumed=LibraryProjectionProgress.forStore(reopened)
                assertEquals(LibraryProjectionResult.Found(s),resumed.inspect(id(s)))
                s=advance(resumed,s); assertNull(s.currentGameId); assertEquals(parent,s.afterGameId); assertEquals(before+1,s.coverageCount)
                while(s.phase!="suppress") s=advance(resumed,s)
                s=advance(resumed,s); assertEquals("suppress",s.phase); assertEquals(64L,s.processedCount)
                s=advance(resumed,s); assertEquals("retained",s.phase); assertEquals(66L,s.entryCount); assertEquals(66L,s.coverageCount)
                val replacement=LibraryScanFixture(reopened,f.name)
                assertEquals(65,entries(replacement,s).count { it.disposition=="suppressed" }); assertUnpublished(replacement); resumed.close()
            } finally { reopened.close() }
        }
    }

    @Test fun ignoredAlteredExtraAndSourceWritesRollBackCoverageAndProgress() = runBlocking {
        for(fault in listOf("ignore","alter","extra","source")) withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); var s=toPhase(p,begin(f,p),"coverage")
            while(nextEntry(f,s).candidateGameId==null) s=advance(p,s)
            val old=s; val clock=epoch(f); val source=source(f)
            f.store.assetTransaction {
                when(fault) {
                    "ignore" -> execSQL("CREATE TEMP TRIGGER coverage_fault BEFORE INSERT ON library_projection_coverage BEGIN SELECT RAISE(IGNORE); END")
                    "alter" -> execSQL("CREATE TEMP TRIGGER coverage_fault AFTER INSERT ON library_projection_coverage BEGIN UPDATE library_projection_coverage SET qualified=0 WHERE buildId=NEW.buildId AND parentGameId=NEW.parentGameId; END")
                    "extra" -> execSQL("CREATE TEMP TRIGGER coverage_fault AFTER INSERT ON library_projection_coverage BEGIN INSERT INTO library_projection_coverage SELECT buildId,parentGameId,ordinal+1,documentId,targetGameId,childCandidateGameId,role,qualified FROM library_projection_coverage WHERE buildId=NEW.buildId AND parentGameId=NEW.parentGameId; END")
                    else -> execSQL("CREATE TEMP TRIGGER coverage_fault AFTER INSERT ON library_projection_coverage BEGIN UPDATE scan_observation SET sizeBytes=sizeBytes+1; END")
                }
            }
            assertEquals(if(fault=="source") LibraryProjectionResult.Changed else LibraryProjectionResult.ConstraintRefused,p.advance(id(s),s.buildRevision))
            assertEquals(LibraryProjectionResult.Found(old),p.inspect(id(old))); assertEquals(0L,f.count("library_projection_coverage"))
            assertEquals(clock,epoch(f)); assertEquals(source,source(f)); assertUnpublished(f); p.close()
        }
    }

    @Test fun suppressionFailuresPreserveOriginalRowsAndCompletedCoverage() = runBlocking {
        for(fault in listOf("ignore","alter","close","growth")) withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val s=toPhase(p,begin(f,p),"suppress")
            val old=entries(f,s); val clock=epoch(f); var now=0L
            if(fault in listOf("ignore","alter")) f.store.assetTransaction {
                execSQL(if(fault=="ignore") "CREATE TEMP TRIGGER suppression_fault BEFORE UPDATE ON library_projection_entry BEGIN SELECT RAISE(IGNORE); END"
                    else "CREATE TEMP TRIGGER suppression_fault AFTER UPDATE ON library_projection_entry BEGIN UPDATE library_projection_entry SET disposition='visible' WHERE buildId=NEW.buildId AND gameId=NEW.gameId; END")
            }
            lateinit var bad: LibraryProjectionProgress
            bad=LibraryProjectionProgress.forTesting(f.store,ReconciliationGrowthBudget({ true },{ now })) { _,cut ->
                if(cut=="suppressed") when(fault) { "close" -> bad.close(); "growth" -> now=30_000_000_001L }
            }
            assertEquals(when(fault) { "close" -> LibraryProjectionResult.Cancelled; "growth" -> LibraryProjectionResult.CapacityRefused
                else -> LibraryProjectionResult.ConstraintRefused },bad.advance(id(s),s.buildRevision))
            assertEquals(old,entries(f,s)); assertEquals(clock,epoch(f)); assertEquals(1L,f.count("library_projection_coverage"))
            assertEquals(LibraryProjectionResult.Found(s),p.inspect(id(s))); assertUnpublished(f); bad.close(); p.close()
        }
    }

    @Test fun coverageCloseAndGrowthExpiryRollBackTheEntirePage() = runBlocking {
        for(close in listOf(false,true)) withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); var s=toPhase(p,begin(f,p),"coverage")
            while(nextEntry(f,s).candidateGameId==null) s=advance(p,s)
            val clock=epoch(f); var now=0L; lateinit var bad: LibraryProjectionProgress
            bad=LibraryProjectionProgress.forTesting(f.store,ReconciliationGrowthBudget({ true },{ now })) { _,cut ->
                if(cut=="coverage") if(close) bad.close() else now=30_000_000_001L
            }
            assertEquals(if(close) LibraryProjectionResult.Cancelled else LibraryProjectionResult.CapacityRefused,bad.advance(id(s),s.buildRevision))
            assertEquals(clock,epoch(f)); assertEquals(0L,f.count("library_projection_coverage"))
            assertEquals(LibraryProjectionResult.Found(s),p.inspect(id(s))); assertUnpublished(f); bad.close(); p.close()
        }
    }

    @Test fun outerPlaylistRetainsInnerOwnedDescriptorAndSuppressesOnlyEquivalentSubtree() = runBlocking {
        withLibraryScanFixture { f ->
            f.overlap=true; f.outerPlaylist=true; f.roots(2)
            val p=LibraryProjectionProgress.forStore(f.store); val s=finish(p,begin(f,p)); val rows=entries(f,s)
            assertEquals(rows.toString(),3L,s.entryCount); assertEquals(rows.toString(),3L,s.coverageCount)
            val outer=rows.single { it.documentId=="root-0-outer" }
            assertEquals("visible",outer.disposition); assertNull(outer.reason); assertNotNull(outer.candidateGameId)
            assertEquals("root-0-outer",rows.single { it.disposition=="visible" }.documentId)
            assertEquals(2,rows.count { it.disposition=="suppressed" })
            assertNotEquals(rows.single { it.documentId=="root-0-outer" }.rootId,rows.single { it.documentId=="root-1-entry" }.rootId)
            // The duplicate inner entry observed through the outer root still cannot claim ownership.
            assertEquals(1L,f.count("descriptor_batch_item","resultKind='Unresolved' AND reason='OwnershipUnresolved'"))
            assertUnpublished(f); p.close()
            val current=CurrentReconciliationOutcomes(f.store,f.store.snapshot().generation).readProjection(UUID.fromString(outer.candidateGameId))
            assertTrue(current.toString(),current is DescriptorProjectionReadResult.Ready)
            f.store.close()
            val reopened=DurableStore.open(InstrumentationRegistry.getInstrumentation().targetContext,f.name)
            try {
                val after=CurrentReconciliationOutcomes(reopened,reopened.snapshot().generation).readProjection(UUID.fromString(outer.candidateGameId))
                assertTrue(after.toString(),after is DescriptorProjectionReadResult.Ready)
                assertEquals((current as DescriptorProjectionReadResult.Ready).outcome,(after as DescriptorProjectionReadResult.Ready).outcome)
            } finally { reopened.close() }
        }
    }

    @Test fun freshScanResolvesPlaylistWithoutChangingItsEstablishedIdentityOrOldReview() = runBlocking {
        withLibraryScanFixture { f ->
            f.overlap=true; f.outerPlaylist=true; f.outerData="../outside.m3u\n".toByteArray(); f.roots(2)
            val p=LibraryProjectionProgress.forStore(f.store); val old=finish(p,begin(f,p)); val oldEntries=entries(f,old)
            val parent=oldEntries.single { it.documentId=="root-0-outer" }
            assertEquals("review",parent.disposition); assertNull(parent.candidateGameId)
            suspend fun births()=f.store.assetTransaction {
                usePrepared("SELECT gameId,originDigest FROM local_library_source_identity ORDER BY gameId") {
                    buildList { while(it.step()) add(it.getText(0) to it.getText(1)) }
                }
            }
            val originalBirths=births()
            f.outerData="inner/game.m3u\n".toByteArray()
            val current=finish(p,begin(f,p,previous=old)); val currentEntries=entries(f,current)
            val resolved=currentEntries.single { it.documentId==parent.documentId }
            assertEquals(parent.gameId,resolved.gameId); assertEquals("visible",resolved.disposition)
            assertNull(resolved.reason); assertNotNull(resolved.candidateGameId)
            assertEquals(oldEntries.map { it.gameId }.toSet(),currentEntries.map { it.gameId }.toSet())
            assertEquals(originalBirths,births()); assertEquals(oldEntries,entries(f,old))
            assertEquals("abandoned",found(p.inspect(id(old))).phase)
            assertEquals(1L,f.count("descriptor_batch_item","actionId='${old.actionId}' AND documentId='root-0-outer' AND resultKind='Unresolved'"))
            assertEquals(2,currentEntries.count { it.disposition=="suppressed" }); assertUnpublished(f); p.close()
        }
    }

    @Test fun mixedOwnerOutcomeRejectsChangedPeerMetadataProofAndSavedDependency() = runBlocking {
        for(fault in listOf("metadata","proof","dependency")) withLibraryScanFixture { f ->
            f.overlap=true; f.outerPlaylist=true; f.roots(2)
            val p=LibraryProjectionProgress.forStore(f.store); val s=finish(p,begin(f,p))
            val rows=entries(f,s); val parent=rows.single { it.documentId=="root-0-outer" }; val child=rows.single { it.documentId=="root-1-entry" }
            val candidate=UUID.fromString(parent.candidateGameId)
            val reader=CurrentReconciliationOutcomes(f.store,f.store.snapshot().generation)
            assertTrue(reader.readProjection(candidate) is DescriptorProjectionReadResult.Ready)
            f.store.assetTransaction {
                when(fault) {
                    "metadata" -> execSQL("UPDATE scan_observation SET sizeBytes=sizeBytes+1 WHERE generationId='${child.generationId}' AND documentId='root-1-bin'")
                    "proof" -> execSQL("UPDATE root_scope_relation SET proofRevision=proofRevision+1")
                    else -> execSQL("UPDATE reconciliation_observed_descriptor SET relationshipFingerprint='${"a".repeat(64)}' WHERE candidateGameId='$candidate' AND rootId='${child.rootId}'")
                }
            }
            assertTrue(fault,reader.readProjection(candidate) is DescriptorProjectionReadResult.Refused)
            assertEquals(rows,entries(f,s)); assertUnpublished(f); p.close()
        }
    }

    @Test fun outerPlaylistCanCoverRawMemberThroughCurrentSelectedInnerOwner() = runBlocking {
        withLibraryScanFixture { f ->
            f.overlap=true; f.outerPlaylist=true; f.outerData="inner/game.bin\n".toByteArray(); f.roots(2)
            val p=LibraryProjectionProgress.forStore(f.store); val s=finish(p,begin(f,p)); val rows=entries(f,s)
            assertEquals(3L,s.entryCount); assertEquals(2L,s.coverageCount)
            assertEquals(2,rows.count { it.disposition=="visible" }); assertEquals("root-1-bin",rows.single { it.disposition=="suppressed" }.documentId)
            assertNotEquals(rows.single { it.documentId=="root-0-outer" }.rootId,rows.single { it.documentId=="root-1-bin" }.rootId)
            assertEquals(2L,f.count("library_projection_coverage","qualified=1")); assertUnpublished(f); p.close()
        }
    }

    @Test fun damagedCoverageCursorAndIncomingRoleCannotSkipOrSuppressEvidence() = runBlocking {
        for(fault in listOf("ordinal","role","child")) withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store)
            var s=toPhase(p,begin(f,p),if(fault=="ordinal") "coverage" else "suppress")
            if(fault=="ordinal") while(nextEntry(f,s).candidateGameId==null) s=advance(p,s)
            val next=if(fault=="ordinal") nextEntry(f,s).gameId else null
            // Controlled matching stamps exercise typed semantic checks independently of the unexplained-output fence.
            f.store.assetTransaction {
                when(fault) {
                    "ordinal" -> execSQL("UPDATE library_projection_build SET currentGameId='$next',afterOrdinal=63 WHERE activeSlot=1")
                    "role" -> execSQL("UPDATE library_projection_coverage SET role='descriptor'")
                    else -> execSQL("UPDATE library_projection_coverage SET childCandidateGameId=(SELECT candidateGameId FROM library_projection_entry WHERE candidateGameId IS NOT NULL LIMIT 1)")
                }
                val output=requireNotNull(LibraryProjectionEpoch.current(this))
                execSQL("UPDATE library_projection_build SET outputRevision=${output+1} WHERE activeSlot=1")
            }
            s=found(p.inspect(id(s))); val before=entries(f,s); val clock=epoch(f)
            assertEquals(LibraryProjectionResult.Ineligible,p.advance(id(s),s.buildRevision))
            assertEquals(before,entries(f,s)); assertEquals(clock,epoch(f))
            assertUnpublished(f); p.close()
        }
    }

    @Test fun conflictingRawSourceOwnershipEmitsUnqualifiedCoverageWithoutInventingTarget() = runBlocking {
        withLibraryScanFixture { f ->
            f.overlap=true; f.outerPlaylist=true; f.outerData="inner/game.bin\n".toByteArray()
            f.entryDisplayName="game.rom"; f.innerBinSize=8192; f.roots(2)
            val p=LibraryProjectionProgress.forStore(f.store); val s=finish(p,begin(f,p)); val rows=entries(f,s)
            assertEquals(2L,s.entryCount); assertEquals(2L,s.reviewCount); assertEquals(1L,s.coverageCount)
            assertTrue(rows.all { it.disposition=="visible" })
            assertEquals(1L,f.count("library_projection_coverage","qualified=0 AND targetGameId IS NULL"))
            assertEquals(2L,f.count("library_projection_input","kind='unresolved'")); assertUnpublished(f); p.close()
        }
    }

    @Test fun changedSourceAfterCoverageLeavesSuppressionAndPriorHeadUntouched() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); val p=LibraryProjectionProgress.forStore(f.store); val s=toPhase(p,begin(f,p),"suppress")
            val before=entries(f,s); val clock=epoch(f)
            f.store.assetTransaction { execSQL("UPDATE scan_observation SET lastModifiedMillis=lastModifiedMillis+1") }
            assertEquals(LibraryProjectionResult.Changed,p.advance(id(s),s.buildRevision))
            assertEquals(before,entries(f,s)); assertEquals(clock,epoch(f)); assertUnpublished(f); p.close()
        }
    }

    @Test fun changedOwnershipProofRefusesBeforeCoverageAndPreservesStage() = runBlocking {
        withLibraryScanFixture { f ->
            f.overlap=true; f.outerPlaylist=true; f.roots(2)
            val p=LibraryProjectionProgress.forStore(f.store); val s=toPhase(p,begin(f,p),"coverage"); val clock=epoch(f)
            f.store.assetTransaction { execSQL("UPDATE root_scope_relation SET relation='Unknown',proofKind='Failed',proofRevision=proofRevision+1") }
            assertEquals(LibraryProjectionResult.Changed,p.advance(id(s),s.buildRevision))
            assertEquals(clock,epoch(f)); assertEquals(LibraryProjectionResult.Found(s),p.inspect(id(s)))
            assertEquals(0L,f.count("library_projection_coverage")); assertUnpublished(f); p.close()
        }
    }

    private fun cue()="FILE \"game.bin\" BINARY\n TRACK 01 MODE1/2352\n INDEX 01 00:00:00\n".toByteArray()
    private fun id(s: LibraryProjectionBuildRow)=UUID.fromString(s.buildId)
    private fun found(r: LibraryProjectionResult): LibraryProjectionBuildRow {
        assertTrue("Expected progress: $r",r is LibraryProjectionResult.Found); return (r as LibraryProjectionResult.Found).state
    }
    private suspend fun advance(p: LibraryProjectionProgress,s: LibraryProjectionBuildRow)=found(p.advance(id(s),s.buildRevision))
    private suspend fun begin(f: LibraryScanFixture,p: LibraryProjectionProgress,previous: LibraryProjectionBuildRow? = null,
        before: suspend () -> Unit = {}): LibraryProjectionBuildRow {
        val verifier=RootScopeProofVerifier { a,b ->
            check(f.overlap)
            if(a.treeDocumentId=="root-0" && b.treeDocumentId=="root-1") RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated
            else RootScopeRelation.SecondContainsFirst to RootScopeProofKind.ProviderValidated
        }
        assertEquals(LibraryScanStatus.PreparationFinished,f.controller(preparation={ before(); LibraryPreparationCoordinator.forStore(f.store,verifier) }).scanGames())
        val action=(ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
        return found(if(previous==null) p.begin(action.actionId) else p.restart(action.actionId,id(previous),previous.buildRevision))
    }
    private suspend fun toPhase(p: LibraryProjectionProgress,initial: LibraryProjectionBuildRow,phase: String): LibraryProjectionBuildRow {
        var s=initial
        repeat(300) { if(s.phase==phase) return s; s=advance(p,s) }
        error("No $phase progress")
    }
    private suspend fun finish(p: LibraryProjectionProgress,initial: LibraryProjectionBuildRow)=toPhase(p,initial,"retained")
    private suspend fun nextEntry(f: LibraryScanFixture,s: LibraryProjectionBuildRow)=f.store.assetTransaction {
        LibraryProjectionQueries.entryPage(this,s,1).single()
    }
    private suspend fun entries(f: LibraryScanFixture,s: LibraryProjectionBuildRow)=f.store.assetTransaction {
        val ids=usePrepared("SELECT gameId FROM library_projection_entry WHERE buildId=? ORDER BY gameId") {
            it.bindText(1,s.buildId); buildList { while(it.step()) add(it.getText(0)) }
        }
        ids.map { requireNotNull(LibraryProjectionQueries.entry(this,s.buildId,it)) }
    }
    private suspend fun epoch(f: LibraryScanFixture)=f.store.assetTransaction { LibraryProjectionEpoch.current(this) }
    private suspend fun source(f: LibraryScanFixture)=f.store.assetTransaction { ProjectionEvidenceEpoch.current(this) }
    private suspend fun assertUnpublished(f: LibraryScanFixture) {
        assertEquals(0L,f.count("library_projection_head")); assertEquals(0L,f.count("library_projection_count"))
    }
}
