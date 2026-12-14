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
import androidx.core.net.toUri
import com.goldenageretro.launcher.AppProviderPauses
import com.goldenageretro.launcher.art.FrontEndMedia
import com.goldenageretro.launcher.art.GameEdits
import com.goldenageretro.launcher.catalog.CatalogCache
import com.goldenageretro.launcher.catalog.LibraryMatcher
import com.goldenageretro.launcher.catalog.MatchState
import com.goldenageretro.launcher.catalog.WikidataCatalog
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.SearchLibrary
import java.io.File
import java.text.Normalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import com.goldenageretro.launcher.scrape.ScreenScraperJson

/** One historical discovery match returned for an arrived Time Machine destination. */
internal data class TemporalGameMatch(
    val id: String,
    val title: String,
    val platformId: String,
    val platformName: String,
    val releaseYear: Int,
    val inLibrary: Boolean,
    val matchState: MatchState,
    val qid: String?,
    val scores: List<Pair<String, String>>,
    val localGame: LibraryGamePreview?,
    val yearOnlyPrecision: Boolean,
    val archiveReleaseId: Long? = null,
    val archiveEntityId: Long? = null,
    val releaseMonth: Int? = null,
    val releaseDay: Int? = null,
    val region: String? = null,
    val datePrecision: HistoricalDatePrecision? = null,
    val verificationStatus: HistoricalVerificationStatus? = null,
    val evidenceTier: HistoricalEvidenceTier? = null,
    val conflictStatus: HistoricalConflictStatus? = null,
    val primaryProviderId: String? = null,
    val primaryProviderName: String? = null,
    val primaryRecordId: String? = null,
    val primaryRecordUrl: String? = null,
    val lineageCount: Int = 1,
    val publisher: String? = null,
    val originalPrice: String? = null,
    val providerAttribution: String? = null,
)

/** Authoritative query result scoped strictly to one [journeyId]. */
internal data class TemporalQueryResult(
    val journeyId: Long,
    val destination: TemporalDate,
    val precision: TemporalPrecision,
    val platformFilter: String?,
    val items: List<TemporalGameMatch>,
    val cachedPlatformsRead: Int,
    val localGamesScanned: Int = 0,
    val loading: Boolean = false,
    val error: String? = null,
    val onlineMonthlyStatus: OnlineFetchStatus = OnlineFetchStatus.NOT_REQUESTED,
)

/** Explicit status for online historical lookups so failure, offline, and true emptiness never collapse. */
internal enum class OnlineFetchStatus {
    NOT_REQUESTED,
    OFFLINE_DISABLED,
    LOADED,
    EMPTY_VERIFIED,
    FAILED,
}

private val FOUR_DIGIT_YEAR = Regex("""\b(19[5-9]\d|20\d\d|21\d\d)\b""")
private val PAREN_YEAR = Regex("""[({\[]\s*(19[5-9]\d|20\d\d|21\d\d)\s*[)}\]]""")
private val ISO_YEAR_MONTH = Regex("""^(19[5-9]\d|20\d\d|21\d\d)[-/]?([01]\d)""")
private val ROM_EXTENSION_RE = Regex(
    """\.(?:nes|fds|sfc|smc|n64|z64|v64|gb|gbc|gba|nds|3ds|cia|nsp|xci|rvz|gcm|iso|wbfs|chd|cso|pbp|bin|cue|img|mdf|md|gen|smd|sms|gg|sg|pce|col|a26|a52|a78|lnx|j64|z80|tap|tzx|dsk|adf|zip|7z|rar|ps3folder)$""",
    RegexOption.IGNORE_CASE,
)
private val DIACRITICS_RE = Regex("""\p{InCombiningDiacriticalMarks}+""")

/** Normalizes ROM filenames (stripping `.gba`/`.rvz`/`.chd`/`.nes` + accents) and catalog titles for exact matching. */
internal fun normalizedMatchTitle(raw: String): String {
    val noExt = raw.trim().replace(ROM_EXTENSION_RE, "")
    val ascii = Normalizer.normalize(noExt, Normalizer.Form.NFD).replace(DIACRITICS_RE, "")
    return LibraryMatcher.plain(ascii)
}

private fun maxPlausibleYear(): Int = TemporalDate.today().year + 2

/** Extracts a valid historical release year from `"1989"`, `"1989-12-15"`, or `"19891215T000000"`. */
internal fun parseHistoricalYear(raw: String?): Int? {
    val maxY = maxPlausibleYear()
    val s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val leading = s.take(4).toIntOrNull()
    if (leading != null && leading in 1958..maxY) return leading
    val found = FOUR_DIGIT_YEAR.find(s)?.groupValues?.getOrNull(1)?.toIntOrNull()
    return found?.takeIf { it in 1958..maxY }
}

private val ES_YEAR_ONLY_PLACEHOLDER = Regex("""^(19[5-9]\d|20\d\d|21\d\d)0101T000000$""")

/** Extracts an optional release month (`1..12`) from ISO/gamelist dates like `"1989-12-15"` or `"19891215T000000"`. */
internal fun parseHistoricalMonth(raw: String?): Int? {
    val s = raw?.trim()?.takeIf { it.length >= 6 } ?: return null
    // EmulationStation / scraper year-only placeholders encode unknown month/day as YYYY0101T000000.
    if (ES_YEAR_ONLY_PLACEHOLDER.matches(s)) return null
    val m = ISO_YEAR_MONTH.find(s)?.groupValues?.getOrNull(2)?.toIntOrNull() ?: return null
    return m.takeIf { it in 1..12 }
}

/** Extracts an explicit `(1989)` year tag from a ROM filename/title when present. */
internal fun extractYearFromTitle(raw: String?): Int? {
    val maxY = maxPlausibleYear()
    val s = raw?.takeIf { it.isNotBlank() } ?: return null
    val found = PAREN_YEAR.find(s)?.groupValues?.getOrNull(1)?.toIntOrNull()
    return found?.takeIf { it in 1958..maxY }
}

/**
 * Returns real Wikidata-supported platform IDs that were historically active around [year],
 * ordered by relevance so one-tap catalog fetches match the era the user traveled to.
 */
internal fun eraPlatformsForYear(year: Int): List<String> = when {
    year <= 1982 -> listOf("atari-2600", "sg-1000", "nes")
    year <= 1985 -> listOf("nes", "atari-2600", "sg-1000", "master-system", "atari-7800")
    year <= 1988 -> listOf("nes", "master-system", "famicom-disk", "pc-engine", "atari-7800")
    year <= 1990 -> listOf("nes", "gameboy", "mega-drive", "master-system", "pc-engine", "atari-lynx")
    year <= 1993 -> listOf("super-nintendo", "mega-drive", "gameboy", "nes", "game-gear", "sega-cd", "pc-engine")
    year <= 1995 -> listOf("super-nintendo", "mega-drive", "playstation", "saturn", "gameboy", "game-gear", "sega-32x", "atari-jaguar", "virtual-boy")
    year <= 1998 -> listOf("playstation", "nintendo-64", "saturn", "super-nintendo", "gameboy", "gameboy-color")
    year <= 2000 -> listOf("playstation", "nintendo-64", "dreamcast", "gameboy-color", "playstation-2", "neo-geo-pocket", "wonderswan")
    year <= 2004 -> listOf("playstation-2", "gamecube", "gameboy-advance", "dreamcast", "nintendo-ds", "psp")
    year <= 2009 -> listOf("nintendo-ds", "wii", "psp", "playstation-2", "gameboy-advance", "gamecube")
    year <= 2016 -> listOf("nintendo-3ds", "ps-vita", "wii", "nintendo-ds", "psp")
    else -> listOf("switch", "nintendo-3ds", "ps-vita")
}.filter { it in WikidataCatalog.PLATFORMS }

/**
 * Pure date-range matcher honoring historical release-date precision:
 * never fabricates missing months/days; distinguishes decade vs year queries cleanly.
 */
internal fun releaseYearMatchesDestination(
    releaseYear: Int?,
    destination: TemporalDate,
    precision: TemporalPrecision,
): Boolean {
    val y = releaseYear ?: return false
    return when (precision) {
        TemporalPrecision.DECADE -> (y / 10) == (destination.year / 10)
        TemporalPrecision.YEAR, TemporalPrecision.MONTH, TemporalPrecision.DAY -> y == destination.year
    }
}

/**
 * Reuses GoldenAge Retro's existing offline-first [CatalogCache], [LibraryMatcher], [FrontEndMedia],
 * [GameEdits], scraped details, and on-demand [WikidataCatalog] (INV-28: never contacts Wikidata
 * without explicit user action).
 */
internal object TimeMachineCatalogQuery {

    suspend fun queryOffline(
        context: Context,
        journeyId: Long,
        destination: TemporalDate,
        precision: TemporalPrecision,
        platformFilter: String?,
        onlineMonthlyAllowed: Boolean = false,
        cacheLimitMb: Int = 100,
    ): TemporalQueryResult = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val cache = CatalogCache(app)
        val canonicalFilter = platformFilter?.let(SearchLibrary::canonicalSystem)
        val platformsToRead = if (canonicalFilter != null) listOf(canonicalFilter) else WikidataCatalog.PLATFORMS.keys.toList()
        val matches = LinkedHashMap<String, TemporalGameMatch>()
        var cachedCount = 0

        // 1. Load local library snapshot ONCE (reused for catalog matching + SQLite index; fail-safe on concurrent scan)
        val localGamesRead = runCatching {
            LibraryShelf.every(app, LibraryBrowseScope.SOURCE_ALL, null)
        }
        val localGames = localGamesRead.getOrDefault(emptyList())
        val localById = HashMap<String, LibraryGamePreview>(localGames.size)
        val localByPlatformAndTitle = HashMap<Pair<String, String>, LibraryGamePreview>(localGames.size)
        for (g in localGames) {
            localById[g.gameId.toString()] = g
            if (g.unavailable) continue
            val t = g.title?.takeIf { it.isNotBlank() } ?: continue
            val p = g.platformId?.let(SearchLibrary::canonicalSystem) ?: continue
            val plain = normalizedMatchTitle(t)
            if (plain.length >= 2) {
                localByPlatformAndTitle.putIfAbsent(p to plain, g)
            }
        }

        // 2. Query bundled offline multi-source Historical Archive (GPS, MADB, GameDB, Wikidata; INV-923..938)
        val queryMonth = if (precision == TemporalPrecision.MONTH || precision == TemporalPrecision.DAY) {
            destination.month
        } else null
        val archivePlatformTitles = HashSet<String>()
        val boundLocalGameIds = HashSet<java.util.UUID>()
        mergeOfflineHistoricalArchive(
            app = app,
            destination = destination,
            queryMonth = queryMonth,
            precision = precision,
            platformFilter = canonicalFilter,
            localByPlatformAndTitle = localByPlatformAndTitle,
            matches = matches,
            archivePlatformTitles = archivePlatformTitles,
            boundLocalGameIds = boundLocalGameIds,
        )

        // 2b. Read cached user-fetched Wikidata discovery catalogs offline (zero network traffic per INV-28)
        cachedCount = mergeCachedWikidata(
            cache = cache,
            platformsToRead = platformsToRead,
            destination = destination,
            precision = precision,
            localByPlatformAndTitle = localByPlatformAndTitle,
            matches = matches,
            skipPlatformTitles = archivePlatformTitles,
        )

        // 3. Check content-sensitive stamp BEFORE reading scraped details.json files or rebuilding SQLite index
        val sqlIndex = TimeMachineSqlIndex(app)
        val scrapedSig = computeScrapedDirSignature(app)
        val librarySig = computeLibrarySignature(localGames)
        val stamp = "v4:$librarySig:$scrapedSig"
        var freshBuilt: List<IndexedLocalGameDate>? = null
        val existingStamp = sqlIndex.readStamp()
        val nowMs = System.currentTimeMillis()
        val shouldAttemptRebuild = localGamesRead.isSuccess &&
            existingStamp != stamp &&
            (existingStamp == null || (nowMs - lastIncompleteRebuildMs) >= INCOMPLETE_REBUILD_COOLDOWN_MS)
        if (shouldAttemptRebuild) {
            freshBuilt = rebuildLocalDateIndex(app, sqlIndex, localGames, stamp, nowMs)
        }

        val indexedMatches = sqlIndex.queryLocalDates(
            year = destination.year,
            month = queryMonth,
            decadeOnly = precision == TemporalPrecision.DECADE,
            platformFilter = canonicalFilter,
        ).ifEmpty {
            freshBuilt?.filter { row ->
                releaseYearMatchesDestination(row.releaseYear, destination, precision) &&
                    (queryMonth == null || row.releaseMonth == null || row.releaseMonth == queryMonth) &&
                    (canonicalFilter == null || row.platformId == canonicalFilter)
            }.orEmpty()
        }
        for (row in indexedMatches) {
            // Never show removed, renamed, or unavailable library entries as IN LIBRARY.
            val liveLocal = localById[row.gameId]?.takeIf { !it.unavailable } ?: continue
            val liveTitle = liveLocal.title?.takeIf { it.isNotBlank() } ?: row.title
            val livePlatform = liveLocal.platformId?.let(SearchLibrary::canonicalSystem) ?: row.platformId
            if (canonicalFilter != null && livePlatform != canonicalFilter) continue
            val key = "$livePlatform::${normalizedMatchTitle(liveTitle)}"
            val alreadyRepresented = key in matches || matches.values.any { it.localGame?.gameId == liveLocal.gameId }
            if (!alreadyRepresented) {
                val exactMonth = row.releaseMonth != null && row.releaseMonth == destination.month
                val isMonthScoped = precision == TemporalPrecision.MONTH || precision == TemporalPrecision.DAY
                matches[key] = TemporalGameMatch(
                    id = "local:${row.gameId}",
                    title = liveTitle,
                    platformId = livePlatform,
                    platformName = SearchLibrary.systemName(livePlatform),
                    releaseYear = row.releaseYear,
                    inLibrary = true,
                    matchState = MatchState.InLibrary,
                    qid = null,
                    scores = emptyList(),
                    localGame = liveLocal,
                    yearOnlyPrecision = isMonthScoped && !exactMonth,
                )
            }
        }

        // 4. Merge exact month-by-month verified game releases from Wikipedia ONLY for Month/Day precision.
        var onlineStatus = OnlineFetchStatus.NOT_REQUESTED
        if (precision == TemporalPrecision.MONTH || precision == TemporalPrecision.DAY) {
            onlineStatus = mergeMonthlyWikipediaReleases(
                app = app,
                destination = destination,
                platformFilter = canonicalFilter,
                onlineAllowed = onlineMonthlyAllowed,
                cacheLimitMb = cacheLimitMb,
                localByPlatformAndTitle = localByPlatformAndTitle,
                matches = matches,
                skipPlatformTitles = archivePlatformTitles,
            )
        }

        val sorted = matches.values.sortedWith(
            compareByDescending<TemporalGameMatch> { it.inLibrary }
                .thenBy { it.yearOnlyPrecision }
                .thenBy { it.releaseYear }
                .thenBy { it.title.lowercase() },
        )
        TemporalQueryResult(
            journeyId = journeyId,
            destination = destination,
            precision = precision,
            platformFilter = platformFilter,
            items = sorted,
            cachedPlatformsRead = cachedCount,
            localGamesScanned = localGames.size,
            loading = false,
            error = if (localGamesRead.isFailure) {
                "Could not read local library right now; showing cached catalogs only."
            } else null,
            onlineMonthlyStatus = onlineStatus,
        )
    }

    private suspend fun mergeOfflineHistoricalArchive(
        app: Context,
        destination: TemporalDate,
        queryMonth: Int?,
        precision: TemporalPrecision,
        platformFilter: String?,
        localByPlatformAndTitle: Map<Pair<String, String>, LibraryGamePreview>,
        matches: MutableMap<String, TemporalGameMatch>,
        archivePlatformTitles: MutableSet<String>,
        boundLocalGameIds: MutableSet<java.util.UUID>,
    ) {
        currentCoroutineContext().ensureActive()
        val records = runCatching {
            HistoricalArchiveStore(app).queryGames(
                year = destination.year,
                month = queryMonth,
                decadeOnly = precision == TemporalPrecision.DECADE,
                platformFilter = platformFilter,
                limit = 220,
            )
        }.getOrDefault(emptyList())
        val isMonthScoped = precision == TemporalPrecision.MONTH || precision == TemporalPrecision.DAY
        for (rec in records) {
            val plat = rec.platformId ?: continue
            val plainTitle = normalizedMatchTitle(rec.title)
            if (plainTitle.length < 2) continue
            val platTitleKey = "$plat::$plainTitle"
            archivePlatformTitles += platTitleKey
            // Strictly same-platform binding (INV-926), attaching localGame to at most one primary row per gameId.
            val candidateLocal = localByPlatformAndTitle[plat to plainTitle]
            val resolvedLocal = candidateLocal?.takeIf { boundLocalGameIds.add(it.gameId) }
            val state = if (resolvedLocal != null) MatchState.InLibrary else MatchState.NotInLibrary
            val exactMonthMatch = rec.month != null && queryMonth != null && rec.month == queryMonth
            val key = "$platTitleKey::${rec.region}"
            val qid = if (rec.primaryProviderId == "wikidata") rec.primaryRecordId.substringBefore('#') else null
            matches.putIfAbsent(
                key,
                TemporalGameMatch(
                    id = "archive:${rec.releaseId}",
                    title = rec.title,
                    platformId = plat,
                    platformName = SearchLibrary.systemName(plat),
                    releaseYear = rec.year,
                    inLibrary = resolvedLocal != null,
                    matchState = state,
                    qid = qid,
                    scores = emptyList(),
                    localGame = resolvedLocal,
                    yearOnlyPrecision = isMonthScoped && !exactMonthMatch,
                    archiveReleaseId = rec.releaseId,
                    archiveEntityId = rec.entityId,
                    releaseMonth = rec.month,
                    releaseDay = rec.day,
                    region = rec.region,
                    datePrecision = rec.datePrecision,
                    verificationStatus = rec.verificationStatus,
                    evidenceTier = rec.evidenceTier,
                    conflictStatus = rec.conflictStatus,
                    primaryProviderId = rec.primaryProviderId,
                    primaryProviderName = rec.primaryProviderName,
                    primaryRecordId = rec.primaryRecordId,
                    primaryRecordUrl = rec.primaryRecordUrl,
                    lineageCount = rec.lineageCount,
                    publisher = rec.publisher,
                    originalPrice = rec.originalPrice,
                    providerAttribution = rec.attribution,
                ),
            )
        }
    }

    private suspend fun mergeCachedWikidata(
        cache: CatalogCache,
        platformsToRead: List<String>,
        destination: TemporalDate,
        precision: TemporalPrecision,
        localByPlatformAndTitle: Map<Pair<String, String>, LibraryGamePreview>,
        matches: MutableMap<String, TemporalGameMatch>,
        skipPlatformTitles: Set<String> = emptySet(),
    ): Int {
        var cachedCount = 0
        for (platformId in platformsToRead) {
            currentCoroutineContext().ensureActive()
            val cached = runCatching { cache.read(platformId) }.getOrNull() ?: continue
            cachedCount++
            val pName = SearchLibrary.systemName(platformId)
            for (release in cached.releases) {
                if (!releaseYearMatchesDestination(release.year, destination, precision)) continue
                val year = release.year ?: continue
                val plainTitle = normalizedMatchTitle(release.title)
                val key = "$platformId::$plainTitle"
                if (key in skipPlatformTitles) continue
                // Strictly same-platform binding: never bind another platform's ROM.
                val resolvedLocal = localByPlatformAndTitle[platformId to plainTitle]
                val state = if (resolvedLocal != null) MatchState.InLibrary else MatchState.NotInLibrary
                matches[key] = TemporalGameMatch(
                    id = "wikidata:$platformId:${release.qid}:$plainTitle",
                    title = release.title,
                    platformId = platformId,
                    platformName = pName,
                    releaseYear = year,
                    inLibrary = resolvedLocal != null,
                    matchState = state,
                    qid = release.qid,
                    scores = release.scores,
                    localGame = resolvedLocal,
                    yearOnlyPrecision = precision == TemporalPrecision.MONTH || precision == TemporalPrecision.DAY,
                )
            }
        }
        return cachedCount
    }

    private suspend fun rebuildLocalDateIndex(
        app: Context,
        sqlIndex: TimeMachineSqlIndex,
        localGames: List<LibraryGamePreview>,
        stamp: String,
        nowMs: Long,
    ): List<IndexedLocalGameDate> {
        val scrapedDates = readAllScrapedDates(app)
        val searchSources = runCatching { GameLaunches.open(app).searchSources() }.getOrNull()
        val bulkSources = searchSources?.ready.orEmpty()
        val frontEndMedia = FrontEndMedia(app.contentResolver)
        val built = ArrayList<IndexedLocalGameDate>(localGames.size.coerceAtMost(8192))
        for (game in localGames) {
            currentCoroutineContext().ensureActive()
            if (game.unavailable) continue
            val plat = game.platformId?.let(SearchLibrary::canonicalSystem) ?: continue
            val gameTitle = game.title?.takeIf { it.isNotBlank() } ?: continue
            val idStr = game.gameId.toString()
            var year: Int? = null
            var month: Int? = null
            var source = "scraped"
            val sc = scrapedDates[idStr]
            if (sc != null) {
                year = sc.first
                month = sc.second
            }
            if (year == null || month == null) {
                val src = bulkSources[idStr]
                if (src != null) {
                    val glRaw = runCatching {
                        frontEndMedia.findYear(src.treeUri.toUri(), src.documentId)
                    }.getOrNull()
                    val glYear = parseHistoricalYear(glRaw)
                    val glMonth = parseHistoricalMonth(glRaw)
                    if (year == null && glYear != null) {
                        year = glYear
                        month = glMonth
                        source = "gamelist"
                    } else if (year != null && month == null && glYear == year && glMonth != null) {
                        month = glMonth
                    }
                }
            }
            if (year == null) {
                year = extractYearFromTitle(gameTitle)
                if (year != null) source = "filename"
            }
            if (year != null) {
                built.add(IndexedLocalGameDate(idStr, plat, gameTitle, year, month, source))
            }
        }
        val completeSnapshot = searchSources != null && searchSources.unreadyIds.isEmpty()
        if (completeSnapshot) {
            sqlIndex.replaceLocalDates(stamp, built)
            lastIncompleteRebuildMs = 0L
        } else {
            lastIncompleteRebuildMs = nowMs
        }
        return built
    }

    @Volatile private var lastIncompleteRebuildMs: Long = 0L
    private const val INCOMPLETE_REBUILD_COOLDOWN_MS = 30_000L

    private suspend fun mergeMonthlyWikipediaReleases(
        app: Context,
        destination: TemporalDate,
        platformFilter: String?,
        onlineAllowed: Boolean,
        cacheLimitMb: Int,
        localByPlatformAndTitle: Map<Pair<String, String>, LibraryGamePreview>,
        matches: MutableMap<String, TemporalGameMatch>,
        skipPlatformTitles: Set<String> = emptySet(),
    ): OnlineFetchStatus {
        val result = TimeMachineAlmanac.loadMonthlyGameReleasesDetailed(
            context = app,
            year = destination.year,
            month = destination.month,
            onlineAllowed = onlineAllowed,
            cacheLimitMb = cacheLimitMb,
        )
        for (rel in result.releases) {
            val chosenPlats = if (platformFilter != null) {
                rel.platformIds.filter { it == platformFilter }
            } else {
                rel.platformIds
            }
            if (chosenPlats.isEmpty()) continue
            val plainTitle = normalizedMatchTitle(rel.title)
            // Strictly same-platform binding — never attach a ROM from an unrelated console.
            val exactInstalled = chosenPlats.firstNotNullOfOrNull { p -> localByPlatformAndTitle[p to plainTitle] }
            val primaryPlat = exactInstalled?.platformId?.let(SearchLibrary::canonicalSystem)
                ?: chosenPlats.first()
            val key = "$primaryPlat::$plainTitle"
            if (key in skipPlatformTitles) continue
            if (key !in matches || (exactInstalled != null && matches[key]?.localGame == null)) {
                val platLabel = if (chosenPlats.size > 1 && exactInstalled == null) {
                    chosenPlats.take(3).joinToString(" / ") { SearchLibrary.systemName(it) }
                } else {
                    SearchLibrary.systemName(primaryPlat)
                }
                matches[key] = TemporalGameMatch(
                    id = "wiki:${destination.year}:${rel.month}:$primaryPlat:$plainTitle",
                    title = rel.title,
                    platformId = primaryPlat,
                    platformName = platLabel,
                    releaseYear = destination.year,
                    inLibrary = exactInstalled != null,
                    matchState = if (exactInstalled != null) MatchState.InLibrary else MatchState.NotInLibrary,
                    qid = null,
                    scores = listOf("Released" to "${rel.dayLabel}, ${destination.year}"),
                    localGame = exactInstalled,
                    yearOnlyPrecision = false,
                )
            }
        }
        return result.status
    }

    private fun computeLibrarySignature(localGames: List<LibraryGamePreview>): String {
        // Order-independent 64-bit hash over (gameId, platformId, title) so equal-size swaps invalidate cleanly.
        var xorHash = 0L
        var sumHash = 0L
        var availableCount = 0
        for (g in localGames) {
            if (g.unavailable) continue
            availableCount++
            var h = g.gameId.hashCode().toLong() * 31L
            h = h * 31L + (g.platformId?.hashCode()?.toLong() ?: 0L)
            h = h * 31L + (g.title?.hashCode()?.toLong() ?: 0L)
            xorHash = xorHash xor h
            sumHash += h
        }
        return "$availableCount:${xorHash.toULong().toString(16)}:${sumHash.toULong().toString(16)}"
    }

    private fun computeScrapedDirSignature(app: Context): String {
        val dir = File(app.filesDir, "scraped")
        val kids = dir.listFiles() ?: return "0:0:0"
        var maxMtime = dir.lastModified()
        var detailsCount = 0
        for (folder in kids) {
            if (!folder.isDirectory) continue
            val m = folder.lastModified()
            if (m > maxMtime) maxMtime = m
            val details = File(folder, "details.json")
            if (details.isFile) {
                detailsCount++
                val dm = details.lastModified()
                if (dm > maxMtime) maxMtime = dm
            }
        }
        return "${kids.size}:$detailsCount:$maxMtime"
    }

    private suspend fun readAllScrapedDates(app: Context): Map<String, Pair<Int, Int?>> {
        val dir = File(app.filesDir, "scraped")
        val kids = dir.listFiles() ?: return emptyMap()
        val out = HashMap<String, Pair<Int, Int?>>(kids.size)
        for (folder in kids) {
            currentCoroutineContext().ensureActive()
            if (!folder.isDirectory) continue
            val details = File(folder, "details.json").takeIf { it.isFile && it.length() in 1L..65_536L } ?: continue
            val raw = runCatching { ScreenScraperJson.parseObject(details.readText()).optString("year") }.getOrNull()
            val year = parseHistoricalYear(raw)
            if (year != null) out[folder.name] = year to parseHistoricalMonth(raw)
        }
        return out
    }

    /**
     * Returns up to [limit] uncached Wikidata platforms active in [year], prioritizing systems the user
     * actually has ROMs for so warping to an era like Sep 2004 automatically populates GameCube/PS2/GBA.
     */
    suspend fun uncachedEraPlatforms(
        context: Context,
        year: Int,
        platformFilter: String?,
        limit: Int = 3,
    ): List<String> = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val cache = CatalogCache(app)
        val candidates = if (platformFilter != null) {
            listOf(platformFilter).filter { it in WikidataCatalog.PLATFORMS }
        } else {
            eraPlatformsForYear(year)
        }
        val uncached = candidates.filter { p -> runCatching { cache.read(p) }.getOrNull() == null }
        if (uncached.isEmpty()) return@withContext emptyList()
        val ownedPlatforms = runCatching {
            LibraryShelf.every(app, LibraryBrowseScope.SOURCE_ALL, null)
                .mapNotNull { it.platformId?.let(SearchLibrary::canonicalSystem) }
                .toSet()
        }.getOrDefault(emptySet())
        val prioritized = uncached.sortedByDescending { it in ownedPlatforms }
        prioritized.take(limit.coerceAtLeast(1))
    }

    /** Explicit user-initiated Wikidata fetch for a platform (INV-28). */
    suspend fun fetchPlatformCatalog(
        context: Context,
        platformId: String,
        onProgress: (Int, Int) -> Unit,
    ): Boolean = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        try {
            currentCoroutineContext().ensureActive()
            val fetched = WikidataCatalog.fetch(AppProviderPauses.client(app), platformId, onProgress)
                ?: return@withContext false
            currentCoroutineContext().ensureActive()
            CatalogCache(app).save(fetched)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }
}
