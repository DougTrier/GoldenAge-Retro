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
import com.goldenageretro.launcher.catalog.MatchState
import com.goldenageretro.launcher.catalog.WikidataCatalog
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryChangeRead
import com.goldenageretro.persistence.LibraryChangeStamp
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
    val originalTitle: String? = null,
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
    val archiveReturnedCount: Int = 0,
    val totalArchiveMatches: Int = 0,
) {
    /** True strictly when raw archive paging cut off rows (ASTRA-RELEASE-011: independent of mixed/grouped cards). */
    val archiveTruncated: Boolean get() = totalArchiveMatches > archiveReturnedCount && archiveReturnedCount > 0
}

/** Explicit status for online historical lookups so failure, offline, and true emptiness never collapse. */
internal enum class OnlineFetchStatus {
    NOT_REQUESTED,
    PENDING,
    OFFLINE_DISABLED,
    LOADED,
    EMPTY_VERIFIED,
    FAILED,
}

/**
 * Pure, order-independent local-library ownership resolver (ASTRA-FINAL-003 / INV-926).
 * Preserves all local candidates sharing `(platformId, normalizedTitle)` and refuses to bind an
 * actionable [LibraryGamePreview] whenever two local ROMs or two regional archive entries are
 * ambiguous without explicit region evidence.
 */
internal object LocalOwnershipMatcher {
    private val GROUP_RE = Regex("""\(([^)]+)\)|\[([^\]]+)\]""")
    private val TOKEN_SPLIT_RE = Regex("""[,/+&]""")
    private val YEAR_GROUP_RE = Regex("""^(?:19|20)(?:\d\d(?:-\d\d(?:-\d\d)?)?|\dx|xx)$""", RegexOption.IGNORE_CASE)
    private val WHOLE_GROUP_NON_REGION_RE = Regex(
        """^(?:t[+-].*|cgb\s*\+\s*sgb\s+enhanced|(?:disc|disk|part|tape)\s*\d+\s+of\s+\d+|""" +
            """(?:sgb|dsi)\s+enhanced|(?:gb|cgb)\s+compatible|virtual\s+console|switch\s+online|""" +
            """nintendo\s+power)$""",
        RegexOption.IGNORE_CASE,
    )
    private val GOODTOOLS_COMBO_RE = Regex("""^(?:jue|jeu|uje|uej|eju|euj|ju|uj|je|ej|ue)$""", RegexOption.IGNORE_CASE)
    private val ALT_OR_REV_RE = Regex(
        """[\(\[]\s*(?:Rev[\s.\-_A-Z0-9]|Beta|Proto|Demo|Sample|Alt|Unl|Hack|Virtual\s+Console|Switch\s+Online)""",
        RegexOption.IGNORE_CASE,
    )

    // ISO 639-1 language tags (and common locale variants) used in No-Intro / Redump / TOSEC ROM names
    // such as `(En,Fr,De,Es,It,Ru)` or `(En,Ru)`. Disambiguated BEFORE country aliases (ASTRA-RELEASE-015).
    private val ISO_LANGUAGE_TOKENS = setOf(
        "en", "ja", "fr", "de", "es", "it", "pt", "nl", "sv", "no", "da", "fi", "ko", "zh", "ru",
        "pl", "cs", "hu", "el", "tr", "ar", "he", "th", "vi", "uk", "ro", "sk", "hr", "bg", "ca",
        "id", "ms", "hi", "fa", "sr", "sl", "et", "lv", "lt", "is", "af", "eu", "gl", "cy", "ga",
        "mk", "sq", "be", "kk", "uz", "az", "hy", "ka", "mn", "km", "lo", "my", "si", "ta", "te",
        "kn", "ml", "mr", "gu", "pa", "bn", "ur", "ne", "tl", "nb", "nn",
        "en-us", "en-gb", "en-au", "en-ca", "pt-br", "pt-pt", "es-mx", "es-es", "es-xl",
        "fr-ca", "fr-fr", "zh-hans", "zh-hant", "zh-cn", "zh-tw", "zh-hk", "sr-latn", "sr-cyrl",
    )

    // Two-letter codes that as a standalone single token `(UK)` / `(EU)` mean territory, not language.
    private val STANDALONE_REGION_TWO_LETTER = setOf("eu", "uk")

    private val NON_REGION_TAG_RE = Regex(
        """^(?:(?:rev|beta|proto|demo|sample|alt)(?:\b.*|\d+[a-z0-9._-]*)|""" +
            """prg\s*\d+|v\d+.*|ver\.?\s*\d+.*|r\d+|m\d+|""" +
            """unl|unlicensed|aftermarket|homebrew|pirate|hack(?:\b.*|\d*)|debug|promo|kiosk|bios|program|""" +
            """virtual\s+console|switch\s+online|nintendo\s+power|np|satellaview|lodgenet|pd|ntsc|""" +
            """competition.*|mini|classic|arcade|cgb|sgb|cgb\s*\+\s*sgb\s+enhanced|sgb\s+enhanced|""" +
            """gb\s+compatible|cgb\s+compatible|dsi\s+enhanced|""" +
            """rumble\s+version|bonus\s+disc|special\s+edition|collector'?s\s+edition|limited\s+edition|""" +
            """director'?s\s+cut|deluxe|enhanced|remastered|remake|color|monochrome|""" +
            """disc\s*\d+(?:\s+of\s+\d+)?|disk\s*\d+(?:\s+of\s+\d+)?|side\s*[a-z\d]+|""" +
            """tape\s*\d+(?:\s+of\s+\d+)?|part\s*\d+(?:\s+of\s+\d+)?|track\s*\d+|vol\.?\s*\d+|""" +
            """(?:19|20)(?:\d\d(?:-\d\d(?:-\d\d)?)?|\dx|xx)|""" +
            """[a-z]{2,5}-\d{3,6}|\d+|8-bit|16-bit|32-bit|64-bit|cd|dvd|umd|fds|msu-1|""" +
            """!|b\d*|a\d*|c\d*|h\d*|o\d*|f\d*|p\d*|t\d*|t[+-].*)$""",
        RegexOption.IGNORE_CASE,
    )

    private fun splitGroupTokens(rawGroup: String): List<String> {
        val trimmed = rawGroup.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (WHOLE_GROUP_NON_REGION_RE.matches(trimmed)) return listOf(trimmed)
        return TOKEN_SPLIT_RE.split(trimmed).map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun expandRegionTokens(token: String): List<String>? {
        val lower = token.trim().lowercase()
        mapRegionToken(lower)?.let { return listOf(it) }
        if (GOODTOOLS_COMBO_RE.matches(lower)) {
            return lower.mapNotNull { ch ->
                when (ch) {
                    'j' -> "JP"
                    'u' -> "NA"
                    'e' -> "EU"
                    else -> null
                }
            }.distinct()
        }
        return null
    }

    private fun isLanguageOnlyGroup(parts: List<String>): Boolean {
        if (parts.isEmpty()) return false
        if (parts.size >= 2) return parts.all { it.lowercase() in ISO_LANGUAGE_TOKENS }
        val single = parts[0].lowercase()
        return single in ISO_LANGUAGE_TOKENS && single !in STANDALONE_REGION_TWO_LETTER
    }

    private fun mapRegionToken(token: String): String? = when (token.trim().lowercase()) {
        "usa", "us", "u", "ntsc-u", "north america", "united states", "canada" -> "NA"
        "japan", "jpn", "jp", "j", "ntsc-j" -> "JP"
        "europe", "eur", "eu", "e", "pal", "uk", "united kingdom", "great britain", "england",
        "france", "germany", "spain", "italy", "netherlands", "holland", "sweden", "norway",
        "denmark", "finland", "poland", "portugal", "belgium", "switzerland", "austria", "ireland",
        "greece", "scandinavia", "czech", "czech republic", "czechia", "hungary", "romania",
        "slovakia", "slovenia", "croatia", "bulgaria", "lithuania", "latvia", "estonia", "iceland",
        "luxembourg", "malta", "cyprus", "serbia", "bosnia", "albania", "macedonia", "montenegro",
        "moldova" -> "EU"
        "australia", "au", "new zealand", "nz", "oceania" -> "AU"
        "korea", "south korea", "kr" -> "KR"
        "brazil", "br", "pal-m" -> "BR"
        "china", "cn" -> "CN"
        "taiwan", "tw" -> "TW"
        "hong kong", "hk" -> "HK"
        "macau", "macao" -> "MO"
        "asia", "southeast asia", "asia-pacific" -> "AS"
        "singapore" -> "SG"
        "malaysia" -> "MY"
        "thailand" -> "TH"
        "vietnam" -> "VN"
        "philippines" -> "PH"
        "indonesia" -> "ID"
        "mexico", "mx" -> "MX"
        "colombia" -> "CO"
        "peru" -> "PE"
        "latin america", "latam", "south america", "central america", "argentina", "chile",
        "venezuela", "ecuador", "uruguay", "paraguay", "bolivia", "costa rica", "panama",
        "puerto rico", "dominican republic", "guatemala", "honduras", "el salvador", "nicaragua",
        "cuba", "jamaica" -> "LATAM"
        "russia", "russian federation" -> "RU"
        "ukraine" -> "UA"
        "belarus" -> "BY"
        "turkey", "turkiye" -> "TR"
        "israel", "il" -> "IL"
        "india" -> "IN"
        "pakistan" -> "PK"
        "bangladesh" -> "BD"
        "sri lanka" -> "LK"
        "myanmar" -> "MM"
        "cambodia" -> "KH"
        "laos" -> "LA"
        "brunei" -> "BN"
        "mongolia" -> "MN"
        "kazakhstan" -> "KZ"
        "egypt" -> "EG"
        "saudi arabia" -> "SA"
        "uae", "united arab emirates" -> "AE"
        "qatar" -> "QA"
        "kuwait" -> "KW"
        "bahrain" -> "BH"
        "oman" -> "OM"
        "jordan" -> "JO"
        "lebanon" -> "LB"
        "middle east" -> "ME"
        "south africa", "za" -> "ZA"
        "nigeria" -> "NG"
        "kenya" -> "KE"
        "morocco" -> "MA"
        "export", "unknown", "other" -> "OTHER_GEO"
        "world", "worldwide", "global", "w" -> "WORLD"
        else -> null
    }

    /**
     * Extracts all explicit territory tags from a ROM filename/title (`ASTRA-RELEASE-001`, `010`, `015`).
     * - Recognizes ISO language-only groups (e.g. `(En,Fr,De,Es,It,Ru)`, `(En,Ru)`) BEFORE country maps so
     *   language lists never create false territory restrictions.
     * - Recognizes non-region metadata groups (`(Rev 1)`, `(Beta)`, `(Disc 1)`, `(1989)`) as untagged.
     * - Preserves every recognized territory token AND emits explicit `"OTHER_GEO"` for unrecognized
     *   standalone or combined parenthetical territory tags (e.g. `(Singapore)` -> `{"SG"}`,
     *   `(Atlantis)` -> `{"OTHER_GEO"}`, `(USA, UnknownPlace)` -> `{"NA", "OTHER_GEO"}`) so an unrecognized
     *   country tag NEVER decays to empty and falls through to an untagged foreign edition.
     */
    fun extractExplicitRegions(title: String?): Set<String> =
        extractExplicitRegionsInternal(title, excludedParenGroups = emptySet())

    /**
     * Extracts explicit ROM territory tags while ignoring parenthetical groups that literally belong
     * to the matched canonical archive title (e.g. `Klax (Mindscape)` or `Space Invaders (1994)`).
     */
    fun extractExplicitRegionsExcludingCanonical(title: String?, canonicalTitle: String?): Set<String> {
        if (title.isNullOrBlank()) return emptySet()
        val canonicalGroups = if (canonicalTitle.isNullOrBlank()) {
            emptySet()
        } else {
            GROUP_RE.findAll(canonicalTitle)
                .mapNotNull { it.groups[1]?.value ?: it.groups[2]?.value }
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .toSet()
        }
        return extractExplicitRegionsInternal(title, excludedParenGroups = canonicalGroups)
    }

    private fun tosecPublisherGroupRanges(title: String): Set<IntRange> {
        val matches = GROUP_RE.findAll(title).toList()
        if (matches.size < 2) return emptySet()
        val out = HashSet<IntRange>()
        for (i in 0 until matches.lastIndex) {
            val prev = matches[i]
            val next = matches[i + 1]
            val prevVal = prev.groups[1]?.value?.trim() ?: continue
            val nextVal = next.groups[1]?.value?.trim() ?: continue
            if (!YEAR_GROUP_RE.matches(prevVal)) continue
            val between = title.substring(prev.range.last + 1, next.range.first)
            if (between.isNotEmpty()) continue
            val nextParts = splitGroupTokens(nextVal)
            if (nextParts.isEmpty() || EDITION_TAG.containsMatchIn(nextVal)) continue
            val isKnownMeta = isLanguageOnlyGroup(nextParts) ||
                nextParts.all { NON_REGION_TAG_RE.matches(it) } ||
                nextParts.any { expandRegionTokens(it) != null }
            if (!isKnownMeta) out.add(next.range)
        }
        return out
    }

    private fun extractExplicitRegionsInternal(
        title: String?,
        excludedParenGroups: Set<String>,
    ): Set<String> {
        if (title.isNullOrBlank()) return emptySet()
        val found = LinkedHashSet<String>()
        val tosecPublishers = tosecPublisherGroupRanges(title)
        for (match in GROUP_RE.findAll(title)) {
            val isParen = match.groups[1] != null
            val rawGroup = match.groups[1]?.value ?: match.groups[2]?.value ?: continue
            val trimmed = rawGroup.trim()
            if (trimmed.isEmpty()) continue
            if (match.range in tosecPublishers) continue
            if (isParen && trimmed.lowercase() in excludedParenGroups) continue
            if (EDITION_TAG.containsMatchIn(trimmed)) continue
            val parts = splitGroupTokens(trimmed)
            if (parts.isEmpty()) continue
            if (isLanguageOnlyGroup(parts)) continue
            if (parts.all { NON_REGION_TAG_RE.matches(it) }) continue
            val mapped = parts.map(::expandRegionTokens)
            if (mapped.any { it != null }) {
                for (i in parts.indices) {
                    val codes = mapped[i]
                    val part = parts[i]
                    if (codes != null) {
                        found.addAll(codes)
                    } else if (!NON_REGION_TAG_RE.matches(part) && part.lowercase() !in ISO_LANGUAGE_TOKENS) {
                        found.add("OTHER_GEO")
                    }
                }
            } else if (isParen && match.range.first > 0 && !containsNonLatinCjk(trimmed)) {
                val hasGeoCandidate = parts.any { p ->
                    !NON_REGION_TAG_RE.matches(p) &&
                        p.lowercase() !in ISO_LANGUAGE_TOKENS &&
                        p.any(Char::isLetter)
                }
                if (hasGeoCandidate) {
                    found.add("OTHER_GEO")
                }
            }
        }
        return found
    }

    // Only remove recognized file metadata. An edition name in parentheses is still part of the title.
    fun stripRomTags(label: String, keepYearParens: Boolean = false): String {
        val tosecPublishers = tosecPublisherGroupRanges(label)
        return GROUP_RE.replace(label) { match ->
            val isParen = match.groups[1] != null
            val group = match.groups[1]?.value ?: match.groups[2]?.value.orEmpty()
            val trimmed = group.trim()
            if (trimmed.isEmpty()) return@replace match.value
            if (match.range in tosecPublishers) return@replace " "
            if (keepYearParens && isParen && YEAR_GROUP_RE.matches(trimmed)) return@replace match.value
            if (EDITION_TAG.containsMatchIn(trimmed)) return@replace match.value
            val parts = splitGroupTokens(trimmed)
            when {
                parts.isEmpty() -> match.value
                isLanguageOnlyGroup(parts) -> " "
                parts.all { expandRegionTokens(it) != null || NON_REGION_TAG_RE.matches(it) ||
                    it.lowercase() in ISO_LANGUAGE_TOKENS } -> " "
                else -> match.value
            }
        }.trim()
    }

    private val EDITION_TAG = Regex(
        """(?i)\b(?:edition|remake|remastered|deluxe|director'?s\s+cut|special|bonus\s+disc|rumble\s+version)\b""",
    )

    fun extractExplicitRegion(title: String?): String? {
        val regions = extractExplicitRegions(title)
        return when {
            regions.size == 1 -> regions.single()
            "WORLD" in regions -> "WORLD"
            else -> null
        }
    }

    private fun candidateMatchesRegion(
        candidate: LibraryGamePreview,
        normalizedRecordRegion: String,
        canonicalTitle: String?,
    ): Boolean {
        val regions = extractExplicitRegionsExcludingCanonical(candidate.title, canonicalTitle)
        if (regions.isEmpty()) return false
        return "WORLD" in regions || normalizedRecordRegion in regions
    }

    private fun candidateConflictsWithRegion(
        candidate: LibraryGamePreview,
        normalizedRecordRegion: String,
        canonicalTitle: String?,
    ): Boolean {
        val regions = extractExplicitRegionsExcludingCanonical(candidate.title, canonicalTitle)
        if (regions.isEmpty() || "WORLD" in regions) return false
        return normalizedRecordRegion !in regions
    }

    private fun pickCanonicalSameRegionCandidate(matches: List<LibraryGamePreview>): LibraryGamePreview =
        matches.minWith(
            compareBy<LibraryGamePreview> { ALT_OR_REV_RE.containsMatchIn(it.title.orEmpty()) }
                .thenBy { it.title.orEmpty().lowercase() }
                .thenBy { it.gameId.toString() },
        )

    fun groupByPlatformAndTitle(
        localGames: List<LibraryGamePreview>,
    ): Map<Pair<String, String>, List<LibraryGamePreview>> {
        val grouped = HashMap<Pair<String, String>, MutableList<LibraryGamePreview>>()
        for (g in localGames) {
            if (g.unavailable) continue
            val t = g.title?.takeIf { it.isNotBlank() } ?: continue
            val p = g.platformId?.let(SearchLibrary::canonicalSystem) ?: continue
            val plain = normalizedMatchTitle(t)
            if (plain.length >= 2) {
                grouped.getOrPut(p to plain) { mutableListOf() }.add(g)
            }
        }
        return grouped
    }

    /**
     * Resolves a unique local game for a historical record, or `null` if missing or ambiguous (D02 / CFC-002).
     * - Always rejects explicit territory mismatches BEFORE any single-candidate shortcut.
     * - Treats multiple same-region dumps (e.g. `(USA)` + `(USA) (Rev 1)`) deterministically as owned.
     * - Keeps untagged ROMs non-actionable whenever the archive title spans multiple regions.
     * - Changing the order of [candidates] or regional archive rows never changes the result.
     */
    fun resolveUnambiguousOwner(
        candidates: List<LibraryGamePreview>,
        recordRegion: String?,
        distinctRegionsForTitle: Set<String>,
        canonicalTitle: String? = null,
    ): LibraryGamePreview? {
        if (candidates.isEmpty()) return null
        val normalizedRecordRegion = recordRegion?.takeIf { it != "UNSPECIFIED" }
        val nonBlankDistinctRegions = distinctRegionsForTitle.filter { it != "UNSPECIFIED" }.toSet()
        val multipleRegions = nonBlankDistinctRegions.size > 1

        // D02: Reject any candidate whose explicit territory tag contradicts the archive row FIRST.
        val compatible = if (normalizedRecordRegion != null) {
            candidates.filterNot { candidateConflictsWithRegion(it, normalizedRecordRegion, canonicalTitle) }
        } else {
            candidates
        }
        if (compatible.isEmpty()) return null

        // CFC-002: Explicit matching territory candidates (including same-region revisions and (World) dumps)
        // resolve deterministically without cancelling each other out.
        if (normalizedRecordRegion != null) {
            val exactRegionMatches = compatible.filter {
                candidateMatchesRegion(it, normalizedRecordRegion, canonicalTitle)
            }
            if (exactRegionMatches.isNotEmpty()) {
                return pickCanonicalSameRegionCandidate(exactRegionMatches)
            }
        }

        // Untagged fallback: bind ONLY when there is a single compatible candidate AND the title is single-region.
        if (compatible.size == 1 && !multipleRegions) {
            return compatible.single()
        }
        return null
    }
}

/** Pure local-date index decision separating full-index rebuild from filtered fallback derivation (D04). */
internal enum class LocalIndexAction {
    USE_PERSISTED_INDEX,
    REBUILD_SHARED_INDEX,
    DERIVE_FILTERED_FALLBACK,
}

internal fun decideLocalDateIndexAction(
    snapshotOk: Boolean,
    canonicalFilter: String?,
    existingStamp: String?,
    expectedStamp: String,
    nowMs: Long,
    lastIncompleteRebuildMs: Long,
    incompleteCooldownMs: Long,
): LocalIndexAction {
    if (!snapshotOk) return LocalIndexAction.USE_PERSISTED_INDEX
    if (existingStamp == expectedStamp) return LocalIndexAction.USE_PERSISTED_INDEX
    if (canonicalFilter != null) return LocalIndexAction.DERIVE_FILTERED_FALLBACK
    val cooldownClear = existingStamp == null || (nowMs - lastIncompleteRebuildMs) >= incompleteCooldownMs
    return if (cooldownClear) LocalIndexAction.REBUILD_SHARED_INDEX else LocalIndexAction.USE_PERSISTED_INDEX
}

private val FOUR_DIGIT_YEAR = Regex("""\b(19[5-9]\d|20\d\d|21\d\d)\b""")
private val PAREN_YEAR = Regex("""[({\[]\s*(19[5-9]\d|20\d\d|21\d\d)\s*[)}\]]""")
private val ISO_YEAR_MONTH = Regex("""^(19[5-9]\d|20\d\d|21\d\d)[-/]?([01]\d)""")
private val ROM_EXTENSION_RE = Regex(
    """\.(?:nes|fds|sfc|smc|n64|z64|v64|gb|gbc|gba|nds|3ds|cia|cci|nsp|xci|rvz|gcm|iso|xiso|wbfs|wua|wud|wux|""" +
        """chd|cso|pbp|bin|cue|img|mdf|gdi|cdi|nrg|m3u|md|gen|smd|sms|gg|sg|pce|col|a26|a52|a78|lnx|j64|z80|""" +
        """tap|tzx|dsk|adf|ps3folder|vpk|pkg|swf|dosz|scummvm|p8|tic|zip|7z|rar)$""",
    RegexOption.IGNORE_CASE,
)
private val DIACRITICS_RE = Regex("""\p{InCombiningDiacriticalMarks}+""")

private val MATCH_SEPARATOR = Regex("""[^\p{L}\p{N}]+""")

/** Remove filename metadata before deriving either the database index or the stricter action key. */
internal fun historicalTitleLabel(raw: String, keepYearParens: Boolean = false): String {
    val label = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC).replace(ROM_EXTENSION_RE, "")
    return LocalOwnershipMatcher.stripRomTags(label, keepYearParens = keepYearParens)
}

/** Mirror the importer's edition_identity_key. Recompose kana before removing separators. */
internal fun normalizedMatchTitle(raw: String): String {
    val decomposed = Normalizer.normalize(historicalTitleLabel(raw), Normalizer.Form.NFD)
    return Normalizer.normalize(decomposed.replace(DIACRITICS_RE, ""), Normalizer.Form.NFC)
        .lowercase().replace("+", " plus ").replace("&", " and ").replace("★", " star ")
        .replace(MATCH_SEPARATOR, " ").trim()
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
 * Reuses GoldenAge Retro's existing offline-first [CatalogCache], [FrontEndMedia],
 * [GameEdits], scraped details, and on-demand [WikidataCatalog] (INV-28: never contacts Wikidata
 * without explicit user action).
 */
internal object TimeMachineCatalogQuery {

    private data class CachedLibrarySnapshot(
        val stamp: LibraryChangeStamp?,
        val platformScope: String?,
        val games: List<LibraryGamePreview>,
        val byId: Map<String, LibraryGamePreview>,
        val byPlatformAndTitle: Map<Pair<String, String>, List<LibraryGamePreview>>,
        val signature: String,
    )

    @Volatile private var cachedFullLibrary: CachedLibrarySnapshot? = null
    @Volatile private var cachedFilteredLibrary: CachedLibrarySnapshot? = null

    internal fun clearLibraryCacheForTesting() {
        cachedFullLibrary = null
        cachedFilteredLibrary = null
    }

    private suspend fun loadLibrarySnapshot(
        app: Context,
        canonicalFilter: String?,
    ): Pair<Result<CachedLibrarySnapshot?>, Boolean> {
        val stamp = runCatching {
            (LibraryShelf.open(app).changeStamp() as? LibraryChangeRead.Current)?.stamp
        }.getOrNull()
        if (stamp != null) {
            cachedFullLibrary?.takeIf { it.stamp == stamp }?.let { return Result.success(it) to true }
            if (canonicalFilter != null) {
                cachedFilteredLibrary
                    ?.takeIf { it.stamp == stamp && it.platformScope == canonicalFilter }
                    ?.let { return Result.success(it) to true }
            }
        }
        val read = runCatching { LibraryShelf.every(app, LibraryBrowseScope.SOURCE_ALL, canonicalFilter) }
        if (read.isFailure) {
            val err = read.exceptionOrNull() ?: IllegalStateException()
            return Result.failure<CachedLibrarySnapshot?>(err) to false
        }
        val games = read.getOrDefault(emptyList())
        val byId = HashMap<String, LibraryGamePreview>(games.size)
        for (g in games) byId[g.gameId.toString()] = g
        val grouped = LocalOwnershipMatcher.groupByPlatformAndTitle(games)
        val sig = computeLibrarySignature(games)
        val effective = CachedLibrarySnapshot(stamp, canonicalFilter, games, byId, grouped, sig)
        if (stamp != null) {
            if (canonicalFilter == null) cachedFullLibrary = effective else cachedFilteredLibrary = effective
        }
        return Result.success(effective) to false
    }

    private fun sortMatches(values: Collection<TemporalGameMatch>): List<TemporalGameMatch> = values.sortedWith(
        compareByDescending<TemporalGameMatch> { it.inLibrary }
            .thenBy { it.yearOnlyPrecision }
            .thenBy { containsNonLatinCjk(it.title) }
            .thenBy { if (it.region == "NA" || it.region == "WORLD" || it.region == "EU") 0 else 1 }
            .thenBy { it.releaseYear }
            .thenBy { it.title.lowercase() },
    )

    suspend fun queryOffline(
        context: Context,
        journeyId: Long,
        destination: TemporalDate,
        precision: TemporalPrecision,
        platformFilter: String?,
        onlineMonthlyAllowed: Boolean = false,
        cacheLimitMb: Int = 100,
        onOfflineReady: ((TemporalQueryResult) -> Unit)? = null,
    ): TemporalQueryResult = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val cache = CatalogCache(app)
        val canonicalFilter = platformFilter?.let(SearchLibrary::canonicalSystem)
        val platformsToRead = if (canonicalFilter != null) listOf(canonicalFilter) else WikidataCatalog.PLATFORMS.keys.toList()
        val matches = LinkedHashMap<String, TemporalGameMatch>()
        var cachedCount = 0

        // 1. Load local library snapshot via LibraryChangeStamp cache (UNI-013: avoids repeated full scans).
        val (snapRead, _) = loadLibrarySnapshot(app, canonicalFilter)
        val snap = snapRead.getOrNull()
        val localGames = snap?.games.orEmpty()
        val localById = snap?.byId.orEmpty()
        val localByPlatformAndTitle = snap?.byPlatformAndTitle.orEmpty()

        // 2. Query bundled offline multi-source Historical Archive (GPS, MADB, GameDB, Wikidata; INV-923..938)
        val queryMonth = if (precision == TemporalPrecision.MONTH || precision == TemporalPrecision.DAY) {
            destination.month
        } else null
        val archivePlatformTitles = HashSet<String>()
        val boundLocalGameIds = HashSet<java.util.UUID>()
        val (archiveReturnedCount, totalArchiveMatches) = mergeOfflineHistoricalArchive(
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

        // 3. Check stamp against LibraryChangeStamp + scraped dir; derive filtered fallback if absent/stale (D04).
        val sqlIndex = TimeMachineSqlIndex(app)
        val scrapedSig = computeScrapedDirSignature(app)
        val fallbackSig = if (canonicalFilter == null) {
            "sig:${snap?.signature ?: computeLibrarySignature(localGames)}"
        } else {
            "filtered"
        }
        val stampToken = snap?.stamp?.let { "change:${it.hashCode()}" } ?: fallbackSig
        val stamp = "v5:$stampToken:$scrapedSig"
        val existingStamp = sqlIndex.readStamp()
        val nowMs = System.currentTimeMillis()
        val indexAction = decideLocalDateIndexAction(
            snapshotOk = snapRead.isSuccess,
            canonicalFilter = canonicalFilter,
            existingStamp = existingStamp,
            expectedStamp = stamp,
            nowMs = nowMs,
            lastIncompleteRebuildMs = lastIncompleteRebuildMs,
            incompleteCooldownMs = INCOMPLETE_REBUILD_COOLDOWN_MS,
        )
        val indexedMatches: List<IndexedLocalGameDate> = when (indexAction) {
            LocalIndexAction.REBUILD_SHARED_INDEX -> {
                val built = rebuildLocalDateIndex(app, sqlIndex, localGames, stamp, nowMs, persistToIndex = true)
                sqlIndex.queryLocalDates(
                    year = destination.year,
                    month = queryMonth,
                    decadeOnly = precision == TemporalPrecision.DECADE,
                    platformFilter = canonicalFilter,
                ).ifEmpty {
                    built.filter { row ->
                        releaseYearMatchesDestination(row.releaseYear, destination, precision) &&
                            (queryMonth == null || row.releaseMonth == null || row.releaseMonth == queryMonth) &&
                            (canonicalFilter == null || row.platformId == canonicalFilter)
                    }
                }
            }
            LocalIndexAction.DERIVE_FILTERED_FALLBACK -> {
                val derived = rebuildLocalDateIndex(app, sqlIndex, localGames, stamp, nowMs, persistToIndex = false)
                derived.filter { row ->
                    releaseYearMatchesDestination(row.releaseYear, destination, precision) &&
                        (queryMonth == null || row.releaseMonth == null || row.releaseMonth == queryMonth) &&
                        (canonicalFilter == null || row.platformId == canonicalFilter)
                }
            }
            LocalIndexAction.USE_PERSISTED_INDEX -> sqlIndex.queryLocalDates(
                year = destination.year,
                month = queryMonth,
                decadeOnly = precision == TemporalPrecision.DECADE,
                platformFilter = canonicalFilter,
            )
        }
        for (row in indexedMatches) {
            // Never show removed, renamed, or unavailable library entries as IN LIBRARY.
            val liveLocal = localById[row.gameId]?.takeIf { !it.unavailable } ?: continue
            val liveTitle = liveLocal.title?.takeIf { it.isNotBlank() } ?: row.title
            val livePlatform = liveLocal.platformId?.let(SearchLibrary::canonicalSystem) ?: row.platformId
            if (canonicalFilter != null && livePlatform != canonicalFilter) continue
            val key = "$livePlatform::${normalizedMatchTitle(liveTitle)}::${liveLocal.gameId}"
            val alreadyRepresented = matches.values.any { it.localGame?.gameId == liveLocal.gameId }
            if (!alreadyRepresented) {
                val exactMonth = row.releaseMonth != null && row.releaseMonth == destination.month
                val isMonthScoped = precision == TemporalPrecision.MONTH || precision == TemporalPrecision.DAY
                val localDisplay = if (containsNonLatinCjk(liveTitle)) {
                    historicalGameTitle(historicalTitleLabel(liveTitle))
                } else liveTitle
                matches[key] = TemporalGameMatch(
                    id = "local:${row.gameId}",
                    title = localDisplay,
                    originalTitle = liveTitle.takeIf { it != localDisplay && containsNonLatinCjk(it) },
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

        val readError = if (snapRead.isFailure) {
            "Could not read local library right now; showing cached catalogs only."
        } else null

        // ASTRA-FINAL-006: Publish completed offline/local snapshot BEFORE awaiting optional online enrichment!
        val wantsMonthly = precision == TemporalPrecision.MONTH || precision == TemporalPrecision.DAY
        if (wantsMonthly && onlineMonthlyAllowed && onOfflineReady != null) {
            onOfflineReady(
                TemporalQueryResult(
                    journeyId = journeyId,
                    destination = destination,
                    precision = precision,
                    platformFilter = platformFilter,
                    items = sortMatches(matches.values),
                    cachedPlatformsRead = cachedCount,
                    localGamesScanned = localGames.size,
                    loading = false,
                    error = readError,
                    onlineMonthlyStatus = OnlineFetchStatus.PENDING,
                    archiveReturnedCount = archiveReturnedCount,
                    totalArchiveMatches = totalArchiveMatches,
                ),
            )
        }

        // 4. Merge exact month-by-month verified game releases from Wikipedia ONLY for Month/Day precision.
        var onlineStatus = OnlineFetchStatus.NOT_REQUESTED
        if (wantsMonthly) {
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

        TemporalQueryResult(
            journeyId = journeyId,
            destination = destination,
            precision = precision,
            platformFilter = platformFilter,
            items = sortMatches(matches.values),
            cachedPlatformsRead = cachedCount,
            localGamesScanned = localGames.size,
            loading = false,
            error = readError,
            onlineMonthlyStatus = onlineStatus,
            archiveReturnedCount = archiveReturnedCount,
            totalArchiveMatches = totalArchiveMatches,
        )
    }

    private suspend fun mergeOfflineHistoricalArchive(
        app: Context,
        destination: TemporalDate,
        queryMonth: Int?,
        precision: TemporalPrecision,
        platformFilter: String?,
        localByPlatformAndTitle: Map<Pair<String, String>, List<LibraryGamePreview>>,
        matches: MutableMap<String, TemporalGameMatch>,
        archivePlatformTitles: MutableSet<String>,
        boundLocalGameIds: MutableSet<java.util.UUID>,
    ): Pair<Int, Int> {
        currentCoroutineContext().ensureActive()
        val store = HistoricalArchiveStore(app)
        val page = runCatching {
            store.queryGamesPage(
                year = destination.year,
                month = queryMonth,
                decadeOnly = precision == TemporalPrecision.DECADE,
                platformFilter = platformFilter,
                limit = 220,
            )
        }.getOrDefault(HistoricalArchiveStore.ArchiveGamesPage(emptyList(), 0))
        val records = page.records
        val isMonthScoped = precision == TemporalPrecision.MONTH || precision == TemporalPrecision.DAY
        // CFC-002: Query ALL verified regions per archive entity directly from SQLite (using idx_rel_entity)
        // so regional ambiguity is identical in Month view, Year view, Decade view, and filtered views!
        val archiveRegionsByEntity = runCatching {
            store.queryEntityRegions(records.mapTo(HashSet()) { it.entityId })
        }.getOrDefault(emptyMap())
        val regionsByTitle = HashMap<Pair<String, String>, MutableSet<String>>()
        for (rec in records) {
            val plat = rec.platformId ?: continue
            val plain = normalizedMatchTitle(rec.title)
            if (plain.length >= 2) {
                val bucket = regionsByTitle.getOrPut(plat to plain) { mutableSetOf() }
                bucket.add(rec.region)
                archiveRegionsByEntity[rec.entityId]?.let(bucket::addAll)
            }
        }
        for (rec in records) {
            val plat = rec.platformId ?: continue
            val plainTitle = normalizedMatchTitle(rec.title)
            if (plainTitle.length < 2) continue
            val platTitleKey = "$plat::$plainTitle"
            archivePlatformTitles += platTitleKey
            val candidates = localByPlatformAndTitle[plat to plainTitle].orEmpty()
            val candidateLocal = LocalOwnershipMatcher.resolveUnambiguousOwner(
                candidates = candidates,
                recordRegion = rec.region,
                distinctRegionsForTitle = regionsByTitle[plat to plainTitle].orEmpty(),
                canonicalTitle = rec.title,
            )
            val resolvedLocal = candidateLocal?.takeIf { boundLocalGameIds.add(it.gameId) }
            val state = if (resolvedLocal != null) MatchState.InLibrary else MatchState.NotInLibrary
            val exactMonthMatch = rec.month != null && queryMonth != null && rec.month == queryMonth
            val key = "$platTitleKey::${rec.region}"
            val qid = if (rec.primaryProviderId == "wikidata") rec.primaryRecordId.substringBefore('#') else null
            val displayTitle = rec.readableTitle()
            val origTitle = rec.title.takeIf { it != displayTitle }
            matches.putIfAbsent(
                key,
                TemporalGameMatch(
                    id = "archive:${rec.releaseId}",
                    title = displayTitle,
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
                    originalTitle = origTitle,
                ),
            )
        }
        return records.size to page.totalCount
    }

    private suspend fun mergeCachedWikidata(
        cache: CatalogCache,
        platformsToRead: List<String>,
        destination: TemporalDate,
        precision: TemporalPrecision,
        localByPlatformAndTitle: Map<Pair<String, String>, List<LibraryGamePreview>>,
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
                // Strictly same-platform & unambiguous binding (ASTRA-FINAL-003).
                val resolvedLocal = LocalOwnershipMatcher.resolveUnambiguousOwner(
                    candidates = localByPlatformAndTitle[platformId to plainTitle].orEmpty(),
                    recordRegion = null,
                    distinctRegionsForTitle = emptySet(),
                )
                val state = if (resolvedLocal != null) MatchState.InLibrary else MatchState.NotInLibrary
                val wdDisplay = historicalGameTitle(release.title)
                matches[key] = TemporalGameMatch(
                    id = "wikidata:$platformId:${release.qid}:$plainTitle",
                    title = wdDisplay,
                    originalTitle = release.title.takeIf { it != wdDisplay && containsNonLatinCjk(it) },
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
        persistToIndex: Boolean,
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
        if (persistToIndex) {
            val completeSnapshot = searchSources != null && searchSources.unreadyIds.isEmpty()
            if (completeSnapshot) {
                sqlIndex.replaceLocalDates(stamp, built)
                lastIncompleteRebuildMs = 0L
            } else {
                lastIncompleteRebuildMs = nowMs
            }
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
        localByPlatformAndTitle: Map<Pair<String, String>, List<LibraryGamePreview>>,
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
            // Strictly same-platform & unambiguous binding (ASTRA-FINAL-003).
            val exactCandidates = chosenPlats.mapNotNull { p ->
                LocalOwnershipMatcher.resolveUnambiguousOwner(
                    candidates = localByPlatformAndTitle[p to plainTitle].orEmpty(),
                    recordRegion = null,
                    distinctRegionsForTitle = emptySet(),
                )
            }
            val exactInstalled = if (exactCandidates.size == 1) exactCandidates.single() else null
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
                val wikiDisplay = historicalGameTitle(rel.title)
                matches[key] = TemporalGameMatch(
                    id = "wiki:${destination.year}:${rel.month}:$primaryPlat:$plainTitle",
                    title = wikiDisplay,
                    originalTitle = rel.title.takeIf { it != wikiDisplay && containsNonLatinCjk(it) },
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
