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

/** Real scan/preparation and entry writes; coverage and visible-head publication remain separate acceptance. */
@RunWith(AndroidJUnit4::class)
class LibraryProjectionEntriesTest {
    @Test fun ordinarySourcesKeepDistinctStableIdentitiesAcrossRescans() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName="Same title (USA Rev 1).rom"; f.roots(2)
            val first=finish(f,prepare(f))
            val games=entries(f,first).map { it.gameId }.toSet()
            assertEquals(4,games.size); assertEquals(4L,first.entryCount)
            assertTrue(entries(f,first).all { it.classification=="NeedsPlatform" && it.candidateGameId==null && it.disposition=="visible" })
            val second=finish(f,prepare(f),first)
            assertEquals(games,entries(f,second).map { it.gameId }.toSet())
            assertEquals(4L,f.count("game_identity")); assertEquals(4L,f.count("local_library_source_identity"))
            assertUnpublished(f)
        }
    }

    @Test fun admittedDescriptorPinsCurrentCandidateWithoutSuppressingItsMemberEarly() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); val s=finish(f,prepare(f)); val entries=entries(f,s)
            assertEquals(2L,s.entryCount); assertEquals(2,entries.size)
            assertEquals(f.currentCandidates().single().toString(),entries.single { it.candidateGameId!=null }.candidateGameId)
            assertTrue(entries.all { it.disposition=="visible" && it.classification=="NeedsPlatform" })
            assertEquals(0L,f.count("library_projection_coverage")); assertUnpublished(f)
        }
    }

    @Test fun malformedDescriptorRetainsAnExplicitReviewEntry() = runBlocking {
        withLibraryScanFixture { f ->
            f.data="../../outside.bin\n".toByteArray(); f.roots(1)
            val s=finish(f,prepare(f)); val review=entries(f,s).single { it.disposition=="review" }
            assertNull(review.candidateGameId); assertEquals("NeedsPlatform",review.classification)
            val reason=f.store.assetTransaction { usePrepared("SELECT reason FROM descriptor_batch_item") { check(it.step()); it.getText(0) } }
            assertEquals(reason,review.reason); assertEquals(2L,s.entryCount); assertUnpublished(f)
        }
    }

    @Test fun provedOverlappingRootsReuseTheSelectedOwnerEntryExactly() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.overlap=true; f.roots(2)
            val action=prepare(f,verifier=overlapProof())
            val p=LibraryProjectionProgress.forStore(f.store); var s=toEntries(p,found(p.begin(action)))
            s=found(p.advance(id(s),s.buildRevision)); assertEquals(2L,s.entryCount)
            val firstRows=entries(f,s); val clock=output(f)
            s=found(p.advance(id(s),s.buildRevision)); assertEquals(2L,s.entryCount)
            assertEquals(clock+1,output(f)); assertEquals(firstRows,entries(f,s))
            assertTrue(firstRows.all { it.rootId==root(f,"root-1") })
            s=found(p.advance(id(s),s.buildRevision)); assertEquals("coverage",s.phase)
            assertEquals(2L,f.count("game_identity")); assertUnpublished(f); p.close()
        }
    }

    @Test fun contentThenNearestAncestorThenRootMappingsApplyWithoutChangingChoices() = runBlocking {
        withLibraryScanFixture { f ->
            f.folderDepth=2; f.roots(1)
            lateinit var content: ManualMappingRecord
            lateinit var near: ManualMappingRecord
            val action=prepare(f,before={
                val candidate=f.currentCandidates().single()
                f.mapping(candidate,ManualMappingScope.Root,"nes")
                f.mapping(candidate,ManualMappingScope.Ancestor,"snes","root-0-folder-1")
                near=f.mapping(candidate,ManualMappingScope.Ancestor,"psx","root-0-folder-2")
                content=f.mapping(candidate,ManualMappingScope.ContentSet,"genesis")
            })
            val s=finish(f,action); val actual=entries(f,s)
            assertEquals(content.mappingId.toString(),actual.single { it.candidateGameId!=null }.mappingId)
            assertEquals("genesis",actual.single { it.candidateGameId!=null }.platformId)
            assertEquals(near.mappingId.toString(),actual.single { it.candidateGameId==null }.mappingId)
            assertEquals("psx",actual.single { it.candidateGameId==null }.platformId)
            assertEquals(4L,f.count("manual_mapping_revision")); assertUnpublished(f)
        }
    }

    @Test fun overlappingRootRuleCannotOverrideAnExplicitAncestorRule() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.overlap=true; f.roots(2)
            lateinit var ancestor: ManualMappingRecord
            val action=prepare(f,overlapProof(),before={
                mapping(f,"root-1",ManualMappingScope.Root,"nes")
                ancestor=mapping(f,"root-0",ManualMappingScope.Ancestor,"snes","root-1")
            })
            val s=finish(f,action)
            assertTrue(entries(f,s).all { it.platformId=="snes" && it.mappingId==ancestor.mappingId.toString() })
            assertEquals(2L,f.count("manual_mapping_revision")); assertUnpublished(f)
        }
    }

    @Test fun agreeingMappingGroupHasDeterministicRepresentativeAndClearsRemainConflicts() = runBlocking {
        for(clear in listOf(false,true)) withLibraryScanFixture { f ->
            f.roots(1); val choices=mutableListOf<ManualMappingRecord>()
            val action=prepare(f,before={
                val candidate=f.currentCandidates().single()
                choices+=f.mapping(candidate,ManualMappingScope.ContentSet,"psx")
                choices+=f.mapping(candidate,ManualMappingScope.ContentSet,"psx")
                if(clear) f.correct(choices.last(),null)
            })
            val s=finish(f,action); val descriptor=entries(f,s).single { it.candidateGameId!=null }
            if(clear) {
                assertEquals("MappingConflict",descriptor.classification); assertEquals("review",descriptor.disposition)
                assertNull(descriptor.platformId); assertNull(descriptor.mappingId)
            } else {
                assertEquals("psx",descriptor.platformId)
                assertEquals(choices.minBy { it.mappingId.toString() }.mappingId.toString(),descriptor.mappingId)
                assertEquals(1L,descriptor.mappingRevision)
            }
            assertEquals(if(clear) 3L else 2L,f.count("manual_mapping_revision")); assertUnpublished(f)
        }
    }

    @Test fun malformedNullableAndOversizedMappingFieldsRefuseInsteadOfBecomingAbsent() = runBlocking {
        for(change in listOf("ancestorDocumentId=zeroblob(36)","ancestorDocumentId=zeroblob(1000000)","scopeKind=zeroblob(1000000)")) withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.roots(1)
            val action=prepare(f,before={
                mapping(f,"root-0",ManualMappingScope.Root,"nes")
                f.store.assetTransaction { execSQL("UPDATE manual_mapping SET $change") }
            })
            val p=LibraryProjectionProgress.forStore(f.store); val old=toEntries(p,found(p.begin(action)))
            assertEquals(LibraryProjectionResult.Unavailable,p.advance(id(old),old.buildRevision))
            assertEquals(LibraryProjectionResult.Found(old),p.inspect(id(old))); assertEquals(0L,f.count("library_projection_entry")); p.close()
        }
    }

    @Test fun damagedBatchCannotAuthorizeAnEntryOrInventAReviewReason() = runBlocking {
        for(change in listOf("outcomeFingerprint='${"0".repeat(64)}'","grammar=zeroblob(1000000)","outcomeFingerprint=CAST(outcomeFingerprint AS BLOB)","reason=zeroblob(2)")) withLibraryScanFixture { f ->
            f.roots(1)
            val action=prepare(f,before={ f.store.assetTransaction { execSQL("UPDATE descriptor_batch_item SET $change") } })
            val p=LibraryProjectionProgress.forStore(f.store); val old=toEntries(p,found(p.begin(action)))
            assertEquals(LibraryProjectionResult.Ineligible,p.advance(id(old),old.buildRevision))
            assertEquals(0L,f.count("library_projection_entry")); assertEquals(LibraryProjectionResult.Found(old),p.inspect(id(old))); p.close()
        }
    }

    @Test fun ignoredAlteredExtraAndSourceWritesRollbackEntryAndProgressTogether() = runBlocking {
        for(fault in listOf("ignore","alter","extra","source")) withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.roots(1); val action=prepare(f)
            val p=LibraryProjectionProgress.forStore(f.store); val old=toEntries(p,found(p.begin(action))); val clock=output(f); val source=source(f)
            if(fault=="ignore") f.store.assetTransaction {
                execSQL("CREATE TEMP TRIGGER ignore_entry BEFORE INSERT ON library_projection_entry BEGIN SELECT RAISE(IGNORE); END")
            }
            val faulty=LibraryProjectionProgress.forTesting(f.store) { db,cut -> if(cut=="entry") when(fault) {
                "alter" -> db.execSQL("UPDATE library_projection_entry SET classification='MappingConflict',disposition='review'")
                "extra" -> db.execSQL("UPDATE library_projection_build SET entryCount=entryCount")
                "source" -> db.execSQL("UPDATE scan_observation SET flags=1")
            } }
            assertFalse(faulty.advance(id(old),old.buildRevision) is LibraryProjectionResult.Found)
            assertEquals(LibraryProjectionResult.Found(old),p.inspect(id(old))); assertEquals(0L,f.count("library_projection_entry"))
            assertEquals(clock,output(f)); assertEquals(source,source(f)); assertUnpublished(f); faulty.close(); p.close()
        }
    }

    @Test fun entriesPageCountsDirectoriesAndResumesAfterDurableReopen() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.folderDepth=63; f.roots(1); val action=prepare(f)
            val p=LibraryProjectionProgress.forStore(f.store); var s=toEntries(p,found(p.begin(action)))
            s=found(p.advance(id(s),s.buildRevision)); assertEquals(64L,s.processedCount); assertNotNull(s.afterDocumentId)
            p.close(); f.store.close()
            val reopened=DurableStore.open(InstrumentationRegistry.getInstrumentation().targetContext,f.name)
            try {
                val resumed=LibraryProjectionProgress.forStore(reopened)
                assertEquals(LibraryProjectionResult.Found(s),resumed.begin(action))
                s=found(resumed.advance(id(s),s.buildRevision)); assertEquals(65L,s.processedCount); assertEquals(2L,s.entryCount)
                s=found(resumed.advance(id(s),s.buildRevision)); assertEquals("coverage",s.phase); assertEquals(0L,s.processedCount)
                // Parents without coverage share one commit (baseline 33): both pass coverage together.
                s=found(resumed.advance(id(s),s.buildRevision)); assertEquals("suppress",s.phase); assertEquals(0L,s.processedCount); resumed.close()
            } finally { reopened.close() }
        }
    }

    @Test fun missingPlatformRetainsDesiredMappingAndMalformedRegistryNeverMeansMissing() = runBlocking {
        for(malformed in listOf(false,true)) withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.roots(1)
            lateinit var choice: ManualMappingRecord
            val action=prepare(f,before={
                choice=mapping(f,"root-0",ManualMappingScope.Root,"psx")
                f.store.assetTransaction {
                    execSQL(if(malformed) "UPDATE platform SET registryVersion=1.5 WHERE platformId='psx'" else "DELETE FROM platform WHERE platformId='psx'")
                }
            })
            if(malformed) {
                val p=LibraryProjectionProgress.forStore(f.store); val old=toEntries(p,found(p.begin(action)))
                assertEquals(LibraryProjectionResult.Ineligible,p.advance(id(old),old.buildRevision))
                assertEquals(0L,f.count("library_projection_entry")); p.close()
            } else {
                val s=finish(f,action)
                assertTrue(entries(f,s).all { it.classification=="MappingUnavailable" && it.disposition=="review" &&
                    it.platformId==null && it.mappingId==choice.mappingId.toString() && it.mappingRevision==choice.revision })
                assertEquals(0L,f.count("platform","platformId='psx'"))
            }
            assertEquals(1L,f.count("manual_mapping_revision")); assertUnpublished(f)
        }
    }

    @Test fun sixtyFiveDistinctGamesUseTwoAtomicEntryPages() = runBlocking {
        withLibraryScanFixture { f ->
            val action = prepareSixtyFive(f)
            val progress = LibraryProjectionProgress.forTesting(f.store, clock = { 0L })
            try {
                val start = toEntries(progress, found(progress.begin(action)))
                val expected = preparedEntryIdentities(f, start)
                val first = found(progress.advance(id(start), start.buildRevision))
                assertEntryPage(f, progress, first, expected.take(64), start, start.outputRevision + 65)
                assertNull(first.afterRootId)
                assertEquals(expected[63].first, first.afterDocumentId)
                val firstRows = entries(f, first)
                val firstStamps = entryStamps(f, first)
                val last = found(progress.advance(id(first), first.buildRevision))
                assertEntryPage(f, progress, last, expected, first, start.outputRevision + 67)
                assertEquals(root(f, "root-0"), last.afterRootId)
                assertNull(last.afterDocumentId)
                assertTrue(entries(f, last).containsAll(firstRows))
                assertTrue(entryStamps(f, last).containsAll(firstStamps))
                assertCoverageStarts(f, progress, last, start.outputRevision + 68)
            } finally { progress.close() }
        }
    }

    @Test fun softDeadlineCommitsOnlyTheVerifiedPrefixAndResumesAtomically() = runBlocking {
        for (prefix in listOf(1, 7)) withLibraryScanFixture { f ->
            val action = prepareSixtyFive(f)
            var clockReads = 0
            val progress = LibraryProjectionProgress.forTesting(f.store, clock = {
                when (val read = clockReads++) {
                    0 -> 0L
                    else -> if (read < prefix) 199_999_999L else 200_000_000L
                }
            })
            val start = toEntries(progress, found(progress.begin(action)))
            val expected = preparedEntryIdentities(f, start)
            val partial = try {
                found(progress.advance(id(start), start.buildRevision)).also {
                    assertEntryPage(f, progress, it, expected.take(prefix), start, start.outputRevision + prefix + 1)
                    assertNull(it.afterRootId)
                    assertEquals(expected[prefix - 1].first, it.afterDocumentId)
                }
            } finally { progress.close() }
            val beforeEntries = entries(f, partial)
            val beforeStamps = entryStamps(f, partial)
            val beforeEvidence = source(f)
            f.store.close()

            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val reopened = LibraryScanFixture(DurableStore.open(context, f.name), f.name)
            try {
                for (cut in listOf("entry", "state")) {
                    lateinit var cancelled: LibraryProjectionProgress
                    var reachedCut = false
                    cancelled = LibraryProjectionProgress.forTesting(reopened.store, clock = { 0L }) { _, at ->
                        if (at == cut) {
                            reachedCut = true
                            cancelled.close()
                        }
                    }
                    try {
                        assertEquals(LibraryProjectionResult.Found(partial), cancelled.inspect(id(partial)))
                        assertEquals(beforeEntries, entries(reopened, partial))
                        assertEquals(beforeStamps, entryStamps(reopened, partial))
                        assertEquals(LibraryProjectionResult.Cancelled, cancelled.advance(id(partial), partial.buildRevision))
                        assertTrue("reached $cut before rollback", reachedCut)
                    } finally { cancelled.close() }
                    val readback = LibraryProjectionProgress.forTesting(reopened.store, clock = { 0L })
                    try {
                        assertEntryPage(reopened, readback, partial, expected.take(prefix), start,
                            start.outputRevision + prefix + 1)
                        assertEquals(beforeEntries, entries(reopened, partial))
                        assertEquals(beforeStamps, entryStamps(reopened, partial))
                        assertEquals(beforeEvidence, source(reopened))
                    } finally { readback.close() }
                }
                val resume = LibraryProjectionProgress.forTesting(reopened.store, clock = { 0L })
                try {
                    val last = found(resume.advance(id(partial), partial.buildRevision))
                    assertEntryPage(reopened, resume, last, expected, partial, start.outputRevision + 67)
                    assertEquals(root(reopened, "root-0"), last.afterRootId)
                    assertNull(last.afterDocumentId)
                    assertTrue(entries(reopened, last).containsAll(beforeEntries))
                    assertTrue(entryStamps(reopened, last).containsAll(beforeStamps))
                    assertEquals(beforeEvidence, source(reopened))
                    assertCoverageStarts(reopened, resume, last, start.outputRevision + 68)
                } finally { resume.close() }
            } finally { reopened.store.close() }
        }
    }

    private suspend fun prepareSixtyFive(f: LibraryScanFixture): UUID {
        f.entryDisplayName = "game.rom"
        f.extraOrdinaryDocuments = 63
        f.roots(1)
        return prepare(f)
    }

    private suspend fun preparedEntryIdentities(f: LibraryScanFixture, state: LibraryProjectionBuildRow) =
        f.store.assetTransaction {
            usePrepared("SELECT documentId,gameId FROM library_projection_input WHERE buildId=? ORDER BY documentId") {
                it.bindText(1, state.buildId)
                buildList { while (it.step()) add(it.getText(0) to it.getText(1)) }
            }
        }.also {
            assertEquals(65, it.size)
            assertEquals(65, it.map { row -> row.second }.toSet().size)
        }

    private suspend fun entryStamps(f: LibraryScanFixture, state: LibraryProjectionBuildRow) =
        f.store.assetTransaction {
            usePrepared("SELECT gameId,stamp FROM library_projection_entry_evidence WHERE buildId=? ORDER BY gameId") {
                it.bindText(1, state.buildId)
                buildList { while (it.step()) add(it.getText(0) to it.getText(1)) }
            }
        }

    private suspend fun assertEntryPage(f: LibraryScanFixture, progress: LibraryProjectionProgress,
        state: LibraryProjectionBuildRow, expected: List<Pair<String, String>>, previous: LibraryProjectionBuildRow, epoch: Long) {
        assertEquals("entries", state.phase)
        assertEquals(expected.size.toLong(), state.entryCount)
        assertEquals(expected.size.toLong(), state.processedCount)
        assertEquals(expected.size.toLong(), f.count("library_projection_entry"))
        assertEquals(expected, entries(f, state).sortedBy { it.documentId }.map { it.documentId to it.gameId })
        assertEquals(previous.buildRevision + 1, state.buildRevision)
        assertEquals(epoch, state.outputRevision)
        assertEquals(epoch, output(f))
        assertEquals(LibraryProjectionResult.Found(state), progress.inspect(id(state)))
        assertUnpublished(f)
    }

    private suspend fun assertCoverageStarts(f: LibraryScanFixture, progress: LibraryProjectionProgress,
        last: LibraryProjectionBuildRow, epoch: Long) {
        val coverage = found(progress.advance(id(last), last.buildRevision))
        assertEquals("coverage", coverage.phase)
        assertEquals(65L, coverage.entryCount)
        assertEquals(last.buildRevision + 1, coverage.buildRevision)
        assertEquals(epoch, output(f))
        assertEquals(LibraryProjectionResult.Found(coverage), progress.inspect(id(coverage)))
        assertUnpublished(f)
    }

    @Test fun damagedBirthAndForgedPreparedOwnerOrGameCannotCreateEntries() = runBlocking {
        for(fault in listOf("birth","owner","game")) withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.roots(2); val action=prepare(f)
            // Deliberately damaged but current-clock source fixture: semantic validation must still refuse.
            f.store.assetTransaction {
                when(fault) {
                    "birth" -> execSQL("UPDATE local_library_source_identity SET originDigest='${"0".repeat(64)}'")
                    "owner" -> execSQL("UPDATE library_preparation_item SET ownerRootId=(SELECT rootId FROM library_root r WHERE r.rootId<>library_preparation_item.rootId ORDER BY rootId LIMIT 1) WHERE kind='bound'")
                    "game" -> execSQL("UPDATE library_preparation_item SET gameId=(SELECT gameId FROM local_library_source_identity i WHERE i.entryDocumentId<>library_preparation_item.documentId ORDER BY gameId LIMIT 1) WHERE kind='bound'")
                }
                val epoch=requireNotNull(ProjectionEvidenceEpoch.current(this))
                execSQL("UPDATE library_preparation SET evidenceRevision=${epoch+1}")
            }
            val p=LibraryProjectionProgress.forStore(f.store); val old=toEntries(p,found(p.begin(action)))
            assertEquals(LibraryProjectionResult.Ineligible,p.advance(id(old),old.buildRevision))
            assertEquals(LibraryProjectionResult.Found(old),p.inspect(id(old))); assertEquals(0L,f.count("library_projection_entry"))
            assertEquals(4L,f.count("game_identity")); assertUnpublished(f); p.close()
        }
    }

    @Test fun entryCloseGrowthExpiryAndMappingEditCannotEscapeTheCommitFence() = runBlocking {
        for(fault in listOf("close","growth","mapping")) withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.roots(1)
            val action=prepare(f,before={ mapping(f,"root-0",ManualMappingScope.Root,"nes") })
            val p=LibraryProjectionProgress.forStore(f.store); val old=toEntries(p,found(p.begin(action)))
            val clock=output(f); val source=source(f); var now=0L
            lateinit var faulty: LibraryProjectionProgress
            faulty=LibraryProjectionProgress.forTesting(f.store,ReconciliationGrowthBudget({ true },{ now })) { db,cut ->
                if(cut=="entry") when(fault) {
                    "close" -> faulty.close()
                    "growth" -> now=30_000_000_001L
                    "mapping" -> db.execSQL("UPDATE manual_mapping_revision SET selectedPlatformId='snes'")
                }
            }
            val result=faulty.advance(id(old),old.buildRevision)
            assertEquals(when(fault) {
                "close" -> LibraryProjectionResult.Cancelled
                "growth" -> LibraryProjectionResult.CapacityRefused
                else -> LibraryProjectionResult.Changed
            },result)
            assertEquals(LibraryProjectionResult.Found(old),p.inspect(id(old))); assertEquals(0L,f.count("library_projection_entry"))
            assertEquals(clock,output(f)); assertEquals(source,source(f)); assertUnpublished(f); faulty.close(); p.close()
        }
    }

    @Test fun reusedEntryMismatchIsRefusedInsteadOfOverwritten() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.overlap=true; f.roots(2); val action=prepare(f,overlapProof())
            val p=LibraryProjectionProgress.forStore(f.store); var s=toEntries(p,found(p.begin(action)))
            s=found(p.advance(id(s),s.buildRevision)); assertEquals(2L,s.entryCount)
            // Controlled output damage with a matching stamp tests exact reused-row comparison itself.
            f.store.assetTransaction {
                execSQL("UPDATE library_projection_entry SET disposition='review',classification='MappingConflict'")
                val epoch=requireNotNull(LibraryProjectionEpoch.current(this))
                execSQL("UPDATE library_projection_build SET outputRevision=${epoch+1} WHERE activeSlot=1")
            }
            s=found(p.inspect(id(s))); val clock=output(f)
            assertEquals(LibraryProjectionResult.Ineligible,p.advance(id(s),s.buildRevision))
            assertEquals(clock,output(f)); assertEquals(LibraryProjectionResult.Found(s),p.inspect(id(s)))
            assertTrue(entries(f,s).all { it.classification=="MappingConflict" }); assertUnpublished(f); p.close()
        }
    }

    private fun id(s: LibraryProjectionBuildRow)=UUID.fromString(s.buildId)
    private fun found(result: LibraryProjectionResult): LibraryProjectionBuildRow {
        assertTrue("Expected progress, got $result",result is LibraryProjectionResult.Found)
        return (result as LibraryProjectionResult.Found).state
    }
    private fun noProof()=RootScopeProofVerifier { _, _ -> error("Unexpected root proof") }
    private fun overlapProof()=RootScopeProofVerifier { first,second ->
        when(first.treeDocumentId to second.treeDocumentId) {
            "root-0" to "root-1" -> RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated
            "root-1" to "root-0" -> RootScopeRelation.SecondContainsFirst to RootScopeProofKind.ProviderValidated
            else -> error("Unexpected roots")
        }
    }
    private suspend fun prepare(f: LibraryScanFixture, verifier: RootScopeProofVerifier = noProof(), before: suspend () -> Unit = {}): UUID {
        // Controlled registry rows, not a claim that platform catalog/format compatibility is qualified.
        f.store.assetTransaction {
            for(platform in listOf("nes","snes","psx","genesis")) execSQL("INSERT OR IGNORE INTO platform VALUES ('$platform',1)")
        }
        val result=f.controller(preparation={ before(); LibraryPreparationCoordinator.forStore(f.store,verifier) }).scanGames()
        assertEquals(LibraryScanStatus.PreparationFinished,result)
        return (ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action.actionId
    }
    private suspend fun toEntries(p: LibraryProjectionProgress, initial: LibraryProjectionBuildRow): LibraryProjectionBuildRow {
        var state=initial
        repeat(300) {
            if(state.phase=="entries") return state
            state=found(p.advance(id(state),state.buildRevision))
        }
        error("Preparation traversal did not finish")
    }
    private suspend fun finish(f: LibraryScanFixture, action: UUID, previous: LibraryProjectionBuildRow? = null): LibraryProjectionBuildRow {
        val p=LibraryProjectionProgress.forStore(f.store)
        try {
            var state=found(if(previous==null) p.begin(action) else p.restart(action,id(previous),previous.buildRevision))
            val source=source(f); val settings=f.store.snapshot()
            repeat(300) {
                if(state.phase=="coverage") {
                    assertEquals(source,source(f)); assertEquals(settings,f.store.snapshot()); return state
                }
                state=found(p.advance(id(state),state.buildRevision))
            }
            error("Entry traversal did not finish")
        } finally { p.close() }
    }
    private suspend fun root(f: LibraryScanFixture, tree: String)=f.store.assetTransaction {
        usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId=?") { it.bindText(1,tree); check(it.step()); it.getText(0) }
    }
    private suspend fun mapping(f: LibraryScanFixture, tree: String, scope: ManualMappingScope, platform: String, ancestor: String?=null): ManualMappingRecord {
        val change=ManualMappingChange(UUID.randomUUID(),UUID.randomUUID(),UUID.fromString(root(f,tree)),scope,"a".repeat(64),null,ancestor,platform,null)
        return (f.store.manualMappings().record(change) as ManualMappingResult.Recorded).value
    }
    private suspend fun entries(f: LibraryScanFixture, s: LibraryProjectionBuildRow)=f.store.assetTransaction {
        val ids=usePrepared("SELECT gameId FROM library_projection_entry WHERE buildId=? ORDER BY gameId") {
            it.bindText(1,s.buildId); buildList { while(it.step()) add(it.getText(0)) }
        }
        ids.map { requireNotNull(LibraryProjectionQueries.entry(this,s.buildId,it)) }
    }
    private suspend fun output(f: LibraryScanFixture)=f.store.assetTransaction { requireNotNull(LibraryProjectionEpoch.current(this)) }
    private suspend fun source(f: LibraryScanFixture)=f.store.assetTransaction { requireNotNull(ProjectionEvidenceEpoch.current(this)) }
    private suspend fun assertUnpublished(f: LibraryScanFixture) {
        assertEquals(0L,f.count("library_projection_head")); assertEquals(0L,f.count("library_projection_count"))
    }
}
