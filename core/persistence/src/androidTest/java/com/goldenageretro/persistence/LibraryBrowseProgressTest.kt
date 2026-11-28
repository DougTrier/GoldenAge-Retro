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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryBrowseProgressTest {
    @Test fun missingSourceNeverCreatesABrowseCandidate() = runBlocking {
        withLibraryScanFixture { f ->
            assertEquals(LibraryBrowseResult.NoSource,LibraryBrowseProgress.forStore(f.store,"en-US").publish())
            assertEquals(0L,f.count("library_browse_build"))
            assertEquals(0L,f.count("library_browse_head"))
        }
    }

    @Test fun completeLegacyAndSelectedHeadsPublishOnlyVisibleStableGames() = runBlocking {
        for(version in listOf(1L,2L)) withLibraryScanFixture { f ->
            f.roots(1); val source=publish(f,version)
            val clocks=f.store.assetTransaction { ProjectionEvidenceEpoch.current(this) to LibraryProjectionEpoch.current(this) }
            val result=LibraryBrowseProgress.forStore(f.store,"en-US").publish()
            assertTrue("$result",result is LibraryBrowseResult.Published)
            val published=result as LibraryBrowseResult.Published
            assertEquals(source.buildId,published.source.buildId.toString())
            assertEquals(1L,published.visibleCount)
            f.store.assetTransaction {
                val head=LibraryBrowseQueries.head(this)
                assertEquals(published.browseId.toString(),head?.browseId)
                assertEquals("published",LibraryBrowseQueries.read(this,published.browseId)?.phase)
                usePrepared("SELECT displayTitle,titleOrigin,alphaGroup,unknownOrder,hex(sortKey),gameId,originBuildId FROM library_browse_entry") {
                    assertTrue(it.step()); assertEquals("game.m3u",it.getText(0))
                    assertEquals("source-label",it.getText(1)); assertEquals("G",it.getText(2))
                    assertEquals(0L,it.getLong(3)); assertTrue(it.getText(4).isNotEmpty())
                    assertEquals(source.buildId,it.getText(6)); assertFalse(it.step())
                }
                assertEquals(clocks,ProjectionEvidenceEpoch.current(this) to LibraryProjectionEpoch.current(this))
            }
        }
    }

    @Test fun emptyAndUnknownSourceLabelsRemainTruthfulPublishedViews() = runBlocking {
        withLibraryScanFixture { f ->
            f.includeDescriptor=false; f.roots(1); publish(f)
            val empty=LibraryBrowseProgress.forStore(f.store,"en-US").publish()
            assertTrue("$empty",empty is LibraryBrowseResult.Published)
            assertEquals(0L,(empty as LibraryBrowseResult.Published).visibleCount)
            assertEquals(0L,f.count("library_browse_entry"))
        }
        withLibraryScanFixture { f ->
            f.entryDisplayName=""; f.roots(1); publish(f)
            val source=LibraryPublishedReader.forStore(f.store).begin() as LibraryPublishedResult.Page
            assertEquals(2,source.cards.size)
            assertTrue(source.cards.any { it.sourceDisplayName=="" })
            val result=LibraryBrowseProgress.forStore(f.store,"en-US").publish()
            assertTrue("$result",result is LibraryBrowseResult.Published)
            assertEquals(2L,(result as LibraryBrowseResult.Published).visibleCount)
            f.store.assetTransaction {
                usePrepared("SELECT displayTitle,titleOrigin,alphaGroup,unknownOrder,sortKey FROM library_browse_entry WHERE titleOrigin='unknown'") {
                    assertTrue(it.step()); assertTrue(it.isNull(0)); assertEquals("unknown",it.getText(1))
                    assertTrue(it.isNull(2)); assertEquals(1L,it.getLong(3)); assertTrue(it.isNull(4))
                    assertFalse(it.step())
                }
            }
        }
    }

    @Test fun retainedOfflineGroupKeepsHistoricalTitleAndUnavailableCount() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); val old=publish(f); f.omittedDocumentIds=setOf("root-0-bin")
            publish(f)
            val result=LibraryBrowseProgress.forStore(f.store,"en-US").publish()
            assertTrue("$result",result is LibraryBrowseResult.Published)
            f.store.assetTransaction {
                usePrepared("SELECT displayTitle,originBuildId,unavailable FROM library_browse_entry") {
                    assertTrue(it.step()); assertEquals("game.m3u",it.getText(0))
                    assertEquals(old.buildId,it.getText(1)); assertEquals(1L,it.getLong(2)); assertFalse(it.step())
                }
                assertEquals(1L,LibraryBrowseQueries.read(this,(result as LibraryBrowseResult.Published).browseId)?.unavailableCount)
            }
        }
    }

    @Test fun longLibraryStagesBoundedPageThenPublishesExactRowsAndCounts() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=40; f.roots(1); publish(f)
            var observedStaged=false
            val writer=LibraryBrowseProgress.forTesting(f.store,"en-US") { page ->
                if(page==1) {
                    assertEquals(0L,f.count("library_browse_head"))
                    assertEquals(1L,f.count("library_browse_build","activeSlot=1"))
                    assertTrue(f.count("library_browse_entry") in 1..32)
                    observedStaged=true
                }
            }
            val result=writer.publish()
            assertTrue("$result",result is LibraryBrowseResult.Published)
            assertTrue(observedStaged)
            assertEquals(41L,(result as LibraryBrowseResult.Published).visibleCount)
            assertEquals(41L,f.count("library_browse_entry","browseId='${result.browseId}'"))
            assertEquals(1L,f.count("library_browse_head"))
        }
    }

    @Test fun cancellationKeepsOldHeadAndRequiresExactExplicitRestart() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=40; f.roots(1); publish(f)
            val first=LibraryBrowseProgress.forTesting(f.store,"en-US") { page ->
                if(page==1) throw CancellationException("fixture stop")
            }.publish()
            assertEquals(LibraryBrowseResult.Cancelled,first)
            assertEquals(0L,f.count("library_browse_head"))
            assertTrue(f.count("library_browse_entry") in 1..32)
            val required=LibraryBrowseProgress.forStore(f.store,"en-US").publish()
            assertTrue("$required",required is LibraryBrowseResult.RestartRequired)
            val state=required as LibraryBrowseResult.RestartRequired
            assertEquals(LibraryBrowseResult.Changed,LibraryBrowseProgress.forStore(f.store,"en-US").publish(
                LibraryBrowseProgress.Restart(state.activeId,state.revision+1)))
            val restarted=LibraryBrowseProgress.forStore(f.store,"en-US").publish(
                LibraryBrowseProgress.Restart(state.activeId,state.revision))
            assertTrue("$restarted",restarted is LibraryBrowseResult.Published)
            assertEquals(1L,f.count("library_browse_build","phase='abandoned'"))
            assertEquals(1L,f.count("library_browse_head"))
        }
    }

    @Test fun changedPublishedSourceCannotCompleteAnOldBrowseCandidate() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=40; f.roots(1); publish(f)
            val result=LibraryBrowseProgress.forTesting(f.store,"en-US") { page ->
                if(page==1) { f.extraOrdinaryDocuments=42; publish(f) }
            }.publish()
            assertEquals(LibraryBrowseResult.SourceChanged,result)
            assertEquals(0L,f.count("library_browse_head"))
            assertEquals(1L,f.count("library_browse_build","activeSlot=1"))
        }
    }

    @Test fun interruptedReplacementLeavesPriorBrowseHeadAndRowsReadable() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); publish(f)
            val first=LibraryBrowseProgress.forStore(f.store,"en-US").publish() as LibraryBrowseResult.Published
            f.extraOrdinaryDocuments=40; publish(f)
            val interrupted=LibraryBrowseProgress.forTesting(f.store,"en-US") { page ->
                if(page==1) throw CancellationException("fixture stop")
            }.publish()
            assertEquals(LibraryBrowseResult.Cancelled,interrupted)
            f.store.assetTransaction { assertEquals(first.browseId.toString(),LibraryBrowseQueries.head(this)?.browseId) }
            assertEquals(1L,f.count("library_browse_entry","browseId='${first.browseId}'"))
            assertEquals(1L,f.count("library_browse_build","activeSlot=1"))
        }
    }

    @Test fun ignoredEntryInsertRollsBackTheUnpublishedCandidate() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); publish(f)
            f.store.assetTransaction { execSQL("CREATE TRIGGER browse_ignore_fixture BEFORE INSERT ON library_browse_entry BEGIN SELECT RAISE(IGNORE); END") }
            val result=LibraryBrowseProgress.forStore(f.store,"en-US").publish()
            assertEquals(LibraryBrowseResult.InvalidSnapshot,result)
            assertEquals(0L,f.count("library_browse_build")); assertEquals(0L,f.count("library_browse_head"))
            f.store.assetTransaction { execSQL("DROP TRIGGER browse_ignore_fixture") }
        }
    }

    @Test fun alteredEntryReadbackRejectsAnAcknowledgedInsert() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); publish(f)
            f.store.assetTransaction { execSQL("CREATE TRIGGER browse_alter_fixture AFTER INSERT ON library_browse_entry BEGIN UPDATE library_browse_entry SET displayTitle='altered' WHERE browseId=NEW.browseId AND gameId=NEW.gameId; END") }
            assertEquals(LibraryBrowseResult.InvalidSnapshot,LibraryBrowseProgress.forStore(f.store,"en-US").publish())
            assertEquals(0L,f.count("library_browse_build")); assertEquals(0L,f.count("library_browse_head"))
            f.store.assetTransaction { execSQL("DROP TRIGGER browse_alter_fixture") }
        }
    }

    @Test fun replacementCountsExplicitFavoriteHiddenAndRetainedOfflineFromOneChoiceEpoch() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); publish(f)
            val first=LibraryBrowseProgress.forStore(f.store,"en-US").publish() as LibraryBrowseResult.Published
            val game=f.store.assetTransaction {
                usePrepared("SELECT gameId FROM library_browse_entry WHERE browseId=?") {
                    it.bindText(1,first.browseId.toString()); assertTrue(it.step()); it.getText(0)
                }
            }
            f.store.assetTransaction {
                execSQL("INSERT INTO library_game_state VALUES ('$game',1,1,1,1,1,1)")
                assertEquals(1L,LibraryGameStateEpoch.current(this))
            }
            f.omittedDocumentIds=setOf("root-0-bin")
            publish(f)
            val replacement=LibraryBrowseProgress.forStore(f.store,"en-US").publish()
            assertTrue("$replacement",replacement is LibraryBrowseResult.Published)
            val id=(replacement as LibraryBrowseResult.Published).browseId.toString()
            f.store.assetTransaction {
                val counts=LibraryBrowseChoiceCounts.read(this,id,"all")!!
                assertEquals(1L,counts.choiceEpoch)
                assertEquals(1L,counts.sourceCount)
                assertEquals(1L,counts.sourceUnavailable)
                assertEquals(1L,counts.favoriteCount)
                assertEquals(1L,counts.favoriteUnavailable)
                assertEquals(1L,counts.hiddenCount)
                assertEquals(1L,counts.hiddenUnavailable)
                assertEquals(1L,counts.favoriteHiddenCount)
                assertEquals(1L,counts.favoriteHiddenUnavailable)
                assertEquals(first.browseId.toString(),LibraryBrowseQueries.read(this,first.browseId)?.browseId)
                assertEquals(id,LibraryBrowseQueries.head(this)?.browseId)
            }
        }
    }

    @Test fun choiceEditBetweenCandidatePagesRefusesMixedEpochAndKeepsOldHead() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=40; f.roots(1); publish(f)
            val first=LibraryBrowseProgress.forStore(f.store,"en-US").publish() as LibraryBrowseResult.Published
            var edited=false
            val result=LibraryBrowseProgress.forTesting(f.store,"en-US") { page ->
                if(page==1) {
                    val game=f.store.assetTransaction {
                        usePrepared("SELECT gameId FROM library_browse_entry WHERE browseId!=? LIMIT 1") {
                            it.bindText(1,first.browseId.toString()); assertTrue(it.step()); it.getText(0)
                        }
                    }
                    f.store.assetTransaction { execSQL("INSERT INTO library_game_state VALUES ('$game',1,NULL,1,1,0,1)") }
                    edited=true
                }
            }.publish()
            assertTrue(edited)
            assertEquals(LibraryBrowseResult.Changed,result)
            f.store.assetTransaction {
                assertEquals(first.browseId.toString(),LibraryBrowseQueries.head(this)?.browseId)
                assertEquals(1L,LibraryGameStateEpoch.current(this))
                assertTrue(LibraryBrowseQueries.active(this)?.let { active ->
                    LibraryBrowseChoiceCounts.read(this,active.browseId,"all")?.sourceCount } in 1L..32L)
            }
        }
    }

    @Test fun ignoredDerivedCountInsertRollsBackCandidateAndPreservesOldHead() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); publish(f)
            val first=LibraryBrowseProgress.forStore(f.store,"en-US").publish() as LibraryBrowseResult.Published
            f.store.assetTransaction { execSQL("CREATE TRIGGER choice_count_ignore_fixture BEFORE INSERT ON library_browse_choice_count BEGIN SELECT RAISE(IGNORE); END") }
            assertEquals(LibraryBrowseResult.InvalidSnapshot,LibraryBrowseProgress.forStore(f.store,"en-US").publish())
            f.store.assetTransaction {
                assertEquals(first.browseId.toString(),LibraryBrowseQueries.head(this)?.browseId)
                assertEquals(1L,usePrepared("SELECT COUNT(*) FROM library_browse_build") {
                    assertTrue(it.step()); it.getLong(0)
                })
                execSQL("DROP TRIGGER choice_count_ignore_fixture")
            }
        }
    }

    private suspend fun publish(f: LibraryScanFixture, version: Long=2): LibraryProjectionBuildRow {
        val verifier=RootScopeProofVerifier { _,_ -> error("Single-root fixture has no peer") }
        assertEquals(LibraryScanStatus.PreparationFinished,
            f.controller(preparation={ LibraryPreparationCoordinator.forStore(f.store,verifier) }).scanGames())
        val action=(ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
        val writer=LibraryProjectionProgress.forTesting(f.store,projectionVersion=version)
        try {
            var result=writer.begin(action.actionId)
            repeat(1000) {
                assertTrue("$result",result is LibraryProjectionResult.Found)
                val state=(result as LibraryProjectionResult.Found).state
                if(state.phase=="published") return state
                result=writer.advance(UUID.fromString(state.buildId),state.buildRevision)
            }
            error("Publication did not finish")
        } finally { writer.close() }
    }
}
