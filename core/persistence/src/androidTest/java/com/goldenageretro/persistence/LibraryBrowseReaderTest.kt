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

// T-case coverage (baseline 649): T120 (INV-120), IA-08.
@RunWith(AndroidJUnit4::class)
class LibraryBrowseReaderTest {
    @Test fun localChoiceScopesShareExactCountsAndPagedRows() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=50; f.roots(1); publishSource(f); publishBrowse(f)
            val source=LibraryBrowseCatalog.forTesting(f.store,"en-US").firstPage() as LibraryBrowseView.Page
            val first=source.games[0]; val second=source.games[1]
            val snapshot=f.store.snapshot()
            suspend fun choose(game: LibraryGamePreview, field: GameStateField, value: Boolean) {
                val result=f.store.setGameState(GameStateSet(snapshot.generation,snapshot.epoch,
                    UUID.randomUUID(),game.gameId,field,game.identityLinkRevision,0,value))
                assertTrue("$result",result is GameStateWrite.Durable)
            }
            choose(first,GameStateField.Hidden,true)
            choose(first,GameStateField.Favorite,true)
            choose(second,GameStateField.Favorite,true)
            val visible=LibraryBrowseCatalog.forTesting(f.store,"en-US")
            val page=visible.firstFiltered(LibraryBrowseScope.LIBRARY_VISIBLE) as LibraryBrowseView.Page
            assertEquals(LibraryBrowseScope.LIBRARY_VISIBLE,page.summary.scope)
            assertEquals(source.summary.browseId,page.summary.browseId)
            assertEquals(3L,page.summary.userStateEpoch)
            assertEquals(50L,page.summary.visibleCount)
            assertEquals(48,page.games.size)
            assertTrue(page.games.none { it.gameId==first.gameId })
            val last=visible.next(requireNotNull(page.nextToken)) as LibraryBrowseView.Page
            assertEquals(2,last.games.size); assertNull(last.nextToken)
            assertEquals(50,(page.games+last.games).map { it.gameId }.toSet().size)
            val favorites=LibraryBrowseCatalog.forTesting(f.store,"en-US")
                .firstFiltered(LibraryBrowseScope.LOCAL_FAVORITES) as LibraryBrowseView.Page
            assertEquals(2L,favorites.summary.visibleCount)
            assertEquals(setOf(first.gameId,second.gameId),favorites.games.map { it.gameId }.toSet())
            val visibleFavorites=LibraryBrowseCatalog.forTesting(f.store,"en-US")
                .firstFiltered(LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE) as LibraryBrowseView.Page
            assertEquals(1L,visibleFavorites.summary.visibleCount)
            assertEquals(second.gameId,visibleFavorites.games.single().gameId)
            f.store.assetTransaction {
                val plan=usePrepared("EXPLAIN QUERY PLAN SELECT e.gameId FROM library_browse_entry e INDEXED BY index_library_browse_entry_browseId_unknownOrder_sortKey_gameId LEFT JOIN library_game_state s ON s.gameId=e.gameId WHERE e.browseId=? AND s.favorite=1 AND (s.hidden IS NULL OR s.hidden=0) ORDER BY e.unknownOrder,e.sortKey,e.gameId LIMIT 49") {
                    it.bindText(1,source.summary.browseId.toString())
                    buildList { while(it.step()) add(it.getText(3)) }.joinToString(" ")
                }
                assertTrue(plan,plan.contains("index_library_browse_entry_browseId_unknownOrder_sortKey_gameId"))
                assertFalse(plan,plan.contains("TEMP B-TREE"))
            }
            assertEquals(51L,(LibraryBrowseCatalog.forTesting(f.store,"en-US")
                .firstFiltered(LibraryBrowseScope.SOURCE_ALL) as LibraryBrowseView.Page).summary.visibleCount)
        }
    }

    @Test fun hiddenOnlyLetterAndDamagedExcludedChoiceCannotClaimEmpty() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); publishSource(f); publishBrowse(f)
            val original=LibraryBrowseCatalog.forTesting(f.store,"en-US").firstPage() as LibraryBrowseView.Page
            val game=original.games.single()
            val snapshot=f.store.snapshot()
            for(field in listOf(GameStateField.Hidden,GameStateField.Favorite)) {
                val result=f.store.setGameState(GameStateSet(snapshot.generation,snapshot.epoch,
                    UUID.randomUUID(),game.gameId,field,game.identityLinkRevision,0,true))
                assertTrue("$result",result is GameStateWrite.Durable)
            }
            val visible=LibraryBrowseCatalog.forTesting(f.store,"en-US")
                .firstFiltered(LibraryBrowseScope.LIBRARY_VISIBLE) as LibraryBrowseView.Page
            assertEquals(0L,visible.summary.visibleCount); assertTrue(visible.games.isEmpty())
            val letter=LibraryBrowseCatalog.forTesting(f.store,"en-US")
                .firstFiltered(LibraryBrowseScope.LIBRARY_VISIBLE,letter="G") as LibraryBrowseView.Page
            assertFalse(letter.letterFound); assertEquals(0L,letter.summary.visibleCount)
            val allFavorites=LibraryBrowseCatalog.forTesting(f.store,"en-US")
                .firstFiltered(LibraryBrowseScope.LOCAL_FAVORITES) as LibraryBrowseView.Page
            assertEquals(1L,allFavorites.summary.visibleCount)
            assertEquals(game.gameId,allFavorites.games.single().gameId)
            val favoriteLetter=LibraryBrowseCatalog.forTesting(f.store,"en-US")
                .firstFiltered(LibraryBrowseScope.LOCAL_FAVORITES,letter="G") as LibraryBrowseView.Page
            assertTrue(favoriteLetter.letterFound)
            assertEquals(game.gameId,favoriteLetter.games.single().gameId)
            f.store.assetTransaction { execSQL("UPDATE library_game_state SET hidden=7") }
            assertEquals(LibraryBrowseView.InvalidView,LibraryBrowseCatalog.forTesting(f.store,"en-US")
                .firstFiltered(LibraryBrowseScope.LIBRARY_VISIBLE))
        }
    }

    @Test fun currentGameChoicesInvalidateOldPagesWithoutChangingPublishedSource() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.extraOrdinaryDocuments=50
            fixture.roots(1); publishSource(fixture); publishBrowse(fixture)
            val reader=LibraryBrowseReader.forStore(fixture.store,"en-US")
            val first=reader.begin() as LibraryBrowseRead.Page
            assertEquals(51L,first.snapshot.visibleCount)
            assertEquals(0L,first.snapshot.userStateEpoch)
            val target=first.cards.first()
            assertNull(target.favorite); assertNull(target.hidden)
            assertTrue(target.editable)
            val beforeBrowse=first.snapshot.browseId
            val snapshot=fixture.store.snapshot()
            val favorite=GameStateSet(snapshot.generation,snapshot.epoch,UUID.randomUUID(),target.gameId,
                GameStateField.Favorite,target.identityLinkRevision,0,false)
            val hidden=GameStateSet(snapshot.generation,snapshot.epoch,UUID.randomUUID(),target.gameId,
                GameStateField.Hidden,target.identityLinkRevision,0,true)
            val favoriteResult=fixture.store.setGameState(favorite) as GameStateWrite.Durable
            val hiddenResult=fixture.store.setGameState(hidden) as GameStateWrite.Durable
            assertEquals(LibraryBrowseRead.Changed,reader.next(requireNotNull(first.nextToken)))
            val current=LibraryBrowseCatalog.forTesting(fixture.store,"en-US").firstPage() as LibraryBrowseView.Page
            assertEquals(beforeBrowse,current.summary.browseId)
            assertEquals(2L,current.summary.userStateEpoch)
            assertEquals(51L,current.summary.visibleCount) // User filters/counts are a later consumer boundary.
            val selected=current.games.single { it.gameId==target.gameId }
            assertEquals(false,selected.favorite); assertEquals(true,selected.hidden)
            assertEquals(favoriteResult.revision,selected.favoriteRevision)
            assertEquals(hiddenResult.revision,selected.hiddenRevision)
            assertEquals(target.identityLinkRevision,selected.identityLinkRevision)
            fixture.store.assetTransaction {
                val plans=usePrepared("EXPLAIN QUERY PLAN SELECT e.gameId FROM library_browse_entry e INDEXED BY index_library_browse_entry_browseId_unknownOrder_sortKey_gameId LEFT JOIN library_game_state s ON s.gameId=e.gameId LEFT JOIN game_identity i ON i.gameId=e.gameId WHERE e.browseId=? ORDER BY e.unknownOrder,e.sortKey,e.gameId LIMIT 49") {
                    it.bindText(1,beforeBrowse.toString())
                    buildList { while(it.step()) add(it.getText(3)) }.joinToString(" ")
                }
                assertTrue(plans,plans.contains("index_library_browse_entry_browseId_unknownOrder_sortKey_gameId"))
                assertFalse(plans,plans.contains("TEMP B-TREE"))
            }
            fixture.store.assetTransaction {
                usePrepared("UPDATE library_game_state SET favorite=7 WHERE gameId=?") {
                    it.bindText(1,target.gameId.toString()); it.step()
                }
            }
            assertEquals(LibraryBrowseView.InvalidView,
                LibraryBrowseCatalog.forTesting(fixture.store,"en-US").firstPage())
        }
    }

    @Test fun filteredOfflineCardRetainsPlatformAndUnavailableCount() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            publishSource(f) {
                f.store.assetTransaction { execSQL("INSERT INTO platform VALUES ('psx',1)") }
                f.mapping(f.currentCandidates().single(),ManualMappingScope.ContentSet,"psx")
            }
            f.omittedDocumentIds=setOf("root-0-bin")
            publishSource(f); publishBrowse(f)
            val page=LibraryBrowseCatalog.forTesting(f.store,"en-US").firstPlatform("psx") as LibraryBrowseView.Page
            assertEquals(1L,page.summary.visibleCount)
            assertEquals(1L,page.summary.unavailableCount)
            assertEquals("psx",page.summary.platformId)
            assertEquals(1,page.games.size)
            assertEquals("game.m3u",page.games.single().title)
            assertTrue(page.games.single().unavailable)
            val visible=LibraryBrowseCatalog.forTesting(f.store,"en-US")
                .firstFiltered(LibraryBrowseScope.LIBRARY_VISIBLE,platformId="psx") as LibraryBrowseView.Page
            assertEquals(1L,visible.summary.visibleCount)
            assertEquals(1L,visible.summary.unavailableCount)
            assertEquals(page.games.single().gameId,visible.games.single().gameId)
        }
    }

    @Test fun filteredMissingRowAndCountCannotMasqueradeAsPublished() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            publishSource(f) {
                f.store.assetTransaction { execSQL("INSERT INTO platform VALUES ('psx',1)") }
                f.mapping(f.currentCandidates().single(),ManualMappingScope.ContentSet,"psx")
            }
            publishBrowse(f)
            f.store.assetTransaction { execSQL("DELETE FROM library_browse_entry WHERE platformId='psx'") }
            assertEquals(LibraryBrowseRead.InvalidView,
                LibraryBrowseReader.forStore(f.store,"en-US").beginPlatform("psx"))
        }
        withLibraryScanFixture { f ->
            f.roots(1)
            publishSource(f) {
                f.store.assetTransaction { execSQL("INSERT INTO platform VALUES ('psx',1)") }
                f.mapping(f.currentCandidates().single(),ManualMappingScope.ContentSet,"psx")
            }
            publishBrowse(f)
            f.store.assetTransaction { execSQL("DELETE FROM library_projection_count WHERE scopeKind='platform' AND scopeId='psx'") }
            assertEquals(LibraryBrowseRead.InvalidView,
                LibraryBrowseReader.forStore(f.store,"en-US").beginPlatform("psx"))
        }
    }

    @Test fun filteredPagesKeepOldHeadAndSingleUseCursor() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=1
            f.extraDescriptors=(0 until 50).associate { "Platform-%02d.m3u".format(it) to f.data }
            f.roots(1)
            publishSource(f) {
                f.store.assetTransaction { execSQL("INSERT INTO platform VALUES ('psx',1)") }
                f.currentCandidates().forEach { f.mapping(it,ManualMappingScope.ContentSet,"psx") }
            }
            publishBrowse(f)
            val reader=LibraryBrowseReader.forStore(f.store,"en-US")
            val first=reader.beginPlatform("psx") as LibraryBrowseRead.Page
            assertEquals(51L,first.snapshot.visibleCount)
            assertEquals(48,first.cards.size); assertNotNull(first.nextToken)
            assertEquals(LibraryBrowseRead.Changed,reader.next(UUID.randomUUID()))
            f.extraOrdinaryDocuments=2; publishSource(f); publishBrowse(f)
            val last=reader.next(requireNotNull(first.nextToken)) as LibraryBrowseRead.Page
            assertEquals(first.snapshot,last.snapshot)
            assertEquals(3,last.cards.size); assertTrue(last.updatePending)
            assertEquals(51,(first.cards+last.cards).map { it.gameId }.toSet().size)
            assertEquals(LibraryBrowseRead.Closed,reader.next(requireNotNull(first.nextToken)))
            val current=LibraryBrowseReader.forStore(f.store,"en-US").beginPlatform("psx") as LibraryBrowseRead.Page
            assertEquals(51L,current.snapshot.visibleCount)
            assertNotEquals(first.snapshot.browseId,current.snapshot.browseId)
        }
    }

    @Test fun exactPlatformScopeKeepsItsOwnCountsAndAlphabet() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName="F-game.m3u"; f.extraOrdinaryDocuments=50; f.roots(1)
            publishSource(f) {
                f.store.assetTransaction { execSQL("INSERT INTO platform VALUES ('psx',1)") }
                f.mapping(f.currentCandidates().single(),ManualMappingScope.ContentSet,"psx")
            }
            publishBrowse(f)
            val all=LibraryBrowseCatalog.forTesting(f.store,"en-US").firstPage() as LibraryBrowseView.Page
            assertEquals(51L,all.summary.visibleCount)
            val filtered=LibraryBrowseCatalog.forTesting(f.store,"en-US").firstPlatform("psx") as LibraryBrowseView.Page
            assertEquals("psx",filtered.summary.platformId)
            assertEquals(1L,filtered.summary.visibleCount)
            assertEquals(0L,filtered.summary.unclassifiedCount)
            assertEquals("F-game.m3u",filtered.games.single().title)
            assertEquals("psx",filtered.games.single().platformId)
            val letter=LibraryBrowseCatalog.forTesting(f.store,"en-US").firstAtPlatform("psx","F") as LibraryBrowseView.Page
            assertTrue(letter.letterFound); assertEquals(filtered.games,letter.games)
            val absent=LibraryBrowseCatalog.forTesting(f.store,"en-US").firstAtPlatform("psx","E") as LibraryBrowseView.Page
            assertFalse(absent.letterFound); assertTrue(absent.games.isEmpty())
            val zero=LibraryBrowseCatalog.forTesting(f.store,"en-US").firstPlatform("snes") as LibraryBrowseView.Page
            assertEquals(0L,zero.summary.visibleCount); assertTrue(zero.games.isEmpty())
            assertEquals("snes",zero.summary.platformId)
            f.store.assetTransaction {
                val browseId=requireNotNull(LibraryBrowseQueries.head(this)?.browseId)
                val plans=listOf(
                    "SELECT gameId FROM library_browse_entry INDEXED BY index_library_browse_entry_browseId_platformId_unknownOrder_sortKey_gameId_unavailable WHERE browseId=? AND platformId=? ORDER BY unknownOrder,sortKey,gameId LIMIT 49" to "index_library_browse_entry_browseId_platformId_unknownOrder_sortKey_gameId_unavailable",
                    "SELECT gameId FROM library_browse_entry INDEXED BY index_library_browse_entry_browseId_platformId_alphaGroup_unknownOrder_sortKey_gameId WHERE browseId=? AND platformId=? AND alphaGroup='F' ORDER BY unknownOrder,sortKey,gameId LIMIT 1" to "index_library_browse_entry_browseId_platformId_alphaGroup_unknownOrder_sortKey_gameId")
                for((sql,index) in plans) {
                    val plan=usePrepared("EXPLAIN QUERY PLAN $sql") { statement ->
                        statement.bindText(1,browseId); statement.bindText(2,"psx")
                        buildList { while(statement.step()) add(statement.getText(3)) }.joinToString(" ")
                    }
                    assertTrue(plan,plan.contains(index)); assertFalse(plan,plan.contains("TEMP B-TREE"))
                }
            }
        }
    }

    @Test fun publicCatalogExposesOnlyStablePresentationAndPinnedCounts() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); publishSource(f); publishBrowse(f)
            val catalog=LibraryBrowseCatalog.forTesting(f.store,"en-US")
            try {
                val page=catalog.firstPage() as LibraryBrowseView.Page
                assertEquals(1L,page.summary.visibleCount)
                assertEquals(1,page.games.size)
                assertEquals("game.m3u",page.games.single().title)
                assertEquals(LibraryTitleSource.SOURCE_LABEL,page.games.single().titleSource)
                assertNull(page.nextToken)
                assertFalse(page.summary.updatePending)
            } finally { catalog.close() }
        }
    }

    @Test fun noViewAndPublishedEmptyAreDifferent() = runBlocking {
        withLibraryScanFixture { f ->
            val absent=LibraryBrowseReader.forStore(f.store,"en-US").begin()
            assertEquals(LibraryBrowseRead.NoView,absent)
            f.includeDescriptor=false; f.roots(1); publishSource(f)
            publishBrowse(f)
            val page=LibraryBrowseReader.forStore(f.store,"en-US").begin() as LibraryBrowseRead.Page
            assertEquals(0L,page.snapshot.visibleCount); assertTrue(page.cards.isEmpty())
            assertNull(page.nextToken); assertFalse(page.updatePending)
        }
    }

    @Test fun fortyEightPlusLookaheadPagesAllStableIdsAndCounts() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=50; f.roots(1); publishSource(f); publishBrowse(f)
            val reader=LibraryBrowseReader.forStore(f.store,"en-US")
            val first=reader.begin() as LibraryBrowseRead.Page
            assertEquals(51L,first.snapshot.visibleCount)
            assertEquals(48,first.cards.size); assertNotNull(first.nextToken)
            assertEquals(LibraryBrowseRead.Changed,reader.next(UUID.randomUUID()))
            val last=reader.next(requireNotNull(first.nextToken)) as LibraryBrowseRead.Page
            assertEquals(3,last.cards.size); assertNull(last.nextToken)
            assertEquals(51,(first.cards+last.cards).map { it.gameId }.toSet().size)
            assertEquals(LibraryBrowseRead.Closed,reader.next(requireNotNull(first.nextToken)))
        }
    }

    @Test fun letterSeekFindsAnUnloadedTitleInWholeIndexedOrder() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName="F-game.m3u"; f.extraOrdinaryDocuments=50
            f.roots(1); publishSource(f); publishBrowse(f)
            val page=LibraryBrowseReader.forStore(f.store,"en-US").beginAt("F") as LibraryBrowseRead.Page
            assertTrue(page.letterFound); assertEquals(1,page.cards.size)
            assertEquals("F-game.m3u",page.cards.single().displayTitle)
            assertEquals("F",page.cards.single().alphaGroup)
            val absent=LibraryBrowseReader.forStore(f.store,"en-US").beginAt("Z") as LibraryBrowseRead.Page
            assertFalse(absent.letterFound); assertTrue(absent.cards.isEmpty())
            assertEquals(51L,absent.snapshot.visibleCount)
        }
    }

    @Test fun oldPinRemainsCoherentAfterNewSourceAndBrowsePublication() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=50; f.roots(1); publishSource(f); publishBrowse(f)
            val reader=LibraryBrowseReader.forStore(f.store,"en-US")
            val first=reader.begin() as LibraryBrowseRead.Page
            f.extraOrdinaryDocuments=52; publishSource(f); publishBrowse(f)
            val second=reader.next(requireNotNull(first.nextToken)) as LibraryBrowseRead.Page
            assertEquals(first.snapshot,second.snapshot)
            assertEquals(3,second.cards.size); assertTrue(second.updatePending)
            val current=LibraryBrowseReader.forStore(f.store,"en-US").begin() as LibraryBrowseRead.Page
            assertEquals(53L,current.snapshot.visibleCount)
            assertNotEquals(first.snapshot.browseId,current.snapshot.browseId)
        }
    }

    @Test fun staleLocaleAndSourceSignalWithoutRewritingOldRows() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); publishSource(f); publishBrowse(f)
            assertEquals(LibraryBrowseRead.LocaleChanged,LibraryBrowseReader.forStore(f.store,"ja-JP").begin())
            f.extraOrdinaryDocuments=1; publishSource(f)
            val old=LibraryBrowseReader.forStore(f.store,"en-US").begin() as LibraryBrowseRead.Page
            assertTrue(old.updatePending); assertEquals(1L,old.snapshot.visibleCount)
            assertEquals("game.m3u",old.cards.single().displayTitle)
        }
    }

    @Test fun malformedPublishedRowIsRefusedAndNoStagedCandidateLeaks() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); publishSource(f); publishBrowse(f)
            f.store.assetTransaction { execSQL("UPDATE library_browse_entry SET unknownOrder=1 WHERE titleOrigin='source-label'") }
            assertEquals(LibraryBrowseRead.InvalidView,LibraryBrowseReader.forStore(f.store,"en-US").begin())
        }
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=50; f.roots(1); publishSource(f)
            val stopped=LibraryBrowseProgress.forTesting(f.store,"en-US") { page ->
                if(page==1) throw CancellationException("fixture stop")
            }.publish()
            assertEquals(LibraryBrowseResult.Cancelled,stopped)
            assertEquals(LibraryBrowseRead.NoView,LibraryBrowseReader.forStore(f.store,"en-US").begin())
        }
    }

    @Test fun alteredSortKeyAndMissingCardCannotMasqueradeAsPublishedView() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); publishSource(f); publishBrowse(f)
            f.store.assetTransaction { execSQL("UPDATE library_browse_entry SET sortKey=X'0102' WHERE titleOrigin='source-label'") }
            assertEquals(LibraryBrowseRead.InvalidView,LibraryBrowseReader.forStore(f.store,"en-US").begin())
        }
        withLibraryScanFixture { f ->
            f.roots(1); publishSource(f); publishBrowse(f)
            f.store.assetTransaction { execSQL("DELETE FROM library_browse_entry") }
            assertEquals(LibraryBrowseRead.InvalidView,LibraryBrowseReader.forStore(f.store,"en-US").begin())
        }
    }

    @Test fun unknownTitlesSortLastAndRetainedOfflineCardKeepsItsLabel() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName=""; f.roots(1); publishSource(f); publishBrowse(f)
            val page=LibraryBrowseReader.forStore(f.store,"en-US").begin() as LibraryBrowseRead.Page
            assertEquals(2,page.cards.size)
            assertEquals("source-label",page.cards.first().titleOrigin)
            assertEquals("unknown",page.cards.last().titleOrigin)
            assertNull(page.cards.last().displayTitle)
        }
        withLibraryScanFixture { f ->
            f.roots(1); publishSource(f)
            f.omittedDocumentIds=setOf("root-0-bin"); publishSource(f); publishBrowse(f)
            val page=LibraryBrowseReader.forStore(f.store,"en-US").begin() as LibraryBrowseRead.Page
            assertEquals(1L,page.snapshot.unavailableCount)
            assertEquals(1,page.cards.size)
            assertTrue(page.cards.single().unavailable)
            assertEquals("game.m3u",page.cards.single().displayTitle)
        }
    }

    @Test fun titleAndAlphabetPlansUseTheDedicatedGenerationIndexes() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); publishSource(f); publishBrowse(f)
            f.store.assetTransaction {
                val browseId=requireNotNull(LibraryBrowseQueries.head(this)?.browseId)
                val title=usePrepared("EXPLAIN QUERY PLAN SELECT gameId FROM library_browse_entry INDEXED BY index_library_browse_entry_browseId_unknownOrder_sortKey_gameId WHERE browseId=? ORDER BY unknownOrder,sortKey,gameId LIMIT 49") {
                    it.bindText(1,browseId); val lines=mutableListOf<String>()
                    while(it.step()) lines+=it.getText(3)
                    lines.joinToString(" ")
                }
                assertTrue(title,title.contains("index_library_browse_entry_browseId_unknownOrder_sortKey_gameId"))
                assertFalse(title,title.contains("TEMP B-TREE"))
                val letter=usePrepared("EXPLAIN QUERY PLAN SELECT gameId FROM library_browse_entry INDEXED BY index_library_browse_entry_browseId_alphaGroup_unknownOrder_sortKey_gameId WHERE browseId=? AND alphaGroup=? ORDER BY unknownOrder,sortKey,gameId LIMIT 1") {
                    it.bindText(1,browseId); it.bindText(2,"G")
                    val lines=mutableListOf<String>()
                    while(it.step()) lines+=it.getText(3)
                    lines.joinToString(" ")
                }
                assertTrue(letter,letter.contains("index_library_browse_entry_browseId_alphaGroup_unknownOrder_sortKey_gameId"))
                assertFalse(letter,letter.contains("TEMP B-TREE"))
            }
        }
    }

    @Test fun allVisibleMatchesPagedVisibleAndEnforcesLimit() = runBlocking {
        withLibraryScanFixture { f ->
            // Before any browse publication exists, allVisible reports NoView.
            assertEquals(LibraryBrowseView.NoView, LibraryBrowseCatalog.forTesting(f.store, "en-US").allVisible(100))
            f.extraOrdinaryDocuments = 50
            f.roots(1)
            publishSource(f)
            publishBrowse(f)
            val source = LibraryBrowseCatalog.forTesting(f.store, "en-US").firstPage() as LibraryBrowseView.Page
            val hidden = source.games[0]
            val snapshot = f.store.snapshot()
            val write = f.store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch,
                UUID.randomUUID(), hidden.gameId, GameStateField.Hidden, hidden.identityLinkRevision, 0, true))
            assertTrue("$write", write is GameStateWrite.Durable)
            // Compare single-snapshot allVisible against paged firstScoped + next.
            val pagedCatalog = LibraryBrowseCatalog.forTesting(f.store, "en-US")
            val paged = mutableListOf<LibraryGamePreview>()
            var view = pagedCatalog.firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE)
            while (view is LibraryBrowseView.Page) {
                paged += view.games
                val token = view.nextToken ?: break
                view = pagedCatalog.next(token)
            }
            val single = LibraryBrowseCatalog.forTesting(f.store, "en-US").allVisible(100) as LibraryBrowseView.Page
            assertNull(single.nextToken)
            assertEquals(50L, single.summary.visibleCount)
            assertEquals(paged.map { it.gameId }.toSet(), single.games.map { it.gameId }.toSet())
            assertTrue(single.games.none { it.gameId == hidden.gameId })
            // Enforces limit bound cleanly without returning partial results.
            assertEquals(LibraryBrowseView.InvalidView,
                LibraryBrowseCatalog.forTesting(f.store, "en-US").allVisible(10))
            assertEquals(LibraryBrowseView.InvalidView,
                LibraryBrowseCatalog.forTesting(f.store, "en-US").allVisible(0))
        }
    }

    private suspend fun publishSource(f: LibraryScanFixture, beforePublication: suspend () -> Unit = {}) {
        val verifier=RootScopeProofVerifier { _,_ -> error("Single-root fixture has no peer") }
        assertEquals(LibraryScanStatus.PreparationFinished,
            f.controller(preparation={ beforePublication(); LibraryPreparationCoordinator.forStore(f.store,verifier) }).scanGames())
        val action=(ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
        val writer=LibraryProjectionProgress.forTesting(f.store,projectionVersion=2)
        try {
            var result=writer.begin(action.actionId)
            repeat(1000) {
                assertTrue("$result",result is LibraryProjectionResult.Found)
                val state=(result as LibraryProjectionResult.Found).state
                if(state.phase=="published") return
                result=writer.advance(UUID.fromString(state.buildId),state.buildRevision)
            }
            error("Source publication did not finish")
        } finally { writer.close() }
    }

    private suspend fun publishBrowse(f: LibraryScanFixture) {
        val result=LibraryBrowseProgress.forStore(f.store,"en-US").publish()
        assertTrue("$result",result is LibraryBrowseResult.Published)
    }
}
