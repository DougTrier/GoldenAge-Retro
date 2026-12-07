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
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.persistence.EffectiveGenreCoverage
import com.goldenageretro.persistence.GenreProvenance
import com.goldenageretro.persistence.GenreSearchCoverage
import com.goldenageretro.persistence.GenreWords
import com.goldenageretro.persistence.LibraryEffectiveGenreSearchInput
import com.goldenageretro.persistence.LibraryEffectiveVoiceInput
import com.goldenageretro.persistence.LibraryEffectiveVoiceRead
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibraryPlatformRefusal
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchInterpreter
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.persistence.SearchMatcher
import com.goldenageretro.persistence.SearchPage
import com.goldenageretro.persistence.SearchPool
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One production voice read (baseline 455) in the shapes the screen already uses: [games] for title checks and a
 * returned game's identity, [platforms] for the Platforms lookup, and the effective [input] matching needs. [games] is
 * Ready exactly when [input] is; a refusal keeps the legacy NoLibrary/Unavailable meaning and its platform refusal.
 */
internal class EffectiveVoiceData(val games: SearchLibraryRead, val platforms: LibraryPlatformRead,
    val input: LibraryEffectiveVoiceRead.Ready?)

/**
 * Global voice over effective genres (baseline 455): the user's choice (explicit empty included) or an enabled,
 * authorized source, read once by [LibraryEffectiveVoiceInput] and matched with the same [SearchInterpreter] and
 * [SearchMatcher] typed Library search uses. Missing-genre counts come from [EffectiveGenreCoverage] over exactly that
 * read, so unknown (None) and a known empty set stay distinct. Any projection that is not exactly that read refuses
 * as Unavailable rather than showing a list with an unavailable count. The legacy [voiceSearch] is unchanged and still
 * serves the injected wiring hook. No observer, timer, write, network or launch authority lives here.
 */
internal object EffectiveVoiceSearch {
    /** The effective input and its platform inventory; the caller charges and dispatches this read. */
    suspend fun read(context: Context, includeOffline: Boolean = false): EffectiveVoiceData = try {
        when (val read = LibraryEffectiveVoiceInput.read(context, includeOffline = includeOffline)) {
            is LibraryEffectiveVoiceRead.Ready -> {
                val titles = GameArt.shared(context).searchTitles(read.games.map { it.gameId })
                val shown = read.copy(games = read.games.map { game ->
                    game.copy(alternateTitles = listOfNotNull(titles[game.gameId]))
                })
                EffectiveVoiceData(SearchLibraryRead.Ready(shown.games), shown.platforms, shown)
            }
            is LibraryEffectiveVoiceRead.Refused -> EffectiveVoiceData(
                if (read.reason == LibraryPlatformRefusal.NO_VIEW) SearchLibraryRead.NoLibrary else SearchLibraryRead.Unavailable,
                LibraryPlatformRead.Refused(read.reason), null)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        EffectiveVoiceData(SearchLibraryRead.Unavailable,
            LibraryPlatformRead.Refused(LibraryPlatformRefusal.UNAVAILABLE), null)
    }

    /** True when [heard] asks for at least one genre, requiring offline ROM-hash verification (Baseline 455). */
    fun needsOfflineGenres(heard: String, input: LibraryEffectiveVoiceRead.Ready?): Boolean {
        if (input == null || !projected(input)) return false
        return SearchInterpreter.parse(heard, SearchPool(input.games)).genreIds.isNotEmpty()
    }

    /**
     * Pure: [heard] over exactly [input], with what that same read says about any genre asked for. No input, an
     * invalid projection or unavailable coverage is [VoiceOutcome.Unavailable], never a successful empty list.
     */
    fun search(heard: String, input: LibraryEffectiveVoiceRead.Ready?): VoiceOutcome {
        if (input == null || !projected(input)) return VoiceOutcome.Unavailable
        val pool = SearchPool(input.games)
        val query = SearchInterpreter.parse(heard, pool)
        val coverage = EffectiveGenreCoverage.of(query, input.games, input.resolutions)
        if (coverage == GenreSearchCoverage.Coverage.Unavailable) return VoiceOutcome.Unavailable
        val all = SearchMatcher.all(query, pool)
        val page = SearchPage(query, all.take(SearchMatcher.PAGE_SIZE), 0, all.size)
        return VoiceOutcome.Results(page, all, genres = coverage)
    }

    /**
     * True only while the effective authority [input] was read under is still current. A refused or unreadable
     * authority is false. Cancellation propagates; this is verification, not a whole-read fence.
     */
    suspend fun current(context: Context, input: LibraryEffectiveVoiceRead.Ready): Boolean = try {
        withContext(Dispatchers.IO) { LibraryEffectiveGenreSearchInput.authority(context) } == input.authority
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) { false }

    /**
     * Every game once, by canonical ID, each with exactly its resolution's matchable genres (None empty, Resolved its
     * own canonical set), and no resolution for any other game. Hidden marks and titles are not genre evidence.
     */
    internal fun projected(input: LibraryEffectiveVoiceRead.Ready): Boolean {
        if (input.resolutions.size != input.games.size) return false
        val seen = HashSet<UUID>()
        for (game in input.games) {
            val id = canonical(game.gameId) ?: return false
            if (!seen.add(id)) return false
            val expected = when (val resolution = input.resolutions[id]) {
                GenreProvenance.Resolution.None -> emptySet<String>()
                is GenreProvenance.Resolution.Resolved -> resolution.genreIds.takeIf { resolution.gameId == game.gameId }
                else -> null
            } ?: return false
            if (game.genreIds != expected || expected.any { it !in GenreWords.IDS }) return false
        }
        return seen == input.resolutions.keys
    }

    private fun canonical(value: String): UUID? = try {
        UUID.fromString(value).takeIf { it.toString() == value }
    } catch (_: IllegalArgumentException) { null }
}
