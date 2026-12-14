/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.core.net.toUri
import com.goldenageretro.launcher.art.FrontEndMedia
import com.goldenageretro.launcher.catalog.CatalogCache
import com.goldenageretro.launcher.catalog.CatalogRelease
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.SearchLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Direct-launch request from a Game Card's Antique Brass Pocket Watch into the Discover
 * Time Machine & Year in Review Broadsheet Newspaper for that game's historical release era.
 */
internal data class TimeMachineLaunchRequest(
    val targetYear: Int,
    val targetMonth: Int?,
    val gameTitle: String,
    val platformId: String?,
    val openNewspaperImmediately: Boolean = true,
    val requestId: Long = System.nanoTime(),
)

/** Pure resolved destination coordinates for a game's historical era lookup. */
internal data class ResolvedHistoricalTarget(
    val year: Int,
    val month: Int?,
    val hasExactMonth: Boolean,
    val isEraEstimate: Boolean = false,
)

/**
 * Shell-provided callback invoked when the user taps the Antique Brass Pocket Watch on any Game Card.
 * Parameters: `(game, mediaYearRawFromCard)`.
 */
internal val LocalOpenTimeMachineForGame =
    staticCompositionLocalOf<((LibraryGamePreview, String?) -> Unit)?> { null }

/**
 * Pure deterministic historical release date resolver for a Game Card:
 * 1. Scraped / edited card metadata year (+ month if ISO date)
 * 2. Local SQLite Time Machine release-date index (gamelist.xml / scraped / edited)
 * 3. Cached Wikidata catalog release year for the matching title
 * 4. Explicit `(YYYY)` tag inside the ROM filename / title
 * 5. Authentic platform hardware era fallback (e.g. NES -> Oct 1985, N64 -> Sep 1996, GameCube -> Nov 2001)
 */
internal fun resolveGameHistoricalTarget(
    gameTitle: String?,
    platformId: String?,
    mediaYearRaw: String?,
    indexedYear: Int?,
    indexedMonth: Int?,
    catalogYear: Int? = null,
): ResolvedHistoricalTarget {
    val maxYear = TemporalDate.today().year + 1
    val validIndexedYear = indexedYear?.takeIf { it in TemporalDate.EARLIEST_VIDEO_GAME_YEAR..maxYear }
    val validIndexedMonth = indexedMonth?.takeIf { it in 1..12 }

    val mediaYear = parseHistoricalYear(mediaYearRaw)
    val mediaMonth = parseHistoricalMonth(mediaYearRaw)
    if (mediaYear != null) {
        val month = mediaMonth ?: validIndexedMonth?.takeIf { validIndexedYear == mediaYear }
        return ResolvedHistoricalTarget(year = mediaYear, month = month, hasExactMonth = month != null)
    }

    if (validIndexedYear != null) {
        return ResolvedHistoricalTarget(
            year = validIndexedYear,
            month = validIndexedMonth,
            hasExactMonth = validIndexedMonth != null,
        )
    }

    val validCatalogYear = catalogYear?.takeIf { it in TemporalDate.EARLIEST_VIDEO_GAME_YEAR..maxYear }
    if (validCatalogYear != null) {
        return ResolvedHistoricalTarget(year = validCatalogYear, month = null, hasExactMonth = false)
    }

    val titleYear = extractYearFromTitle(gameTitle)
    if (titleYear != null) {
        return ResolvedHistoricalTarget(year = titleYear, month = null, hasExactMonth = false)
    }

    val (eraYear, eraMonth) = platformEraFallback(platformId)
    return ResolvedHistoricalTarget(year = eraYear, month = eraMonth, hasExactMonth = false, isEraEstimate = true)
}

/** Authentic hardware-launch era fallback `(year, month)` when a ROM has no scraped release date yet. */
internal fun platformEraFallback(platformId: String?): Pair<Int, Int> {
    val canonical = platformId?.let { runCatching { SearchLibrary.canonicalSystem(it) }.getOrDefault(it) }
        ?.lowercase().orEmpty()
    return when (canonical) {
        "atari-2600" -> 1977 to 9
        "intellivision" -> 1979 to 12
        "colecovision" -> 1982 to 8
        "atari-5200" -> 1982 to 11
        "sg-1000" -> 1983 to 7
        "arcade", "mame", "fbneo" -> 1984 to 6
        "nes", "famicom" -> 1985 to 10
        "famicom-disk" -> 1986 to 2
        "atari-7800" -> 1986 to 5
        "master-system" -> 1986 to 9
        "gameboy" -> 1989 to 7
        "mega-drive", "genesis", "pc-engine", "turbografx-16" -> 1989 to 8
        "atari-lynx" -> 1989 to 9
        "neo-geo" -> 1990 to 4
        "game-gear" -> 1991 to 4
        "super-nintendo", "snes" -> 1991 to 8
        "sega-cd" -> 1992 to 10
        "atari-jaguar" -> 1993 to 11
        "sega-32x" -> 1994 to 11
        "saturn" -> 1995 to 5
        "virtual-boy" -> 1995 to 8
        "playstation", "psx", "ps1" -> 1995 to 9
        "nintendo-64", "n64" -> 1996 to 9
        "gameboy-color", "gbc" -> 1998 to 11
        "neo-geo-pocket", "wonderswan" -> 1999 to 4
        "dreamcast" -> 1999 to 9
        "playstation-2", "ps2" -> 2000 to 10
        "gameboy-advance", "gba" -> 2001 to 6
        "gamecube", "gcn", "xbox" -> 2001 to 11
        "nintendo-ds", "nds" -> 2004 to 11
        "psp" -> 2005 to 3
        "xbox-360" -> 2005 to 11
        "wii", "playstation-3", "ps3" -> 2006 to 11
        "nintendo-3ds", "3ds" -> 2011 to 3
        "ps-vita", "vita" -> 2012 to 2
        "wii-u" -> 2012 to 11
        "switch" -> 2017 to 3
        "android" -> 2012 to 6
        else -> 1989 to 8
    }
}

/**
 * Off-main-thread date resolver invoked when tapping the Antique Brass Pocket Watch on a Game Card.
 * Performs fast (< 5 ms) local lookups (card media -> SQLite index -> GameEdits -> gamelist.xml ->
 * offline cached Wikidata catalog -> filename year -> platform era fallback) with zero network blocking.
 */
internal suspend fun resolveGameHistoricalTargetAsync(
    context: Context,
    game: LibraryGamePreview,
    mediaYearRaw: String?,
): TimeMachineLaunchRequest = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    val gameId = game.gameId.toString()
    val title = game.title?.takeIf { it.isNotBlank() } ?: "Retro Game"
    var effectiveMediaRaw = mediaYearRaw?.takeIf { it.isNotBlank() }
    var indexedYear: Int? = null
    var indexedMonth: Int? = null
    var catalogYear: Int? = null

    val hasDirectYearAndMonth = parseHistoricalYear(effectiveMediaRaw) != null &&
        parseHistoricalMonth(effectiveMediaRaw) != null

    if (!hasDirectYearAndMonth) {
        val sqlRow = runCatching { TimeMachineSqlIndex(app).queryLocalDateByGameId(gameId) }.getOrNull()
        if (sqlRow != null) {
            indexedYear = sqlRow.releaseYear
            indexedMonth = sqlRow.releaseMonth
        }
        // Single-game gamelist.xml lookup when neither card metadata nor SQLite index has a month yet
        if (parseHistoricalMonth(effectiveMediaRaw) == null && indexedMonth == null) {
            val src = runCatching { GameLaunches.open(app).source(gameId) }.getOrNull() as? LaunchSource.Ready
            if (src != null) {
                val glRaw = runCatching {
                    FrontEndMedia(app.contentResolver).findYear(src.treeUri.toUri(), src.documentId)
                }.getOrNull()
                val glYear = parseHistoricalYear(glRaw)
                val glMonth = parseHistoricalMonth(glRaw)
                if (glYear != null) {
                    if (indexedYear == null) {
                        indexedYear = glYear
                        indexedMonth = glMonth
                    } else if (glYear == indexedYear && glMonth != null) {
                        // Adopt gamelist month only when release year matches indexed year.
                        indexedMonth = glMonth
                    }
                }
            }
        }
        // Offline multi-source Historical Archive & cached Wikidata lookup when undated or missing month (P2-2)
        val mediaYear = parseHistoricalYear(effectiveMediaRaw)
        val mediaMonth = parseHistoricalMonth(effectiveMediaRaw)
        if (mediaMonth == null && indexedMonth == null) {
            val canonicalPlatform = game.platformId?.let(SearchLibrary::canonicalSystem)
            if (canonicalPlatform != null) {
                // Strip ROM extensions & parenthetical region/rev tags before matching archive normalized_title,
                // while preserving explicit territory tags for territory-first lookup (ASTRA-RELEASE-010).
                val cleanTitle = normalizedMatchTitle(title)
                val preferredRegions = LocalOwnershipMatcher.extractExplicitRegions(title)
                val archivePlain = HistoricalIntegrityRules.normalizeArchiveTitle(cleanTitle)
                val archiveHit = runCatching {
                    HistoricalArchiveStore(app).lookupGameRelease(
                        platformId = canonicalPlatform,
                        normalizedTitle = archivePlain,
                        preferredRegions = preferredRegions,
                    )
                }.getOrNull()
                if (archiveHit != null) {
                    val archiveHasExactMonth =
                        archiveHit.datePrecision == HistoricalDatePrecision.EXACT_DAY ||
                            archiveHit.datePrecision == HistoricalDatePrecision.EXACT_MONTH
                    val knownYear = mediaYear ?: indexedYear
                    if (knownYear == null) {
                        indexedYear = archiveHit.year
                        indexedMonth = if (archiveHasExactMonth) archiveHit.month else null
                    } else if (knownYear == archiveHit.year && archiveHasExactMonth) {
                        // Adopt archive month ONLY when archive year matches known year (INV-927).
                        if (indexedYear == null) indexedYear = knownYear
                        indexedMonth = archiveHit.month
                    }
                }
                if (mediaYear == null && indexedYear == null && cleanTitle.length >= 2) {
                    val cached = runCatching { CatalogCache(app).read(canonicalPlatform) }.getOrNull()
                    catalogYear = cached?.releases?.let { resolveUnambiguousCatalogYear(it, cleanTitle) }
                }
            }
        }
    }

    val resolved = resolveGameHistoricalTarget(
        gameTitle = title,
        platformId = game.platformId,
        mediaYearRaw = effectiveMediaRaw,
        indexedYear = indexedYear,
        indexedMonth = indexedMonth,
        catalogYear = catalogYear,
    )
    val clampedMonth = if (resolved.hasExactMonth) resolved.month?.coerceIn(1, 12) else null
    val maxYear = maxOf(TemporalDate.EARLIEST_VIDEO_GAME_YEAR, TemporalDate.today().year)
    TimeMachineLaunchRequest(
        targetYear = resolved.year.coerceIn(TemporalDate.EARLIEST_VIDEO_GAME_YEAR, maxYear),
        targetMonth = clampedMonth,
        gameTitle = title,
        platformId = game.platformId,
        openNewspaperImmediately = true,
    )
}

/**
 * Deterministic, ambiguity-safe Pocket Watch catalog fallback resolver (UNI-081):
 * returns the release year only when matching catalog entries agree unambiguously on one year
 * (breaking identical-year ties deterministically by QID), and returns `null` when duplicates
 * disagree on the release year rather than silently selecting whichever came first.
 */
internal fun resolveUnambiguousCatalogYear(
    releases: List<CatalogRelease>,
    cleanTitle: String,
): Int? {
    val candidates = releases
        .filter { it.year != null && normalizedMatchTitle(it.title) == cleanTitle }
        .sortedWith(compareBy<CatalogRelease>({ it.year }, { it.qid }))
    val distinctYears = candidates.mapNotNull { it.year }.distinct()
    return if (distinctYears.size == 1) distinctYears.single() else null
}
