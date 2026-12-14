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
)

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

/** Extracts an optional release month (`1..12`) from ISO/gamelist dates like `"1989-12-15"` or `"19891215T000000"`. */
internal fun parseHistoricalMonth(raw: String?): Int? {
    val s = raw?.trim()?.takeIf { it.length >= 6 } ?: return null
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
        val localById = localGames.associateBy { it.gameId.toString() }
        val localByPlainTitle = HashMap<String, LibraryGamePreview>(localGames.size)
        val localByPlatformAndTitle = HashMap<Pair<String, String>, LibraryGamePreview>(localGames.size)
        for (g in localGames) {
            val t = g.title?.takeIf { it.isNotBlank() } ?: continue
            val p = g.platformId?.let(SearchLibrary::canonicalSystem) ?: continue
            if (g.unavailable) continue
            val plain = normalizedMatchTitle(t)
            if (plain.length >= 2) {
                localByPlatformAndTitle.putIfAbsent(p to plain, g)
                localByPlainTitle.putIfAbsent(plain, g)
            }
        }

        // 2. Read cached Wikidata discovery catalogs offline (zero network traffic per INV-28)
        for (platformId in platformsToRead) {
            currentCoroutineContext().ensureActive()
            val cached = runCatching { cache.read(platformId) }.getOrNull() ?: continue
            cachedCount++
            val pName = SearchLibrary.systemName(platformId)
            for (release in cached.releases) {
                if (!releaseYearMatchesDestination(release.year, destination, precision)) continue
                val year = release.year ?: continue
                val plainTitle = normalizedMatchTitle(release.title)
                val exactLocal = localByPlatformAndTitle[platformId to plainTitle]
                val resolvedLocal = exactLocal ?: localByPlainTitle[plainTitle]
                val state = if (resolvedLocal != null) MatchState.InLibrary else MatchState.NotInLibrary
                val key = "$platformId::$plainTitle"
                matches[key] = TemporalGameMatch(
                    id = release.qid,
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

        // 3. Check lightweight metadata-only stamp BEFORE reading scraped details.json files or rebuilding SQLite index
        val sqlIndex = TimeMachineSqlIndex(app)
        val scrapedSig = computeScrapedDirSignature(app)
        val stamp = "v3:${localGames.size}:$scrapedSig"
        var freshBuilt: List<IndexedLocalGameDate>? = null
        if (localGamesRead.isSuccess && sqlIndex.readStamp() != stamp) {
            val scrapedDates = readAllScrapedDates(app)
            val searchSources = runCatching { GameLaunches.open(app).searchSources() }.getOrNull()
            val bulkSources = searchSources?.ready.orEmpty()
            val frontEndMedia = FrontEndMedia(app.contentResolver)
            val built = ArrayList<IndexedLocalGameDate>(localGames.size.coerceAtMost(8192))
            for (game in localGames) {
                currentCoroutineContext().ensureActive()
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
                        val glRaw = runCatching { frontEndMedia.findYear(src.treeUri.toUri(), src.documentId) }.getOrNull()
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
            // Never commit a poisoned stamp if searchSources() failed or any ROM root is temporarily unready.
            val completeSnapshot = searchSources != null && searchSources.unreadyIds.isEmpty()
            if (completeSnapshot) {
                sqlIndex.replaceLocalDates(stamp, built)
            }
            freshBuilt = built
        }

        val indexedMatches = sqlIndex.queryLocalDates(
            year = destination.year,
            month = if (precision == TemporalPrecision.MONTH || precision == TemporalPrecision.DAY) destination.month else null,
            decadeOnly = precision == TemporalPrecision.DECADE,
            platformFilter = canonicalFilter,
        ).ifEmpty {
            freshBuilt?.filter { row ->
                releaseYearMatchesDestination(row.releaseYear, destination, precision) &&
                    (canonicalFilter == null || row.platformId == canonicalFilter)
            }.orEmpty()
        }
        for (row in indexedMatches) {
            val key = "${row.platformId}::${normalizedMatchTitle(row.title)}"
            if (key !in matches) {
                val exactMonth = row.releaseMonth != null && row.releaseMonth == destination.month
                matches[key] = TemporalGameMatch(
                    id = "local:${row.gameId}",
                    title = row.title,
                    platformId = row.platformId,
                    platformName = SearchLibrary.systemName(row.platformId),
                    releaseYear = row.releaseYear,
                    inLibrary = true,
                    matchState = MatchState.InLibrary,
                    qid = null,
                    scores = emptyList(),
                    localGame = localById[row.gameId],
                    yearOnlyPrecision = (precision == TemporalPrecision.MONTH || precision == TemporalPrecision.DAY) && !exactMonth,
                )
            }
        }

        // 4. Merge exact month-by-month verified game releases from Wikipedia's <year>_in_video_games (cached in SQLite!)
        if (precision != TemporalPrecision.DECADE) {
            mergeMonthlyWikipediaReleases(
                app = app,
                destination = destination,
                platformFilter = canonicalFilter,
                onlineAllowed = onlineMonthlyAllowed,
                cacheLimitMb = cacheLimitMb,
                localByPlatformAndTitle = localByPlatformAndTitle,
                localByPlainTitle = localByPlainTitle,
                matches = matches,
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
        )
    }

    private suspend fun mergeMonthlyWikipediaReleases(
        app: Context,
        destination: TemporalDate,
        platformFilter: String?,
        onlineAllowed: Boolean,
        cacheLimitMb: Int,
        localByPlatformAndTitle: Map<Pair<String, String>, LibraryGamePreview>,
        localByPlainTitle: Map<String, LibraryGamePreview>,
        matches: MutableMap<String, TemporalGameMatch>,
    ) {
        val monthlyReleases = TimeMachineAlmanac.loadMonthlyGameReleases(
            context = app,
            year = destination.year,
            month = destination.month,
            onlineAllowed = onlineAllowed,
            cacheLimitMb = cacheLimitMb,
        )
        for (rel in monthlyReleases) {
            val chosenPlats = if (platformFilter != null) {
                rel.platformIds.filter { it == platformFilter }
            } else {
                rel.platformIds
            }
            if (chosenPlats.isEmpty()) continue
            val plainTitle = normalizedMatchTitle(rel.title)
            val exactInstalled = chosenPlats.firstNotNullOfOrNull { p -> localByPlatformAndTitle[p to plainTitle] }
            val resolvedLocal = exactInstalled ?: localByPlainTitle[plainTitle]
            val primaryPlat = exactInstalled?.platformId?.let(SearchLibrary::canonicalSystem)
                ?: chosenPlats.first()
            val key = "$primaryPlat::$plainTitle"
            if (key !in matches || (resolvedLocal != null && matches[key]?.localGame == null)) {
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
                    inLibrary = resolvedLocal != null,
                    matchState = if (resolvedLocal != null) MatchState.InLibrary else MatchState.NotInLibrary,
                    qid = null,
                    scores = listOf("Released" to "${rel.dayLabel}, ${destination.year}"),
                    localGame = resolvedLocal,
                    yearOnlyPrecision = false,
                )
            }
        }
    }

    private fun computeScrapedDirSignature(app: Context): String {
        val dir = File(app.filesDir, "scraped")
        val names = dir.list() ?: return "0:0"
        return "${names.size}:${dir.lastModified()}"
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
            val fetched = WikidataCatalog.fetch(AppProviderPauses.client(app), platformId, onProgress)
                ?: return@withContext false
            CatalogCache(app).save(fetched)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }
}
