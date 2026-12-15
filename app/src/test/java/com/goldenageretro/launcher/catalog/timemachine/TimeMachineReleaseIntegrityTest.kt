/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import com.goldenageretro.launcher.catalog.CatalogRelease
import com.goldenageretro.launcher.catalog.LibraryMatcher
import com.goldenageretro.launcher.catalog.MatchState
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.persistence.ShelfChange
import com.goldenageretro.persistence.ShelfWrite
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeMachineReleaseIntegrityTest {
    private val game = LibraryGamePreview(
        UUID(1, 2), "nintendo-3ds", "NEWラブプラス+ (Japan).3ds", LibraryTitleSource.SOURCE_LABEL,
        unavailable = false, favorite = false, hidden = false, favoriteRevision = 0L, hiddenRevision = 0L,
        identityLinkRevision = 1L, editable = true,
    )

    @Test fun everyBundledGameCanRetrieveItsOwnArchiveKey() {
        val fixture = File(requireNotNull(System.getProperty("historical.titleFixture")))
        fixture.bufferedReader().use { reader ->
            val expected = reader.readLine().toInt()
            assertTrue("Empty historical game fixture", expected > 0)
            var count = 0
            reader.forEachLine { row ->
                val (title, key) = row.split('\t')
                val lookup = HistoricalTitleLookup(title)
                assertTrue("Missing archive index key for $title", key in lookup.indexKeys)
                assertTrue("Rejected own edition for $title", lookup.matches(title))
                count++
            }
            assertEquals("Incomplete historical game fixture", expected, count)
        }
    }

    @Test fun ownershipAndPocketWatchKeepDistinctEditionsEvenWithSharedArchiveKey() {
        val base = "NEWラブプラス"
        val plus = "$base+"
        val index = LocalOwnershipMatcher.groupByPlatformAndTitle(listOf(game))
        assertNull(index[game.platformId!! to normalizedMatchTitle(base)])
        assertEquals(listOf(game), index[game.platformId!! to normalizedMatchTitle(plus)])
        val lookup = HistoricalTitleLookup(game.title!!)
        assertTrue(HistoricalIntegrityRules.normalizeArchiveTitle(base) in lookup.indexKeys)
        assertFalse(lookup.matches(base))
        assertTrue(lookup.matches(plus))
        assertTrue(lookup.matches("$base＋"))
        assertNotEquals(normalizedMatchTitle("カート"), normalizedMatchTitle("ガート"))
        assertEquals(normalizedMatchTitle("ガート"), normalizedMatchTitle("ガート"))
        assertNotEquals(normalizedMatchTitle("Game"), normalizedMatchTitle("Game (Deluxe Edition)"))
        assertEquals(normalizedMatchTitle("Pokémon FireRed"), normalizedMatchTitle("Pokemon - FireRed (USA).gba"))
    }

    @Test fun classicDiscoverNeverOffersTheOtherEditionAsAFavoriteTarget() {
        val platform = "nintendo-3ds"
        val matcher = LibraryMatcher(listOf(game))
        val base = CatalogRelease("Q1", "NEWラブプラス", 2012, emptyList())
        val plus = base.copy(title = "NEWラブプラス+")
        assertNull(matcher.match(platform, base).second)
        assertEquals(MatchState.InLibrary to game, matcher.match(platform, plus))
        val duplicate = game.copy(gameId = UUID(1, 3))
        assertNull(LibraryMatcher(listOf(game, duplicate)).match(platform, plus).second)
    }

    @Test fun gameLabelsUseEnglishWithoutTurningTranslationsIntoOwnershipKeys() {
        assertEquals("The Legend of Zelda", historicalGameTitle("ゼルダの伝説", listOf("Zeruda No Densetsu")))
        assertEquals("New LovePlus", historicalGameTitle("NEWラブプラス"))
        assertEquals("New LovePlus+", historicalGameTitle("NEWラブプラス＋"))
        assertEquals("Mario Kart DS — Download Edition", historicalGameTitle("マリオカートDS ダウンロード版"))
        assertEquals("Custom Alias", historicalGameTitle("未知の作品", listOf("Custom Alias")))
        assertFalse(HistoricalTitleLookup("The Legend of Zelda").matches("ゼルダの伝説"))
    }

    @Test fun filenameMetadataDoesNotChangeTheJapaneseIndexKey() {
        val name = "ゼルダの伝説"
        val lookup = HistoricalTitleLookup("$name (Japan) (Rev 1).fds")
        assertTrue(HistoricalIntegrityRules.normalizeArchiveTitle(name) in lookup.indexKeys)
        assertTrue(lookup.matches(name))
        assertFalse(lookup.matches("セルタの伝説"))
    }

    @Test fun aSecondPressUsesTheFirstReceiptAndCannotOverwriteNewerPreviews() = runBlocking {
        val first = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val writes = mutableListOf<Pair<Long, Boolean>>()
        val state = TimeMachineFavorites({ emptySet() }, { null }, { preview, want ->
            writes.add(preview.favoriteRevision to want)
            first.complete(Unit)
            resume.await()
            ShelfChange(ShelfWrite.Saved, fieldRevision = preview.favoriteRevision + 1)
        }, { null })
        val one = launch { state.change(game) }
        first.await()
        assertEquals(false, state.current(game).favorite)
        val two = launch { state.change(game) }
        resume.complete(Unit)
        one.join()
        two.join()
        assertEquals(listOf(0L to true, 1L to false), writes)
        assertEquals(false, state.current(game).favorite)
        assertEquals(2L, state.current(game).favoriteRevision)
        assertEquals(0L, state.current(game.copy(identityLinkRevision = 2L)).favoriteRevision)
        assertEquals(true, state.current(game.copy(favorite = true, favoriteRevision = 3L)).favorite)
        assertNull(state.notice)
    }

    @Test fun conflictReloadsOnceAndRefusalDoesNotFlipEitherStar() = runBlocking {
        var writes = 0
        val fresh = game.copy(favorite = true, favoriteRevision = 5L)
        val state = TimeMachineFavorites({ setOf("Q1") }, { null }, { _, _ ->
            ShelfChange(if (++writes == 1) ShelfWrite.ChangedElsewhere else ShelfWrite.NotSaved)
        }, { fresh })
        state.load()
        state.toggle("Q1")
        assertEquals(setOf("Q1"), state.catalog)
        assertNotNull(state.notice)
        state.change(game)
        assertEquals(1, writes)
        assertEquals(fresh, state.current(game))
        state.change(game, addOnly = true)
        assertEquals(1, writes)
        state.change(game)
        assertEquals(2, writes)
        assertNotNull(state.notice)
        assertEquals(fresh, state.current(game))
    }

    @Test fun missingReceiptAndStorageFailureNeverAcknowledgeSuccess() = runBlocking {
        val state = TimeMachineFavorites({ null }, { throw java.io.IOException() },
            { _, _ -> ShelfChange(ShelfWrite.Saved) }, { null })
        state.load()
        state.toggle("Q1")
        assertTrue(state.catalog.isEmpty())
        assertNotNull(state.notice)
        state.change(game)
        assertEquals(game, state.current(game))
        assertNotNull(state.notice)
    }

    @Test fun failedSectionIsOptionalButNavigationCancelsPublication() = runBlocking {
        assertNull(newspaperSection<String> { throw java.io.IOException() })
        assertEquals("archive", newspaperSection { "archive" })
        val job = launch { newspaperSection<String> { throw CancellationException() } }
        job.join()
        assertTrue(job.isCancelled)
    }

    @Test fun restoredPageIsSilentThenRealTurnsFireOnce() {
        val latch = PageTurnSoundLatch(initialPage = 3)
        assertFalse(latch.onPagerSample(3, 0f, 3, false))
        assertTrue(latch.onPagerSample(3, -.5f, 3, true))
        assertFalse(latch.onPagerSample(2, .4f, 3, true))
        assertFalse(latch.onPagerSample(2, 0f, 2, false))
        assertTrue(latch.onPagerSample(4, 0f, 4, false))
        assertFalse(latch.onPagerSample(4, 0f, 4, false))
    }
}
