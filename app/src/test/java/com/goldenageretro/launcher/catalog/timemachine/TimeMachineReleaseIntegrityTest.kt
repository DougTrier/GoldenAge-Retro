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

    private fun resolveTitleFixture(): File {
        System.getProperty("historical.titleFixture")?.let { return File(it) }
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").exists() }
        return File(root, "app/build/verification/historical-game-titles.tsv")
    }

    @Test fun everyBundledGameCanRetrieveItsOwnArchiveKey() {
        val fixture = resolveTitleFixture()
        assertTrue("Missing historical title fixture at ${fixture.path}", fixture.isFile)
        fixture.bufferedReader().use { reader ->
            val expected = reader.readLine().toInt()
            assertTrue("Empty historical game fixture", expected > 0)
            var count = 0
            reader.forEachLine { row ->
                val (title, key) = row.split('\t')
                val lookup = HistoricalTitleLookup(title)
                assertTrue("Missing archive index key for $title", key in lookup.indexKeys)
                assertTrue("Rejected own edition for $title", lookup.matches(title))
                val regions = LocalOwnershipMatcher.extractExplicitRegionsExcludingCanonical(title, title)
                assertFalse("False OTHER_GEO on canonical archive title: $title", "OTHER_GEO" in regions)
                count++
            }
            assertEquals("Incomplete historical game fixture", expected, count)
        }
    }

    @Test fun standardRomTagsAndParenthesizedEditionsMatchAccurately() {
        assertEquals("chrono trigger", normalizedMatchTitle("Chrono Trigger (USA) [T+Eng1.01].sfc"))
        assertEquals("pokemon yellow", normalizedMatchTitle("Pokemon Yellow (USA, Europe) (CGB+SGB Enhanced).gbc"))
        assertEquals("super mario 64", normalizedMatchTitle("Super Mario 64 (USA) (REV01) (PRG1) (M5) (NTSC).z64"))
        assertEquals("sonic the hedgehog", normalizedMatchTitle("Sonic the Hedgehog (W) (Rev1) [c].md"))
        assertEquals("super mario bros", normalizedMatchTitle("Super Mario Bros. (1985)(Nintendo)(US)[!].nes"))
        assertEquals("final fantasy vii", normalizedMatchTitle("Final Fantasy VII (USA) (Disc 1 of 3).chd"))
        assertEquals("tetris", normalizedMatchTitle("Tetris (JUE) (Beta1) (Proto1) (PD).gb"))
        assertEquals("sonic", normalizedMatchTitle("Sonic (USA) (Beta 1991-05-15).md"))
        assertEquals("zelda", normalizedMatchTitle("Zelda (USA) (Proto 1996-05-01).n64"))
        assertEquals("game", normalizedMatchTitle("Game (198x) (Demo 1 - Kiosk).nes"))
        assertEquals("game revolution", normalizedMatchTitle("Game (Revolution)"))
        assertEquals("game demons", normalizedMatchTitle("Game (Demons)"))
        assertEquals(
            setOf("OTHER_GEO"),
            LocalOwnershipMatcher.extractExplicitRegions("Space Invaders (1994) (Atlantis).gb"),
        )
        val klaxLocal = game.copy(gameId = UUID(3, 1), platformId = "gameboy", title = "Klax (Mindscape)")
        assertEquals(
            klaxLocal.gameId,
            LocalOwnershipMatcher.resolveUnambiguousOwner(
                listOf(klaxLocal), "NA", setOf("NA"), canonicalTitle = "Klax (Mindscape)",
            )?.gameId,
        )
        assertEquals(setOf("WORLD"), LocalOwnershipMatcher.extractExplicitRegions("Sonic (W).md"))
        assertEquals(setOf("JP", "NA", "EU"), LocalOwnershipMatcher.extractExplicitRegions("Tetris (JUE).gb"))
        assertEquals(setOf("NA"), LocalOwnershipMatcher.extractExplicitRegions("Mario (1985)(Nintendo)(US)[!].nes"))
        assertEquals(emptySet<String>(), LocalOwnershipMatcher.extractExplicitRegions("Game (Deluxe Edition)"))
        assertEquals(emptySet<String>(), LocalOwnershipMatcher.extractExplicitRegions("Game (CGB+SGB Enhanced)"))
        assertEquals(
            emptySet<String>(),
            LocalOwnershipMatcher.extractExplicitRegions("Game (REV01) (PRG1) (M5) (NTSC)"),
        )
        assertEquals(emptySet<String>(), LocalOwnershipMatcher.extractExplicitRegions("Game (Disc 1 of 3) [T+Eng]"))
        assertEquals(
            setOf("OTHER_GEO"),
            LocalOwnershipMatcher.extractExplicitRegionsExcludingCanonical("Klax (Atlantis).gb", "Klax"),
        )
        assertEquals(
            emptySet<String>(),
            LocalOwnershipMatcher.extractExplicitRegionsExcludingCanonical("Klax (Mindscape)", "Klax (Mindscape)"),
        )
        val si = HistoricalTitleLookup("Space Invaders (1994) (USA).gb")
        assertTrue("space invaders 1994" in si.indexKeys)
        assertTrue(si.matches("Space Invaders (1994)"))
    }

    @Test fun classicDiscoverResolvesMultiDiscSetsWithoutAllowingAmbiguousDuplicates() {
        val disc1 = game.copy(
            gameId = UUID(2, 1), platformId = "playstation", title = "Final Fantasy VII (USA) (Disc 1).chd",
        )
        val disc2 = game.copy(
            gameId = UUID(2, 2), platformId = "playstation", title = "Final Fantasy VII (USA) (Disc 2).chd",
        )
        val disc3 = game.copy(
            gameId = UUID(2, 3), platformId = "playstation", title = "Final Fantasy VII (USA) (Disc 3).chd",
        )
        val ff7 = CatalogRelease("Q214232", "Final Fantasy VII", 1997, emptyList())
        assertEquals(
            MatchState.InLibrary to disc1,
            LibraryMatcher(listOf(disc3, disc1, disc2)).match("playstation", ff7),
        )
        val jpDisc2 = disc2.copy(title = "Final Fantasy VII (Japan) (Disc 2).chd")
        assertEquals(MatchState.Uncertain to null, LibraryMatcher(listOf(disc1, jpDisc2)).match("playstation", ff7))
        val d1a = game.copy(
            gameId = UUID(2, 4), platformId = "famicom-disk", title = "Metroid (Japan) (Disk 1) (Side A).fds",
        )
        val d1b = game.copy(
            gameId = UUID(2, 5), platformId = "famicom-disk", title = "Metroid (Japan) (Disk 1) (Side B).fds",
        )
        val metroid = CatalogRelease("Q999", "Metroid", 1986, emptyList())
        assertEquals(MatchState.InLibrary to d1a, LibraryMatcher(listOf(d1b, d1a)).match("famicom-disk", metroid))
    }

    @Test fun queuedDoubleTapDuringConflictReadIoDoesNotOverwriteConcurrentWriter() = runBlocking {
        val readStarted = CompletableDeferred<Unit>()
        val finishRead = CompletableDeferred<Unit>()
        val fresh = game.copy(favorite = true, favoriteRevision = 5L)
        var writes = 0
        val state = TimeMachineFavorites({ emptySet() }, { null }, { _, _ ->
            writes++
            ShelfChange(ShelfWrite.ChangedElsewhere)
        }, {
            readStarted.complete(Unit)
            finishRead.await()
            fresh
        })
        val epoch0 = state.conflictEpoch(game.gameId)
        val tap1 = launch { state.change(game, expectedConflictEpoch = epoch0) }
        readStarted.await()
        val tap2 = launch { state.change(game, expectedConflictEpoch = state.conflictEpoch(game.gameId)) }
        kotlinx.coroutines.yield()
        finishRead.complete(Unit)
        tap1.join()
        tap2.join()
        assertEquals("Tap arriving during readLibrary I/O must not overwrite", 1, writes)
        assertEquals(fresh, state.current(game))
        assertNotNull("Conflict notice must remain visible", state.notice)
        state.clearNotice()
        assertNull(state.notice)
    }

    @Test fun localCardMetaKeysStayInvariantAcrossFavoriteToggles() {
        val matchBefore = TemporalGameMatch(
            id = "a1", title = "Test", platformId = "nes", platformName = "NES", releaseYear = 1989,
            inLibrary = true, matchState = MatchState.InLibrary, qid = null, scores = emptyList(), localGame = game,
            yearOnlyPrecision = false,
        )
        val matchAfter = matchBefore.copy(localGame = game.copy(favorite = true, favoriteRevision = 1L))
        assertEquals(localCardMetaKeys(listOf(matchBefore)), localCardMetaKeys(listOf(matchAfter)))
    }

    @Test fun newspaperPaginationPreservesRestoredPageWhileLoadingAndSuppressesShrinkSound() {
        assertEquals(8, newspaperEffectivePageCount(itemCount = 0, isLoadingGames = true, savedPage = 7))
        assertEquals(4, newspaperEffectivePageCount(itemCount = 0, isLoadingGames = false, savedPage = 7))
        val latch = PageTurnSoundLatch(initialPage = 7)
        assertFalse(latch.onPagerSample(3, 0f, 3, false, pageCount = 4))
    }

    @Test fun wikipediaRequestsSerializeOneAtATime() = runBlocking {
        val active = java.util.concurrent.atomic.AtomicInteger(0)
        val peak = java.util.concurrent.atomic.AtomicInteger(0)
        val jobs = (1..4).map {
            launch(kotlinx.coroutines.Dispatchers.Default) {
                TimeMachineAlmanac.runSerializedWikipediaRequest(minGapMs = 0L) {
                    val now = active.incrementAndGet()
                    peak.accumulateAndGet(now, ::maxOf)
                    kotlinx.coroutines.delay(15L)
                    active.decrementAndGet()
                }
            }
        }
        jobs.forEach { it.join() }
        assertEquals(1, peak.get())
    }

    @Test fun externalReferenceUrlsAcceptSafeFragmentsRejectSpacesAndPinPort443() {
        assertTrue(TimeMachineAlmanac.isAllowedExternalReferenceUrl("https://en.wikipedia.org/wiki/1989#December"))
        assertFalse(TimeMachineAlmanac.isAllowedExternalReferenceUrl("https://en.wikipedia.org/wiki/1989#bad space"))
        assertFalse(TimeMachineAlmanac.isAllowedExternalReferenceUrl("https://en.wikipedia.org/wiki/1989 bad"))
        assertFalse(TimeMachineAlmanac.isAllowedExternalReferenceUrl("https://en.wikipedia.org:8443/wiki/1989"))
        assertNotNull(HistoricalIntegrityRules.sanitizeExternalHistoricalUrl("https://www.wikidata.org/wiki/Q123#P577"))
        assertNull(HistoricalIntegrityRules.sanitizeExternalHistoricalUrl("https://www.wikidata.org/wiki/Q1 <bad>"))
        assertNull(HistoricalIntegrityRules.sanitizeExternalHistoricalUrl("https://www.wikidata.org:8443/wiki/Q123"))
    }

    @Test fun historicalTitleFormattingUnicodeAndWikitextBounds() {
        assertEquals(
            "Minecraft New Nintendo 3DS Edition — Download Edition",
            historicalGameTitle("Minecraft New Nintendo 3DS Edition; ダウンロード版"),
        )
        assertEquals(
            "D+VINE[LUV] — Limited First Print Edition",
            cleanNewspaperGameTitle("D+VINE[LUV] — Limited First Print Edition"),
        )
        assertEquals("Chrono Trigger", cleanNewspaperGameTitle("Chrono Trigger (USA) [!] [T+Eng].sfc"))
        assertTrue(containsNonLatinCjk("ㄱ"))
        assertTrue(containsNonLatinCjk("ㄅ"))
        assertTrue(containsNonLatinCjk("々"))
        assertTrue(containsNonLatinCjk("〇"))
        assertTrue(containsNonLatinCjk("\uF900"))
        assertTrue(containsNonLatinCjk(String(Character.toChars(0x20000))))
        val huge = "x".repeat(600_000)
        assertTrue(TimeMachineAlmanac.parseBoxOfficeMoviesByMonth(huge).isEmpty())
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
