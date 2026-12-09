/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.goldenageretro.launcher.art.ArtFetches
import com.goldenageretro.launcher.art.FreeArtOutcome
import com.goldenageretro.launcher.art.FreeBoxArt
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.KeyedArt
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.art.fetch
import com.goldenageretro.launcher.keys.RaGameLookup
import com.goldenageretro.launcher.keys.RaGameOutcome
import com.goldenageretro.launcher.scrape.OneGameScrape
import com.goldenageretro.launcher.scrape.ScrapeChoice
import com.goldenageretro.launcher.scrape.ScrapeLookup
import com.goldenageretro.launcher.scrape.ScrapeOutcome
import com.goldenageretro.launcher.scrape.ScraperLogin
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.persistence.LibraryBackgroundBusyException
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.security.CredentialResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Immutable UI modal & transient state owned by [GameDetailsViewModel]. */
internal data class GameDetailsUiState(
    val gameId: String = "",
    val reportOpen: Boolean = false,
    val picturesOpen: Boolean = false,
    val settingsOpen: Boolean = false,
    val websiteRefused: Boolean = false,
    val pictureRevision: Int = 0,
    val pendingMore: GridAction? = null,
)

/** Pure full-screen tab selection result computed by [GameDetailsViewModel]. */
internal data class FullScreenMediaSelection(
    val tabIndex: Int?,
    val readingPage: Int?,
    val expandedKind: MediaKind?,
)

/**
 * State holder and async coordinator for [GameDetailsContent].
 *
 * Isolates immutable UI modal/revision state, pure full-screen tab stepping, and background art / achievements /
 * ScreenScraper orchestration from the Compose view tree so screen logic can be unit-tested on the JVM without Compose.
 */
internal class GameDetailsViewModel : ViewModel() {
    private val mutable = MutableStateFlow(GameDetailsUiState())
    val state: StateFlow<GameDetailsUiState> = mutable.asStateFlow()

    fun bindGame(gameId: String) {
        if (mutable.value.gameId == gameId) return
        mutable.value = GameDetailsUiState(gameId = gameId)
    }

    fun resetForExit() {
        mutable.value = GameDetailsUiState()
    }

    fun clearWebsiteRefused() {
        mutable.update { if (it.websiteRefused) it.copy(websiteRefused = false) else it }
    }

    fun setWebsiteRefused(refused: Boolean) {
        mutable.update { it.copy(websiteRefused = refused) }
    }

    fun setReportOpen(open: Boolean) {
        mutable.update { it.copy(reportOpen = open) }
    }

    fun setPicturesOpen(open: Boolean) {
        mutable.update { it.copy(picturesOpen = open) }
    }

    fun setSettingsOpen(open: Boolean) {
        mutable.update { it.copy(settingsOpen = open) }
    }

    fun chooseMoreAction(action: GridAction) {
        mutable.update { it.copy(settingsOpen = false, pendingMore = action) }
    }

    fun clearPendingMore() {
        mutable.update { it.copy(pendingMore = null) }
    }

    fun bumpPictureRevision() {
        mutable.update { it.copy(pictureRevision = it.pictureRevision + 1) }
    }

    fun selectFullScreenKind(tabs: List<MediaKind>, nextKind: MediaKind): FullScreenMediaSelection {
        val nextIndex = tabs.indexOf(nextKind).takeIf { it >= 0 }
        return if (nextKind == MediaKind.MANUAL) {
            FullScreenMediaSelection(tabIndex = nextIndex, readingPage = 0, expandedKind = null)
        } else {
            FullScreenMediaSelection(tabIndex = nextIndex, readingPage = null, expandedKind = nextKind)
        }
    }

    fun stepFullScreenKind(tabs: List<MediaKind>, currentKind: MediaKind, delta: Int): FullScreenMediaSelection? {
        if (tabs.size <= 1) return null
        val cur = tabs.indexOf(currentKind).takeIf { it >= 0 } ?: 0
        val next = (cur + delta + tabs.size) % tabs.size
        return selectFullScreenKind(tabs, tabs[next])
    }

    fun startFreeArt(
        appContext: Context,
        gameId: String,
        game: LibraryGamePreview,
        artAsks: GameArtFetchState,
    ) {
        artAsks.freeStarted()
        val platform = game.platformId
        val title = game.title
        ArtFetches.start("free:$gameId") {
            val outcome = try {
                FreeBoxArt.fetch(appContext, gameId, platform, title, AppProviderPauses.client(appContext))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                FreeArtOutcome.Unavailable
            }
            if (outcome is FreeArtOutcome.Saved && outcome.kept > 0) {
                GameArt.shared(appContext).changed(gameId)
            }
            outcome
        }
    }

    fun startKeyedArt(
        appContext: Context,
        gameId: String,
        game: LibraryGamePreview,
        source: KeyedArt,
        artAsks: GameArtFetchState,
    ) {
        artAsks.keyedStarted(source)
        val platform = game.platformId
        val title = game.title
        ArtFetches.start("keyed:$gameId") {
            val outcome = try {
                val login = source.login(appContext)
                val observed = (login.observe() as? CredentialResult.Success)?.value
                if (observed?.signedIn != true) FreeArtOutcome.Unavailable
                else (login.use(observed) { saved ->
                    withContext(Dispatchers.IO) {
                        source.fetch(
                            appContext, gameId, title, platform,
                            AppProviderPauses.client(appContext), saved.user, saved.key,
                        )
                    }
                } as? CredentialResult.Success)?.value ?: FreeArtOutcome.Unavailable
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                FreeArtOutcome.Unavailable
            }
            if (outcome is FreeArtOutcome.Saved && outcome.kept > 0) {
                GameArt.shared(appContext).changed(gameId)
            }
            outcome
        }
    }

    fun startAchievementsLookup(
        scope: CoroutineScope,
        appContext: Context,
        gameId: String,
        game: LibraryGamePreview,
        achievements: GameAchievementsState,
        isCurrentGame: () -> Boolean,
    ) {
        runAchievementsLookup(scope, achievements, isCurrentGame) {
            RaGameLookup.progress(appContext, gameId, game.platformId, game.title.orEmpty())
        }
    }

    fun runAchievementsLookup(
        scope: CoroutineScope,
        achievements: GameAchievementsState,
        isCurrentGame: () -> Boolean,
        lookup: suspend () -> RaGameOutcome,
    ) {
        achievements.started()
        scope.launch {
            val outcome = try {
                lookup()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                RaGameOutcome.Unavailable
            }
            if (isCurrentGame()) achievements.finished(outcome)
        }
    }

    fun startScrapeLookup(
        scope: CoroutineScope,
        gameId: String,
        game: LibraryGamePreview,
        scraper: OneGameScrape,
        input: GameViewInput,
        scrapes: GameScrapeState,
        isCurrentGame: () -> Boolean,
        isInputFree: () -> Boolean,
    ) {
        runScrapeLookup(scope, input, scrapes, isCurrentGame, isInputFree) { onProgress ->
            withContext(Dispatchers.IO) {
                LibraryBackgroundWork.run { scraper.lookup(game, onProgress) }
            }
        }
    }

    fun runScrapeLookup(
        scope: CoroutineScope,
        input: GameViewInput,
        scrapes: GameScrapeState,
        isCurrentGame: () -> Boolean,
        isInputFree: () -> Boolean,
        lookup: suspend (onProgress: (Long, Long) -> Unit) -> ScrapeLookup,
    ) {
        val op = Any()
        input.scrape = op
        scrapes.lookupStarted()
        scope.launch {
            try {
                val found = try {
                    lookup { read, of ->
                        if (input.scrape === op && isCurrentGame() && of >= SHOW_READING_BYTES) {
                            scrapes.reading((read * 100 / of).toInt())
                        }
                    }
                } catch (_: LibraryBackgroundBusyException) {
                    ScrapeLookup.Stopped(ScrapeOutcome.BackgroundBusy)
                }
                if (input.scrape !== op || !isCurrentGame()) return@launch
                input.scrape = null
                when (found) {
                    is ScrapeLookup.Found -> if (scrapes.found(found, isInputFree())) input.arm = null
                    is ScrapeLookup.Stopped -> scrapes.stopped(found.outcome)
                }
                scrapes.idle()
            } finally {
                if (input.scrape === op && isCurrentGame()) {
                    input.scrape = null
                    scrapes.idle()
                }
            }
        }
    }

    fun startScrapeFetch(
        appContext: Context,
        gameId: String,
        found: ScrapeLookup.Found,
        choice: ScrapeChoice.Choice,
        worker: OneGameScrape,
        input: GameViewInput,
        scrapes: GameScrapeState,
    ) {
        input.scrape = Any()
        scrapes.fetchStarted()
        ArtFetches.start("scrape:$gameId") {
            val outcome = try {
                LibraryBackgroundWork.run {
                    if (ScraperLogin(appContext).artworkAccount() != null) {
                        worker.fetch(gameId, found, choice.kinds, choice.details)
                    } else {
                        ScrapeOutcome.Failed(ScraperResult.CredentialsUnavailable)
                    }
                }
            } catch (_: LibraryBackgroundBusyException) {
                ScrapeOutcome.BackgroundBusy
            }
            if (outcome !is ScrapeOutcome.BackgroundBusy) {
                GameArt.shared(appContext).changed(gameId)
            }
            outcome
        }
    }

    companion object {
        val factory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                requireNotNull(modelClass.cast(GameDetailsViewModel())) {
                    "Unsupported ViewModel class: ${modelClass.name}"
                }
        }
    }
}
