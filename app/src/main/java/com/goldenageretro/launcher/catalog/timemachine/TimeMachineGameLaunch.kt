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
import com.goldenageretro.launcher.art.GameEdits
import com.goldenageretro.launcher.art.GameMedia
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.catalog.CatalogCache
import com.goldenageretro.launcher.catalog.CatalogRelease
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.SearchLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Direct-launch request from a Game Card's Antique Brass Pocket Watch into the Discover
 * Time Machine & Broadsheet Newspaper for that game's historical release era.
 */
internal data class TimeMachineLaunchRequest(
    val targetYear: Int,
    val targetMonth: Int?,
    val gameTitle: String,
    val platformId: String?,
    val openNewspaperImmediately: Boolean = true,
    val requestId: Long = System.nanoTime(),
    val targetDay: Int? = null,
    val spotlightFocus: PocketWatchGameFocus? = null,
    val musicFocus: com.goldenageretro.launcher.hop.MusicFocus? = null,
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

    if (platformId.isNullOrBlank() || platformId == "android") {
        return ResolvedHistoricalTarget(TemporalDate.today().year, null, hasExactMonth = false, isEraEstimate = true)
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

/** Look up Android editions locally by the selected package, never by a fuzzy app title or install time. */
internal fun androidReleaseDate(packageName: String, records: Sequence<String>): String? {
    val matches = records.filter { it.substringBefore('|') == packageName }.toList()
    val fields = matches.singleOrNull()?.split('|') ?: return null
    if (packageName.isBlank() || fields.size != 4 || !fields.drop(2).all { it.startsWith("https://") }) return null
    val date = fields[1]
    return date.takeIf {
        it.matches(Regex("[0-9]{4}-[0-9]{2}(-[0-9]{2})?")) &&
            parseHistoricalYear(it) != null && parseHistoricalMonth(it) != null &&
            (it.length == 7 || parseAtomicHistoricalDate(it) != null)
    }
}

private suspend fun localAndroidRelease(context: Context, game: LibraryGamePreview): String? {
    val locator = com.goldenageretro.launcher.apps.resolveAndroidGameLocator(context, game) ?: return null
    return try {
        context.assets.open("time-machine/android_releases.txt").bufferedReader().useLines {
            androidReleaseDate(locator.packageName, it)
        }
    } catch (_: java.io.IOException) {
        null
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
    val effectiveMediaRaw = mediaYearRaw?.takeIf { it.isNotBlank() }
    var indexedYear: Int? = null
    var indexedMonth: Int? = null
    var atomicDaySource: ParsedExactDate? = parseAtomicHistoricalDate(effectiveMediaRaw)
    var catalogYear: Int? = null

    val editedMedia = runCatching { GameEdits(app).media(gameId) }.getOrNull()
    val scrapedMedia = runCatching { ScrapedMedia(app).read(gameId) }.getOrNull()
    val launchSource = runCatching { GameLaunches.open(app).source(gameId) }.getOrNull() as? LaunchSource.Ready
    val androidCard = com.goldenageretro.persistence.providers.GameProviderKind.ANDROID in game.providerKinds &&
        (game.platformId.isNullOrBlank() || game.platformId == "android")
    val cardPlatform = if (androidCard) "android" else game.platformId
    val canonicalPlatform = cardPlatform?.let(SearchLibrary::canonicalSystem)
    val archiveStore = HistoricalArchiveStore(app)
    val archiveHit = canonicalPlatform?.let { plat ->
        runCatching { archiveStore.lookupGameRelease(platformId = plat, title = title) }.getOrNull()
    }

    val hasDirectYearAndMonth = parseHistoricalYear(effectiveMediaRaw) != null &&
        parseHistoricalMonth(effectiveMediaRaw) != null

    if (!hasDirectYearAndMonth) {
        val sqlRow = runCatching { TimeMachineSqlIndex(app).queryLocalDateByGameId(gameId) }.getOrNull()
        if (sqlRow != null) {
            indexedYear = sqlRow.releaseYear
            indexedMonth = sqlRow.releaseMonth
        }
        val mediaYear = parseHistoricalYear(effectiveMediaRaw)
        val mediaMonth = parseHistoricalMonth(effectiveMediaRaw)
        // Single-game gamelist.xml lookup when neither card metadata nor SQLite index has a month yet.
        if (mediaMonth == null && indexedMonth == null && launchSource != null) {
            val glRaw = runCatching {
                FrontEndMedia(app.contentResolver).findYear(launchSource.treeUri.toUri(), launchSource.documentId)
            }.getOrNull()
            val glYear = parseHistoricalYear(glRaw)
            val glMonth = parseHistoricalMonth(glRaw)
            val glExact = parseAtomicHistoricalDate(glRaw)
            val knownYear = mediaYear ?: indexedYear
            if (glYear != null) {
                if (knownYear == null) {
                    indexedYear = glYear
                    indexedMonth = glMonth
                    if (atomicDaySource == null) atomicDaySource = glExact
                } else if (glYear == knownYear && glMonth != null) {
                    if (indexedYear == null) indexedYear = knownYear
                    indexedMonth = glMonth
                    if (atomicDaySource == null) atomicDaySource = glExact
                }
            }
        }
        // Offline multi-source Historical Archive & cached Wikidata lookup when undated or missing month (P2-2).
        if (mediaMonth == null && indexedMonth == null && canonicalPlatform != null) {
            val cleanTitle = normalizedMatchTitle(title)
            if (archiveHit != null) {
                val archiveHasExactMonth =
                    archiveHit.datePrecision == HistoricalDatePrecision.EXACT_DAY ||
                        archiveHit.datePrecision == HistoricalDatePrecision.EXACT_MONTH
                val knownYear = mediaYear ?: indexedYear
                if (knownYear == null) {
                    indexedYear = archiveHit.year
                    indexedMonth = if (archiveHasExactMonth) archiveHit.month else null
                } else if (knownYear == archiveHit.year && archiveHasExactMonth) {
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

    if (androidCard && parseHistoricalYear(effectiveMediaRaw) == null && indexedYear == null) {
        val release = localAndroidRelease(app, game)
        indexedYear = parseHistoricalYear(release)
        indexedMonth = parseHistoricalMonth(release)
        atomicDaySource = parseAtomicHistoricalDate(release)
    }
    val resolved = resolveGameHistoricalTarget(
        gameTitle = title,
        platformId = cardPlatform,
        mediaYearRaw = effectiveMediaRaw,
        indexedYear = indexedYear,
        indexedMonth = indexedMonth,
        catalogYear = catalogYear,
    )
    val rawMonth = if (resolved.hasExactMonth) resolved.month?.coerceIn(1, 12) else null
    // Only retain a local exact day when its atomic (year, month) matches the resolved target (never cross-stitch).
    var candidateDay = atomicDaySource?.takeIf { it.year == resolved.year && it.month == rawMonth }?.day
    if (candidateDay == null &&
        rawMonth != null &&
        archiveHit != null &&
        archiveHit.datePrecision == HistoricalDatePrecision.EXACT_DAY &&
        archiveHit.year == resolved.year &&
        archiveHit.month == rawMonth &&
        archiveHit.day != null
    ) {
        candidateDay = archiveHit.day
    }
    val (targetYear, clampedMonth, verifiedDay) = clampDateToToday(
        year = resolved.year,
        month = rawMonth,
        day = candidateDay,
    )

    val folderMedia = if ((editedMedia?.image == null && scrapedMedia?.image == null) ||
        (editedMedia?.description == null && scrapedMedia?.description == null)
    ) {
        launchSource?.let { src ->
            runCatching { FrontEndMedia(app.contentResolver).find(src.treeUri.toUri(), src.documentId) }.getOrNull()
        }
    } else {
        null
    }
    val coverUri = pickSpotlightCoverUri(editedMedia, scrapedMedia, folderMedia)
    val evidence = archiveHit?.releaseId?.let { id ->
        runCatching { archiveStore.loadEvidence(id) }.getOrDefault(emptyList())
    }.orEmpty()
    val precision = when {
        verifiedDay != null -> HistoricalDatePrecision.EXACT_DAY
        clampedMonth != null -> HistoricalDatePrecision.EXACT_MONTH
        else -> HistoricalDatePrecision.YEAR_ONLY
    }
    val displayTitle = cleanNewspaperGameTitle(
        editedMedia?.title?.takeIf { it.isNotBlank() }
            ?: scrapedMedia?.title?.takeIf { it.isNotBlank() }
            ?: title,
    )
    val platformName = if (androidCard) "Android" else cardPlatform?.let(SearchLibrary::systemName) ?: "Classic System"
    val localDesc = editedMedia?.description?.takeIf { it.isNotBlank() }
        ?: scrapedMedia?.description?.takeIf { it.isNotBlank() }
        ?: folderMedia?.description?.takeIf { it.isNotBlank() }
    val publisher = editedMedia?.publisher?.takeIf { it.isNotBlank() }
        ?: scrapedMedia?.publisher?.takeIf { it.isNotBlank() }
        ?: folderMedia?.publisher?.takeIf { it.isNotBlank() }
    val genre = editedMedia?.genre?.takeIf { it.isNotBlank() }
        ?: scrapedMedia?.genre?.takeIf { it.isNotBlank() }
        ?: folderMedia?.genre?.takeIf { it.isNotBlank() }

    val focus = PocketWatchGameFocus(
        game = game,
        displayTitle = displayTitle,
        platformId = cardPlatform,
        platformName = platformName,
        releaseYear = targetYear,
        releaseMonth = clampedMonth,
        releaseDay = verifiedDay,
        datePrecision = precision,
        isEraEstimate = resolved.isEraEstimate,
        releaseDateDisplay = if (resolved.isEraEstimate && (androidCard || cardPlatform.isNullOrBlank())) {
            "Release date unknown · browsing $targetYear"
        } else formatSpotlightDateDisplay(targetYear, clampedMonth, verifiedDay, resolved.isEraEstimate),
        localDescription = localDesc,
        publisher = publisher,
        genre = genre,
        coverUriString = coverUri,
        archiveRecord = archiveHit,
        evidenceLinks = evidence,
    )

    TimeMachineLaunchRequest(
        targetYear = targetYear,
        targetMonth = clampedMonth,
        gameTitle = title,
        platformId = cardPlatform,
        openNewspaperImmediately = true,
        targetDay = verifiedDay,
        spotlightFocus = focus,
    )
}

private fun pickSpotlightCoverUri(
    edited: GameMedia?,
    scraped: GameMedia?,
    folder: GameMedia?,
): String? {
    val chosen = edited?.ownCover
        ?: edited?.image
        ?: scraped?.kinds?.get(MediaKind.BOX)
        ?: scraped?.image
        ?: folder?.kinds?.get(MediaKind.BOX)
        ?: folder?.image
    return chosen?.toString()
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
