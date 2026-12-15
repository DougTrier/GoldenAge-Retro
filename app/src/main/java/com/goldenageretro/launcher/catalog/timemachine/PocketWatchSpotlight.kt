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
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.net.toUri
import com.goldenageretro.launcher.AppProviderPauses
import com.goldenageretro.launcher.BuildConfig
import com.goldenageretro.launcher.scrape.ScreenScraperJson
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Complete spotlight context carried when a user taps the Antique Brass Pocket Watch on a Game Card.
 * Manual Discover -> Warp sessions leave this `null` so the classic Era Spotlight Front Page stays intact.
 */
internal data class PocketWatchGameFocus(
    val game: LibraryGamePreview,
    val displayTitle: String,
    val platformId: String?,
    val platformName: String,
    val releaseYear: Int,
    val releaseMonth: Int?,
    val releaseDay: Int?,
    val datePrecision: HistoricalDatePrecision,
    val isEraEstimate: Boolean,
    val releaseDateDisplay: String,
    val localDescription: String? = null,
    val publisher: String? = null,
    val genre: String? = null,
    val coverUriString: String? = null,
    val archiveRecord: HistoricalArchiveRecord? = null,
    val evidenceLinks: List<HistoricalEvidenceRecord> = emptyList(),
) {
    val hasExactDay: Boolean
        get() = datePrecision == HistoricalDatePrecision.EXACT_DAY &&
            releaseMonth != null &&
            releaseDay != null &&
            releaseDay in 1..31 &&
            isValidCalendarDay(releaseYear, releaseMonth, releaseDay)
}

/**
 * Serializes [PocketWatchGameFocus] into a primitive string list suitable for `rememberSaveable`
 * so Activity recreation / rotation / external-link return never loses the Spotlight (PW-01).
 */
internal fun serializeSpotlightFocus(focus: PocketWatchGameFocus?): List<String> {
    if (focus == null) return emptyList()
    return listOf(
        focus.game.gameId.toString(),
        focus.game.title.orEmpty(),
        focus.displayTitle,
        focus.platformId.orEmpty(),
        focus.platformName,
        focus.releaseYear.toString(),
        focus.releaseMonth?.toString().orEmpty(),
        focus.releaseDay?.toString().orEmpty(),
        focus.datePrecision.name,
        if (focus.isEraEstimate) "1" else "0",
        focus.releaseDateDisplay,
        focus.localDescription.orEmpty(),
        focus.publisher.orEmpty(),
        focus.genre.orEmpty(),
        focus.coverUriString.orEmpty(),
        if (focus.game.favorite == true) "1" else "0",
    )
}

/** Restores a [PocketWatchGameFocus] snapshot immediately across Activity recreation (PW-01). */
internal fun deserializeSpotlightFocus(fields: List<String>): PocketWatchGameFocus? {
    if (fields.size < 16) return null
    val gameId = runCatching { UUID.fromString(fields[0]) }.getOrNull() ?: return null
    val year = fields[5].toIntOrNull() ?: return null
    val month = fields[6].toIntOrNull()?.takeIf { it in 1..12 }
    val day = fields[7].toIntOrNull()?.takeIf { it in 1..31 }
    val precision = HistoricalDatePrecision.parse(fields[8])
    val platformId = fields[3].takeIf { it.isNotBlank() }
    val preview = LibraryGamePreview(
        gameId = gameId,
        platformId = platformId,
        title = fields[1].takeIf { it.isNotBlank() } ?: fields[2],
        titleSource = LibraryTitleSource.SOURCE_LABEL,
        unavailable = false,
        favorite = fields[15] == "1",
        hidden = false,
        favoriteRevision = 0L,
        hiddenRevision = 0L,
        identityLinkRevision = 0L,
        editable = true,
    )
    return PocketWatchGameFocus(
        game = preview,
        displayTitle = fields[2].ifBlank { "Retro Game" },
        platformId = platformId,
        platformName = fields[4].ifBlank { "Classic System" },
        releaseYear = year,
        releaseMonth = month,
        releaseDay = day,
        datePrecision = precision,
        isEraEstimate = fields[9] == "1",
        releaseDateDisplay = fields[10].ifBlank { year.toString() },
        localDescription = fields[11].takeIf { it.isNotBlank() },
        publisher = fields[12].takeIf { it.isNotBlank() },
        genre = fields[13].takeIf { it.isNotBlank() },
        coverUriString = fields[14].takeIf { it.isNotBlank() },
    )
}

/** On-demand Wikipedia editorial profile cached permanently in local SQLite (`TimeMachineSqlIndex`). */
internal data class PocketWatchOnlineProfile(
    val summary: String,
    val articleTitle: String,
    val wikipediaUrl: String,
    val fromCache: Boolean,
)

/** Real historical events verified for one exact calendar day `(year, month, day)`. */
internal data class ExactDayNewsDispatch(
    val year: Int,
    val month: Int,
    val day: Int,
    val events: List<String>,
    val sourceName: String,
    val sourceUrl: String,
    val fromCache: Boolean,
)

/** Explicit daily wire outcome so offline/failed fetches never claim verified empty history (INV-931). */
internal enum class DailyWireStatus {
    IDLE,
    LOADING,
    LOADED,
    EMPTY_VERIFIED,
    OFFLINE,
    FAILED,
}

/** Combined outcome returned by [PocketWatchSpotlightLoader.loadExactDayHistory]. */
internal data class DailyWireResult(
    val status: DailyWireStatus,
    val dispatch: ExactDayNewsDispatch? = null,
)

/** Atomically parsed `(year, month, day)` from one single source string so components never cross-stitch. */
internal data class ParsedExactDate(
    val year: Int,
    val month: Int,
    val day: Int,
)

/**
 * Honest separation of Front Page left-rail headlines so monthly articles are NEVER misrepresented
 * as having occurred on the game's exact release day.
 */
internal data class FrontPageNewsPartition(
    val exactDayEvents: List<String>,
    val monthlyRoundupEvents: List<String>,
    val exactDayHeading: String?,
    val monthlyHeading: String,
    val exactDayEmptyNote: String?,
)

private val ISO_YMD_RE = Regex("""\b(19[5-9]\d|20[0-3]\d)[-/](0?[1-9]|1[0-2])[-/](0?[1-9]|[12]\d|3[01])\b""")
private val COMPACT_YMD_RE = Regex("""\b(19[5-9]\d|20[0-3]\d)(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])(?:T\d{6})?\b""")
private val SHORT_MONTH_NAMES = listOf(
    "Jan", "Feb", "Mar", "Apr", "May", "Jun",
    "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
)
private val VIDEO_GAME_SIGNALS = listOf(
    "video game", "arcade game", "platform game", "role-playing", "racing game",
    "fighting game", "action-adventure", "puzzle game", "shoot 'em up", "shooter",
    "beat 'em up", "sports game", "simulation game", "strategy game", "adventure game",
    "developed by", "published by", "nintendo", "sega", "sony", "atari", "capcom",
    "konami", "square", "namco", "bandai", "hudson", "snk", "rare", "hal laboratory",
    "game boy", "playstation", "super nes", "snes", "famicom", "mega drive", "genesis",
    "dreamcast", "nintendo ds", "nintendo 64", "gamecube", "saturn", "turbografx",
    "pc engine", "handheld", "console", "cartridge", "gameplay", "player controls",
    "multiplayer", "single-player", "sequel to", "spin-off",
)
private const val SPOTLIGHT_CACHE_TTL_MS = 30L * 24L * 60L * 60L * 1000L
internal const val SPOTLIGHT_NEGATIVE_TTL_MS = 24L * 60L * 60L * 1000L
private const val SPOTLIGHT_NEGATIVE_SENTINEL = "__NO_SPOTLIGHT_MATCH__"
private const val DAY_NEGATIVE_SENTINEL = "__NO_DAY_EVENTS__"

/**
 * Atomically parses a validated `(year, month, day)` triple from raw scraped/gamelist/ISO dates.
 * Rejects impossible dates (e.g. Feb 30, non-leap Feb 29) and rejects unverified local Jan 1
 * placeholders (`YYYY-01-01`, `YYYY0101`, `YYYY0101T000000`) unless backed by verified archive evidence.
 */
internal fun parseAtomicHistoricalDate(raw: String?): ParsedExactDate? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return null
    val match = ISO_YMD_RE.find(text) ?: COMPACT_YMD_RE.find(text) ?: return null
    val y = match.groupValues[1].toIntOrNull() ?: return null
    val m = match.groupValues[2].toIntOrNull() ?: return null
    val d = match.groupValues[3].toIntOrNull() ?: return null
    // Scrapers/gamelists routinely stamp unknown month/day as Jan 1; only verified archive records claim Jan 1.
    if (m == 1 && d == 1) return null
    return if (isValidCalendarDay(y, m, d)) ParsedExactDate(y, m, d) else null
}

/** Extracts a validated calendar day (1..31) via [parseAtomicHistoricalDate]. */
internal fun parseHistoricalDay(raw: String?): Int? = parseAtomicHistoricalDate(raw)?.day

internal fun isValidCalendarDay(year: Int, month: Int, day: Int): Boolean {
    if (month !in 1..12 || day !in 1..31) return false
    val maxDay = GregorianCalendar(year, month - 1, 1).getActualMaximum(Calendar.DAY_OF_MONTH)
    return day <= maxDay
}

/** Clamps a future `(year, month, day)` atomically against [today] so destination date & spotlight stay synced. */
internal fun clampDateToToday(
    year: Int,
    month: Int?,
    day: Int?,
    today: TemporalDate = TemporalDate.today(),
): Triple<Int, Int?, Int?> {
    val clampedYear = year.coerceIn(TemporalDate.EARLIEST_VIDEO_GAME_YEAR, maxOf(TemporalDate.EARLIEST_VIDEO_GAME_YEAR, today.year))
    if (clampedYear < today.year) {
        val m = month?.coerceIn(1, 12)
        val d = if (m != null && day != null && isValidCalendarDay(clampedYear, m, day)) day else null
        return Triple(clampedYear, m, d)
    }
    val m = month?.coerceIn(1, today.month)
    val d = if (m != null && day != null && isValidCalendarDay(clampedYear, m, day)) {
        if (month != m || (m == today.month && day > today.day)) null else day
    } else {
        null
    }
    return Triple(clampedYear, m, d)
}

/** Formats an honest release date label matching the exact verified precision (never fabricates a day). */
internal fun formatSpotlightDateDisplay(
    year: Int,
    month: Int?,
    day: Int?,
    isEraEstimate: Boolean,
): String {
    if (isEraEstimate) return "Est. $year Hardware Era"
    val safeMonth = month?.takeIf { it in 1..12 }
    val monthName = safeMonth?.let { TimeMachineAlmanac.FULL_MONTH_NAMES[it - 1] }
    return when {
        monthName != null && day != null && isValidCalendarDay(year, safeMonth, day) ->
            "$monthName $day, $year"
        monthName != null -> "$monthName $year"
        else -> year.toString()
    }
}

/**
 * Partitions left-rail historical news into verified same-day items vs. explicitly labeled monthly roundup items.
 * Guarantees a monthly article is NEVER presented as having occurred on the game's exact release day,
 * and offline/failed daily-wire states NEVER falsely claim verified empty history (INV-931).
 */
internal fun partitionDailyAndMonthlyNews(
    year: Int,
    month: Int?,
    day: Int?,
    monthName: String?,
    onThisDayEvents: List<String>,
    monthlyEvents: List<String>,
    dailyWireStatus: DailyWireStatus = DailyWireStatus.EMPTY_VERIFIED,
): FrontPageNewsPartition {
    val safeMonth = month?.takeIf { it in 1..12 }
    val fullMonth = monthName ?: safeMonth?.let { TimeMachineAlmanac.FULL_MONTH_NAMES[it - 1] }
    val shortMonth = safeMonth?.let { SHORT_MONTH_NAMES[it - 1] }

    if (safeMonth == null || fullMonth == null) {
        return FrontPageNewsPartition(
            exactDayEvents = emptyList(),
            monthlyRoundupEvents = monthlyEvents,
            exactDayHeading = null,
            monthlyHeading = "World & Culture — $year",
            exactDayEmptyNote = null,
        )
    }

    if (day == null || !isValidCalendarDay(year, safeMonth, day)) {
        return FrontPageNewsPartition(
            exactDayEvents = emptyList(),
            monthlyRoundupEvents = monthlyEvents,
            exactDayHeading = null,
            monthlyHeading = "In The News — $fullMonth $year (Monthly Edition)",
            exactDayEmptyNote = null,
        )
    }

    val dayRegex = Regex(
        """^(?:${Regex.escape(fullMonth)}|${Regex.escape(shortMonth.orEmpty())})\.?\s+0?$day(?:\b|[\s,—–-])""",
        RegexOption.IGNORE_CASE,
    )
    val sameDay = LinkedHashSet<String>()
    val seenKeys = HashSet<String>()
    fun addUniqueDay(raw: String) {
        val clean = raw.trim()
        if (clean.isEmpty()) return
        val key = clean.lowercase().replace(Regex("[^a-z0-9]"), "").take(56)
        if (key.isNotEmpty() && seenKeys.add(key)) sameDay.add(clean)
    }
    onThisDayEvents.forEach(::addUniqueDay)

    val monthlyOnly = ArrayList<String>(monthlyEvents.size)
    for (line in monthlyEvents) {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) continue
        if (dayRegex.containsMatchIn(trimmed)) {
            addUniqueDay(trimmed)
        } else {
            monthlyOnly.add(trimmed)
        }
    }

    val dayList = sameDay.toList()
    val exactHeading = "On This Day — $fullMonth $day, $year"
    val monthlyHeading = if (dayList.isNotEmpty()) {
        "Also In $fullMonth $year (Monthly Roundup)"
    } else {
        "In $fullMonth $year (Monthly Roundup)"
    }
    val belowSuffix = if (monthlyOnly.isNotEmpty()) {
        " — verified $fullMonth $year monthly roundup shown below."
    } else {
        "."
    }
    val emptyNote = if (dayList.isEmpty()) {
        when (dailyWireStatus) {
            DailyWireStatus.OFFLINE ->
                "Offline mode: connect online to check wire headlines for $fullMonth $day, $year$belowSuffix"
            DailyWireStatus.FAILED ->
                "Daily wire unavailable right now for $fullMonth $day, $year$belowSuffix"
            DailyWireStatus.LOADING, DailyWireStatus.IDLE -> null
            DailyWireStatus.EMPTY_VERIFIED, DailyWireStatus.LOADED ->
                "No major world wire stories are archived for $fullMonth $day, $year$belowSuffix"
        }
    } else {
        null
    }
    return FrontPageNewsPartition(
        exactDayEvents = dayList,
        monthlyRoundupEvents = monthlyOnly,
        exactDayHeading = exactHeading,
        monthlyHeading = monthlyHeading,
        exactDayEmptyNote = emptyNote,
    )
}

/** Rejects disambiguation pages and non-video-game homonyms (e.g. "Joust" tournament or "Doom" noun). */
internal fun isPlausibleVideoGameWikiExtract(
    articleTitle: String,
    description: String,
    extract: String,
    pageType: String,
    gameTitle: String,
    platformName: String,
): Boolean {
    if (pageType.equals("disambiguation", ignoreCase = true)) return false
    val cleanExtract = extract.trim()
    if (cleanExtract.length < 40) return false
    val lowerAll = "${articleTitle.lowercase()} ${description.lowercase()} ${cleanExtract.lowercase()}"
    if ("may refer to:" in lowerAll || "disambiguation" in description.lowercase()) return false
    val hasGameSignal = VIDEO_GAME_SIGNALS.any { it in lowerAll }
    if (!hasGameSignal) return false
    val titleTokens = normalizedMatchTitle(gameTitle)
        .split(' ')
        .filter { it.length >= 3 }
    val articleNorm = normalizedMatchTitle(articleTitle)
    val platformLower = platformName.lowercase()
    val matchesTitle = titleTokens.isEmpty() ||
        titleTokens.any { it in articleNorm } ||
        titleTokens.any { it in lowerAll }
    val matchesPlatform = platformLower.length >= 3 && platformLower in lowerAll
    return matchesTitle || matchesPlatform
}

/** Trims [raw] cleanly at the last complete sentence boundary within [maxChars] so stories never cut off mid-clause. */
internal fun trimAtSentenceBoundary(raw: String, maxChars: Int = 460): String {
    val clean = raw.trim().replace(Regex("\\s+"), " ")
    if (clean.length <= maxChars) return clean
    val slice = clean.substring(0, maxChars)
    val lastEnd = maxOf(
        slice.lastIndexOf(". "),
        slice.lastIndexOf("! "),
        slice.lastIndexOf("? "),
    )
    if (lastEnd >= (maxChars * 0.45f).toInt()) {
        return slice.substring(0, lastEnd + 1).trim()
    }
    if (slice.endsWith('.') || slice.endsWith('!') || slice.endsWith('?')) {
        return slice.trim()
    }
    val lastSpace = slice.lastIndexOf(' ')
    val base = if (lastSpace >= 40) slice.substring(0, lastSpace) else slice
    return base.trimEnd(',', ';', ':', ' ') + "…"
}

/** Pure-Kotlin RFC 3986 percent-decoder preserving literal `+` characters (prevents double-encoding archive slugs). */
internal fun percentDecodeUrlSegment(raw: String): String {
    if ('%' !in raw) return raw
    val bytes = ByteArrayOutputStream(raw.length)
    var i = 0
    while (i < raw.length) {
        val ch = raw[i]
        if (ch == '%' && i + 2 < raw.length) {
            val hi = Character.digit(raw[i + 1], 16)
            val lo = Character.digit(raw[i + 2], 16)
            if (hi >= 0 && lo >= 0) {
                bytes.write((hi shl 4) or lo)
                i += 3
                continue
            }
        }
        val utf8 = ch.toString().toByteArray(Charsets.UTF_8)
        bytes.write(utf8)
        i++
    }
    return bytes.toString(Charsets.UTF_8.name())
}

/** Pure validator/builder for a decoded Wikipedia summary payload (directly JVM-testable). */
internal fun buildValidatedOnlineGameProfile(
    pageType: String,
    articleTitle: String,
    description: String,
    extract: String,
    rawDesktopUrl: String?,
    gameTitle: String,
    platformName: String,
): PocketWatchOnlineProfile? {
    val cleanExtract = trimAtSentenceBoundary(extract, maxChars = 460)
    if (!isPlausibleVideoGameWikiExtract(
            articleTitle = articleTitle.trim(),
            description = description.trim(),
            extract = cleanExtract,
            pageType = pageType.trim(),
            gameTitle = gameTitle,
            platformName = platformName,
        )
    ) {
        return null
    }
    val safeUrl = rawDesktopUrl?.trim()?.takeIf { candidate ->
        val parsed = HttpsTarget.parse(candidate)
        parsed != null &&
            parsed.port == 443 &&
            parsed.host.equals("en.wikipedia.org", ignoreCase = true) &&
            TimeMachineAlmanac.isAllowedExternalReferenceUrl(candidate)
    } ?: return null
    return PocketWatchOnlineProfile(
        summary = cleanExtract,
        articleTitle = articleTitle.trim().ifEmpty { gameTitle },
        wikipediaUrl = safeUrl,
        fromCache = false,
    )
}

/** Outcome of parsing a Wikipedia summary JSON body (`validJson = false` prevents negative caching on malformed payloads). */
internal data class ParsedGameSummaryOutcome(
    val validJson: Boolean,
    val profile: PocketWatchOnlineProfile?,
)

/** Parses a Wikipedia REST `/api/rest_v1/page/summary/...` JSON body into a validated game profile. */
internal fun parseWikipediaGameSummaryJson(
    body: String,
    gameTitle: String,
    platformName: String,
): ParsedGameSummaryOutcome {
    val json = runCatching { ScreenScraperJson.parseObject(body) }.getOrNull()
        ?: return ParsedGameSummaryOutcome(validJson = false, profile = null)
    if (!json.has("title") && !json.has("extract") && !json.has("type")) {
        return ParsedGameSummaryOutcome(validJson = false, profile = null)
    }
    val profile = buildValidatedOnlineGameProfile(
        pageType = json.optString("type"),
        articleTitle = json.optString("title"),
        description = json.optString("description"),
        extract = json.optString("extract"),
        rawDesktopUrl = json.optJSONObject("content_urls")?.optJSONObject("desktop")?.optString("page"),
        gameTitle = gameTitle,
        platformName = platformName,
    )
    return ParsedGameSummaryOutcome(validJson = true, profile = profile)
}

/** Pure exact-year filter & formatter for Wikipedia `onthisday` event records (directly JVM-testable). */
internal fun filterExactYearOnThisDayEvents(
    entries: List<Pair<Int, String>>,
    targetYear: Int,
    monthName: String,
    day: Int,
): List<String> {
    val shortMonth = monthName.take(3)
    val out = LinkedHashSet<String>()
    for ((entryYear, rawText) in entries) {
        if (entryYear != targetYear) continue
        val text = rawText.trim().replace(Regex("\\s+"), " ").take(200)
        if (text.length < 18) continue
        out.add("$shortMonth $day — $text")
        if (out.size >= 6) break
    }
    return out.toList()
}

/**
 * Parses Wikipedia REST `/api/rest_v1/feed/onthisday/events/{MM}/{DD}` keeping strictly events in [targetYear].
 * Returns `null` on malformed JSON or missing `events` array so schema/portal errors never poison negative cache.
 */
internal fun parseWikipediaOnThisDayJson(
    body: String,
    targetYear: Int,
    monthName: String,
    day: Int,
): List<String>? {
    val root = runCatching { ScreenScraperJson.parseObject(body) }.getOrNull() ?: return null
    val arr: JSONArray = root.optJSONArray("events") ?: return null
    val pairs = ArrayList<Pair<Int, String>>(arr.length())
    for (i in 0 until arr.length()) {
        val obj: JSONObject = arr.optJSONObject(i) ?: continue
        pairs.add(obj.optInt("year", Int.MIN_VALUE) to obj.optString("text"))
    }
    return filterExactYearOnThisDayEvents(pairs, targetYear, monthName, day)
}

/** Builds curated, allowlist-sanitized reference links for the Pocket Watch Spotlight column. */
internal fun buildSpotlightReferenceLinks(
    focus: PocketWatchGameFocus,
    onlineProfile: PocketWatchOnlineProfile?,
): List<AlmanacLink> {
    val links = ArrayList<AlmanacLink>(5)
    val seenUrls = HashSet<String>()
    fun addSafe(label: String, subtitle: String, url: String?) {
        val clean = url?.trim().orEmpty()
        if (clean.isEmpty()) return
        if (!TimeMachineAlmanac.isAllowedExternalReferenceUrl(clean)) return
        if (seenUrls.add(clean)) links.add(AlmanacLink(label, subtitle, clean))
    }

    if (onlineProfile != null) {
        addSafe(
            label = "Wikipedia — ${onlineProfile.articleTitle}",
            subtitle = if (onlineProfile.fromCache) "Saved in SQLite" else "Verified Article",
            url = onlineProfile.wikipediaUrl,
        )
    }
    focus.archiveRecord?.let { rec ->
        addSafe(
            label = "${rec.primaryProviderName} Archive Record",
            subtitle = rec.primaryRecordId,
            url = rec.primaryRecordUrl,
        )
        addSafe(
            label = "Historical Source Evidence",
            subtitle = "Primary Release Citation",
            url = rec.evidenceUrl,
        )
    }
    for (ev in focus.evidenceLinks.take(2)) {
        addSafe(
            label = "${ev.providerName} Reference",
            subtitle = ev.providerRecordId,
            url = ev.recordUrl ?: ev.originalEvidenceUrl,
        )
    }

    val cleanTitle = cleanNewspaperGameTitle(focus.displayTitle)
    val queryEnc = URLEncoder.encode("$cleanTitle ${focus.platformName}", "UTF-8")
    if (links.none { it.url.contains("wikipedia.org", ignoreCase = true) }) {
        val wikiSearch = "https://en.wikipedia.org/w/index.php?search=$queryEnc"
        addSafe("Search Wikipedia for $cleanTitle", "Online Encyclopedia", wikiSearch)
    }
    val commercialEnc = URLEncoder.encode("$cleanTitle ${focus.releaseYear} commercial gameplay", "UTF-8")
    addSafe(
        label = "Watch ${focus.releaseYear} Gameplay & Ads",
        subtitle = "YouTube Archive Search",
        url = "https://www.youtube.com/results?search_query=$commercialEnc",
    )
    val ostEnc = URLEncoder.encode("$cleanTitle ${focus.platformName} soundtrack", "UTF-8")
    addSafe(
        label = "Listen to Original Soundtrack",
        subtitle = "YouTube Audio Search",
        url = "https://www.youtube.com/results?search_query=$ostEnc",
    )
    return links
}

/** True only when a negative sentinel is still within [SPOTLIGHT_NEGATIVE_TTL_MS] (never 30 days). */
internal fun isFreshNegativeSentinel(retrievedAtMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean =
    (nowMs - retrievedAtMs) in 0L..SPOTLIGHT_NEGATIVE_TTL_MS

/**
 * Progressive offline-first + SQLite-cached loader for the Pocket Watch Game Spotlight and
 * exact-day `On This Day` world headlines. Works for ANY user's ROM library with zero API keys.
 */
internal object PocketWatchSpotlightLoader {
    private const val MAX_COVER_DECODE_PX = 512

    fun gameCacheCategory(platformId: String?, title: String): String {
        val plat = platformId?.let { runCatching { SearchLibrary.canonicalSystem(it) }.getOrDefault(it) }
            ?.lowercase().orEmpty().ifBlank { "any" }
        val norm = normalizedMatchTitle(title).replace(' ', '_').take(72)
        return "game_spotlight_v1:$plat:$norm"
    }

    fun dayCacheCategory(day: Int): String =
        "day_events_v1_${day.coerceIn(1, 31).toString().padStart(2, '0')}"

    /** Loads a game's local cover artwork off the main thread for GPU halftone newsprint rendering. */
    suspend fun loadCoverBitmap(context: Context, uriString: String?): ImageBitmap? = withContext(Dispatchers.IO) {
        val raw = uriString?.trim().orEmpty()
        if (raw.isEmpty()) return@withContext null
        try {
            currentCoroutineContext().ensureActive()
            val uri = raw.toUri()
            val resolver = context.applicationContext.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
            currentCoroutineContext().ensureActive()
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_COVER_DECODE_PX) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }?.asImageBitmap()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Loads the Wikipedia editorial summary for [focus]:
     * 1. Instant SQLite hit (`TimeMachineSqlIndex`) offline or online
     * 2. Bounded on-demand Wikipedia REST summary lookup (zero API keys, strict video-game validation)
     * 3. Caches hits for 30 days and definitive misses for 24h; transient errors never poison negative cache (INV-931)
     */
    suspend fun loadOnlineGameProfile(
        context: Context,
        focus: PocketWatchGameFocus,
        onlineAllowed: Boolean,
        cacheLimitMb: Int,
    ): PocketWatchOnlineProfile? = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val sql = TimeMachineSqlIndex(app)
        val category = gameCacheCategory(focus.platformId, focus.displayTitle)
        fun toProfile(cached: OnlineYearDispatch?): PocketWatchOnlineProfile? {
            if (cached == null || cached.summary == SPOTLIGHT_NEGATIVE_SENTINEL) return null
            return PocketWatchOnlineProfile(
                summary = cached.summary,
                articleTitle = cached.sourceName.removePrefix("Wikipedia — ").ifBlank { focus.displayTitle },
                wikipediaUrl = cached.sourceUrl,
                fromCache = true,
            )
        }
        sql.readDispatch(
            year = focus.releaseYear,
            month = 0,
            category = category,
            ttlMs = SPOTLIGHT_CACHE_TTL_MS,
            allowStale = !onlineAllowed,
        )?.let { cached ->
            if (cached.summary == SPOTLIGHT_NEGATIVE_SENTINEL) {
                if (!onlineAllowed || isFreshNegativeSentinel(cached.retrievedAtMs)) return@withContext null
            } else {
                return@withContext toProfile(cached)
            }
        }
        if (!onlineAllowed) return@withContext null

        val slugs = buildCandidateWikipediaSlugs(focus)
        if (slugs.isEmpty()) return@withContext null
        val agent = "GoldenageRetro/${BuildConfig.VERSION_NAME} (offline game launcher; no account)"
        val client = AppProviderPauses.client(app)
        val maxRows = (cacheLimitMb.coerceIn(25, 500) * 24).coerceIn(400, 4000)

        try {
            var allDefinitive = true
            for (slug in slugs) {
                currentCoroutineContext().ensureActive()
                val encodedSlug = URLEncoder.encode(slug, "UTF-8").replace("+", "%20")
                val target = HttpsTarget.parse("https://en.wikipedia.org/api/rest_v1/page/summary/$encodedSlug")
                if (target == null) {
                    allDefinitive = false
                    continue
                }
                val answer = TimeMachineAlmanac.runSerializedWikipediaRequest {
                    client.get(HttpsRequest(target, BodyRole.Api, agent)) as? HttpsResult.Answered
                }
                currentCoroutineContext().ensureActive()
                if (answer == null) {
                    allDefinitive = false
                    continue
                }
                when (answer.status) {
                    200 -> {
                        val parsed = parseWikipediaGameSummaryJson(
                            body = String(answer.body, Charsets.UTF_8),
                            gameTitle = focus.displayTitle,
                            platformName = focus.platformName,
                        )
                        if (!parsed.validJson) {
                            allDefinitive = false
                            continue
                        }
                        val profile = parsed.profile ?: continue
                        val dispatch = OnlineYearDispatch(
                            year = focus.releaseYear,
                            summary = profile.summary,
                            sourceName = "Wikipedia — ${profile.articleTitle}",
                            sourceUrl = profile.wikipediaUrl,
                            retrievedAtMs = System.currentTimeMillis(),
                            fromCache = false,
                        )
                        currentCoroutineContext().ensureActive()
                        sql.saveDispatch(focus.releaseYear, 0, category, dispatch, maxRows = maxRows)
                        return@withContext profile
                    }
                    404 -> Unit // Definitive miss for this candidate slug.
                    else -> allDefinitive = false // 429/5xx/403 must never poison negative cache (INV-931).
                }
            }
            if (allDefinitive) {
                val neg = OnlineYearDispatch(
                    year = focus.releaseYear,
                    summary = SPOTLIGHT_NEGATIVE_SENTINEL,
                    sourceName = "Wikipedia",
                    sourceUrl = "https://en.wikipedia.org/",
                    retrievedAtMs = System.currentTimeMillis(),
                    fromCache = false,
                )
                currentCoroutineContext().ensureActive()
                sql.saveDispatch(focus.releaseYear, 0, category, neg, maxRows = maxRows)
                return@withContext null
            }
            toProfile(sql.readDispatch(focus.releaseYear, 0, category, SPOTLIGHT_CACHE_TTL_MS, allowStale = true))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            toProfile(sql.readDispatch(focus.releaseYear, 0, category, SPOTLIGHT_CACHE_TTL_MS, allowStale = true))
        }
    }

    /**
     * Loads real historical wire events that occurred on the exact `(year, month, day)` from SQLite or
     * Wikipedia's free `onthisday/events/{MM}/{DD}` feed (filtered strictly by `event.year == year`).
     * Reports explicit [DailyWireStatus] so offline/error states never claim verified empty history (INV-931).
     */
    suspend fun loadExactDayHistory(
        context: Context,
        year: Int,
        month: Int,
        day: Int,
        onlineAllowed: Boolean,
        cacheLimitMb: Int,
    ): DailyWireResult = withContext(Dispatchers.IO) {
        if (!isValidCalendarDay(year, month, day)) return@withContext DailyWireResult(DailyWireStatus.IDLE)
        val app = context.applicationContext
        val sql = TimeMachineSqlIndex(app)
        val monthName = TimeMachineAlmanac.FULL_MONTH_NAMES[month - 1]
        val category = dayCacheCategory(day)
        val pageUrl = "https://en.wikipedia.org/wiki/${monthName}_$day"

        fun fromCached(cached: OnlineYearDispatch?): ExactDayNewsDispatch? {
            if (cached == null || cached.summary == DAY_NEGATIVE_SENTINEL) return null
            val lines = cached.summary.lines().map(String::trim).filter(String::isNotEmpty)
            if (lines.isEmpty()) return null
            return ExactDayNewsDispatch(
                year = year,
                month = month,
                day = day,
                events = lines,
                sourceName = cached.sourceName,
                sourceUrl = cached.sourceUrl,
                fromCache = true,
            )
        }

        sql.readDispatch(year, month, category, SPOTLIGHT_CACHE_TTL_MS, allowStale = !onlineAllowed)?.let { cached ->
            if (cached.summary == DAY_NEGATIVE_SENTINEL) {
                if (!onlineAllowed || isFreshNegativeSentinel(cached.retrievedAtMs)) {
                    return@withContext DailyWireResult(DailyWireStatus.EMPTY_VERIFIED)
                }
            } else {
                fromCached(cached)?.let { return@withContext DailyWireResult(DailyWireStatus.LOADED, it) }
            }
        }
        if (!onlineAllowed) return@withContext DailyWireResult(DailyWireStatus.OFFLINE)

        val mm = month.toString().padStart(2, '0')
        val dd = day.toString().padStart(2, '0')
        val apiUrl = "https://en.wikipedia.org/api/rest_v1/feed/onthisday/events/$mm/$dd"
        val target = HttpsTarget.parse(apiUrl) ?: return@withContext DailyWireResult(DailyWireStatus.FAILED)
        val agent = "GoldenageRetro/${BuildConfig.VERSION_NAME} (offline game launcher; no account)"
        val client = AppProviderPauses.client(app)
        val maxRows = (cacheLimitMb.coerceIn(25, 500) * 24).coerceIn(400, 4000)

        fun fallbackOrFailed(): DailyWireResult {
            val stale = fromCached(sql.readDispatch(year, month, category, SPOTLIGHT_CACHE_TTL_MS, allowStale = true))
            return if (stale != null) DailyWireResult(DailyWireStatus.LOADED, stale)
            else DailyWireResult(DailyWireStatus.FAILED)
        }

        try {
            currentCoroutineContext().ensureActive()
            val answer = TimeMachineAlmanac.runSerializedWikipediaRequest {
                client.get(HttpsRequest(target, BodyRole.Api, agent)) as? HttpsResult.Answered
            }
            currentCoroutineContext().ensureActive()
            if (answer == null || answer.status != 200) return@withContext fallbackOrFailed()
            val events = parseWikipediaOnThisDayJson(
                body = String(answer.body, Charsets.UTF_8),
                targetYear = year,
                monthName = monthName,
                day = day,
            ) ?: return@withContext fallbackOrFailed()
            val now = System.currentTimeMillis()
            if (events.isEmpty()) {
                currentCoroutineContext().ensureActive()
                sql.saveDispatch(
                    year = year,
                    month = month,
                    category = category,
                    dispatch = OnlineYearDispatch(year, DAY_NEGATIVE_SENTINEL, "Wikipedia", pageUrl, now, false),
                    maxRows = maxRows,
                )
                return@withContext DailyWireResult(DailyWireStatus.EMPTY_VERIFIED)
            }
            val dispatch = OnlineYearDispatch(
                year = year,
                summary = events.joinToString("\n"),
                sourceName = "Wikipedia — On This Day ($monthName $day, $year)",
                sourceUrl = pageUrl,
                retrievedAtMs = now,
                fromCache = false,
            )
            currentCoroutineContext().ensureActive()
            sql.saveDispatch(year, month, category, dispatch, maxRows = maxRows)
            DailyWireResult(
                status = DailyWireStatus.LOADED,
                dispatch = ExactDayNewsDispatch(
                    year = year,
                    month = month,
                    day = day,
                    events = events,
                    sourceName = dispatch.sourceName,
                    sourceUrl = dispatch.sourceUrl,
                    fromCache = false,
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            fallbackOrFailed()
        }
    }

    internal fun buildCandidateWikipediaSlugs(focus: PocketWatchGameFocus): List<String> {
        val out = LinkedHashSet<String>()
        focus.archiveRecord?.primaryRecordUrl?.let { url ->
            val marker = "en.wikipedia.org/wiki/"
            val idx = url.indexOf(marker, ignoreCase = true)
            if (idx >= 0) {
                val rawSlug = url.substring(idx + marker.length).substringBefore('#').substringBefore('?').trim()
                val decoded = percentDecodeUrlSegment(rawSlug).trim()
                if (decoded.isNotEmpty()) out.add(decoded)
            }
        }
        val clean = cleanNewspaperGameTitle(focus.displayTitle).replace(Regex("\\s+"), " ").trim()
        if (clean.isNotEmpty()) {
            val base = clean.replace(' ', '_')
            out.add("${base}_(video_game)")
            out.add("${base}_(${focus.releaseYear}_video_game)")
            out.add(base)
        }
        return out.toList().take(4)
    }
}
