/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.art.FreeArtOutcome
import com.goldenageretro.launcher.art.KeyedArt
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.keys.RaGameOutcome
import com.goldenageretro.launcher.scrape.ScrapeLookup
import com.goldenageretro.launcher.scrape.ScrapeOutcome
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.persistence.LibraryBackgroundBusyException
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM unit tests for [GameDetailsViewModel] state transitions, media stepping, and async coordination. */
class GameDetailsViewModelTest {
    @Test fun bindGameResetsTransientModalsOnlyWhenGameChanges() {
        val vm = GameDetailsViewModel.factory().create(GameDetailsViewModel::class.java)
        vm.bindGame("game-1")
        vm.setReportOpen(true)
        vm.setPicturesOpen(true)
        vm.setSettingsOpen(true)
        vm.setWebsiteRefused(true)
        vm.bumpPictureRevision()

        // Rebinding the same game keeps current UI state intact.
        vm.bindGame("game-1")
        assertTrue(vm.state.value.reportOpen)
        assertTrue(vm.state.value.picturesOpen)
        assertTrue(vm.state.value.settingsOpen)
        assertTrue(vm.state.value.websiteRefused)
        assertEquals(1, vm.state.value.pictureRevision)

        // Switching to another game resets every transient modal and counter cleanly.
        vm.bindGame("game-2")
        assertEquals("game-2", vm.state.value.gameId)
        assertFalse(vm.state.value.reportOpen)
        assertFalse(vm.state.value.picturesOpen)
        assertFalse(vm.state.value.settingsOpen)
        assertFalse(vm.state.value.websiteRefused)
        assertEquals(0, vm.state.value.pictureRevision)
        assertNull(vm.state.value.pendingMore)

        vm.resetForExit()
        assertEquals("", vm.state.value.gameId)
    }

    @Test fun chooseMoreActionClosesSettingsAndClearPendingMoreResetsIt() {
        val vm = GameDetailsViewModel()
        val action = GridAction("Edit", "✎") {}
        vm.setSettingsOpen(true)
        vm.chooseMoreAction(action)
        assertFalse(vm.state.value.settingsOpen)
        assertEquals(action, vm.state.value.pendingMore)

        vm.clearPendingMore()
        assertNull(vm.state.value.pendingMore)
    }

    @Test fun selectAndStepFullScreenKindHandlesManualAndWrapAround() {
        val vm = GameDetailsViewModel()
        val tabs = listOf(MediaKind.BOX, MediaKind.SCREENSHOT, MediaKind.MANUAL)

        val manual = vm.selectFullScreenKind(tabs, MediaKind.MANUAL)
        assertEquals(2, manual.tabIndex)
        assertEquals(0, manual.readingPage)
        assertNull(manual.expandedKind)

        val box = vm.selectFullScreenKind(tabs, MediaKind.BOX)
        assertEquals(0, box.tabIndex)
        assertNull(box.readingPage)
        assertEquals(MediaKind.BOX, box.expandedKind)

        // Step backward from index 0 wraps to last tab (MANUAL).
        val prev = checkNotNull(vm.stepFullScreenKind(tabs, MediaKind.BOX, -1))
        assertEquals(2, prev.tabIndex)
        assertEquals(0, prev.readingPage)
        assertNull(prev.expandedKind)

        // Step forward from MANUAL wraps to index 0 (BOX).
        val next = checkNotNull(vm.stepFullScreenKind(tabs, MediaKind.MANUAL, 1))
        assertEquals(0, next.tabIndex)
        assertNull(next.readingPage)
        assertEquals(MediaKind.BOX, next.expandedKind)

        // Single-tab list cannot step.
        assertNull(vm.stepFullScreenKind(listOf(MediaKind.BOX), MediaKind.BOX, 1))
    }

    @Test fun websiteRefusedAndPictureRevisionMutateCleanly() {
        val vm = GameDetailsViewModel()
        vm.setWebsiteRefused(true)
        assertTrue(vm.state.value.websiteRefused)
        vm.clearWebsiteRefused()
        assertFalse(vm.state.value.websiteRefused)

        vm.bumpPictureRevision()
        vm.bumpPictureRevision()
        assertEquals(2, vm.state.value.pictureRevision)
    }

    @Test fun runAchievementsLookupHandlesSuccessFailureAndStaleGame() = runBlocking {
        val vm = GameDetailsViewModel()
        val achievements = GameAchievementsState()
        vm.runAchievementsLookup(this, achievements, isCurrentGame = { true }) {
            RaGameOutcome.Progress(achieved = 7, total = 20)
        }
        // Let launched coroutine finish on runBlocking's event loop.
        kotlinx.coroutines.yield()
        assertFalse(achievements.asking)
        assertEquals(RaGameOutcome.Progress(7, 20), achievements.outcome)

        // Ordinary exceptions map to Unavailable rather than crashing.
        vm.runAchievementsLookup(this, achievements, isCurrentGame = { true }) {
            throw IllegalStateException("offline")
        }
        kotlinx.coroutines.yield()
        assertFalse(achievements.asking)
        assertEquals(RaGameOutcome.Unavailable, achievements.outcome)

        // Stale game result is discarded when isCurrentGame() is false.
        val staleState = GameAchievementsState()
        vm.runAchievementsLookup(this, staleState, isCurrentGame = { false }) {
            RaGameOutcome.Progress(1, 2)
        }
        kotlinx.coroutines.yield()
        assertNull(staleState.outcome)
    }

    @Test fun runScrapeLookupHandlesFoundBusyAndCancellationCleanup() = runBlocking {
        val vm = GameDetailsViewModel()
        val input = GameViewInput()
        val scrapes = GameScrapeState()
        val foundGame = ScrapedGame(
            id = "42",
            title = "Metroid",
            description = null,
            year = "1986",
            publisher = "Nintendo",
            media = emptyMap(),
        )

        // Found path publishes offer and clears input.scrape.
        vm.runScrapeLookup(
            scope = this, input = input, scrapes = scrapes,
            isCurrentGame = { true }, isInputFree = { true },
        ) { onProgress ->
            onProgress(1024L * 1024L, 2L * 1024L * 1024L)
            ScrapeLookup.Found(foundGame)
        }
        kotlinx.coroutines.yield()
        assertNull(input.scrape)
        assertNull(scrapes.working)
        assertEquals(foundGame, scrapes.offer?.game)

        // LibraryBackgroundBusyException maps cleanly to BackgroundBusy outcome.
        val busyScrapes = GameScrapeState()
        vm.runScrapeLookup(
            scope = this, input = input, scrapes = busyScrapes,
            isCurrentGame = { true }, isInputFree = { true },
        ) {
            throw LibraryBackgroundBusyException()
        }
        kotlinx.coroutines.yield()
        assertNull(input.scrape)
        assertNull(busyScrapes.working)
        assertEquals(ScrapeOutcome.BackgroundBusy, busyScrapes.outcome)

        // Cancellation cleans up input.scrape and scrapes.working in finally.
        val gate = CompletableDeferred<Unit>()
        val cancelScrapes = GameScrapeState()
        val childScope = kotlinx.coroutines.CoroutineScope(coroutineContext + kotlinx.coroutines.Job())
        vm.runScrapeLookup(
            scope = childScope, input = input, scrapes = cancelScrapes,
            isCurrentGame = { true }, isInputFree = { true },
        ) {
            gate.complete(Unit)
            throw CancellationException("cancelled")
        }
        gate.await()
        kotlinx.coroutines.yield()
        childScope.cancel()
        assertNull(input.scrape)
        assertNull(cancelScrapes.working)
        assertNotNull(vm.state.value)
    }

    @Test fun repositoryBackedActionsDelegateWithoutAndroidContext() = runBlocking {
        var freeCalls = 0
        var keyedCalls = 0
        var raCalls = 0
        var artNotified = mutableListOf<String>()
        val fakeRepo = object : GameDetailsRepository {
            override suspend fun fetchFreeArt(gameId: String, platformId: String?, title: String?): FreeArtOutcome {
                freeCalls++
                return FreeArtOutcome.Saved(kept = 1)
            }
            override suspend fun fetchKeyedArt(
                gameId: String, platformId: String?, title: String?, source: KeyedArt,
            ): FreeArtOutcome {
                keyedCalls++
                return FreeArtOutcome.Unavailable
            }
            override suspend fun lookupAchievements(
                gameId: String, platformId: String?, title: String,
            ): RaGameOutcome {
                raCalls++
                return RaGameOutcome.NotFound
            }
            override suspend fun hasScreenScraperAccount(): Boolean = false
            override fun notifyArtChanged(gameId: String) { artNotified += gameId }
        }
        val vm = GameDetailsViewModel.factory(fakeRepo).create(GameDetailsViewModel::class.java)
        val preview = LibraryGamePreview(
            gameId = UUID.randomUUID(),
            platformId = "snes",
            title = "Chrono Trigger",
            titleSource = LibraryTitleSource.SOURCE_LABEL,
            unavailable = false,
            favorite = false,
            hidden = false,
            favoriteRevision = 0L,
            hiddenRevision = 0L,
            identityLinkRevision = 0L,
            editable = true,
        )
        val achievements = GameAchievementsState()
        vm.startAchievementsLookup(
            scope = this, gameId = preview.gameId.toString(), game = preview,
            achievements = achievements, isCurrentGame = { true },
        )
        kotlinx.coroutines.yield()
        assertEquals(1, raCalls)
        assertEquals(RaGameOutcome.NotFound, achievements.outcome)
        assertEquals(0, freeCalls)
        assertEquals(0, keyedCalls)
        assertTrue(artNotified.isEmpty())
    }
}
