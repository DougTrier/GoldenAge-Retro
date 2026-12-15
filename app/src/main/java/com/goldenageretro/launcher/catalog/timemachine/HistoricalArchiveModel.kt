/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import com.goldenageretro.security.http.HttpsTarget
import java.net.URLEncoder
import java.text.Normalizer
import java.time.YearMonth

/**
 * Canonical Historical Discovery Integrity Model and Permanent Invariants (`INV-923` through `INV-940`):
 *
 * - INV-923: Every published historical claim retains traceable provider, record ID, and provenance metadata.
 * - INV-924: Historical release dates preserve actual source precision (`EXACT_DAY`, `EXACT_MONTH`, `YEAR_ONLY`).
 * - INV-925: Historical date parsing never fabricates missing months, missing days, or invalid leap days.
 * - INV-926: Cross-platform title similarity never establishes local library ownership or enables game launch.
 * - INV-927: Incompatible date components from distinct release records are never merged into one date.
 * - INV-928: Regional release dates stay scoped to their verified region and never transfer across regions.
 * - INV-929: Shared source lineage (e.g. GPS and MADB sharing a JAN/GACN record) never inflates corroboration.
 * - INV-930: Equal-tier conflicting historical dates remain `DISPUTED` and are never resolved by majority vote.
 * - INV-931: Provider network, schema, timeout, or HTTP errors are never reported as verified empty history.
 * - INV-932: Stale historical query responses from superseded generations or journeys never overwrite newer state.
 * - INV-933: Cancelled historical provider requests never repopulate a cleared or retired cache.
 * - INV-934: Transient SQLite lock, busy, or storage-full errors never delete historical databases.
 * - INV-935: Bundled historical archives include only freely reusable metadata with packaged license notices.
 * - INV-936: Historical audiovisual references never scrape, download, or bypass external playback controls.
 * - INV-937: Historical discovery archives remain separate from and never modify user-owned library data.
 * - INV-938: Historical archive installs verify SHA-256 digest and SQLite integrity before replacing prior data.
 * - INV-939: Temporal destination ceilings revalidate against the current calendar date across timezone changes.
 * - INV-940: Modern upload or accession timestamps stay separate and are never presented as original release dates.
 */

internal enum class HistoricalCategory {
    GAME,
    HARDWARE,
    MUSIC,
    FILM_TV,
    PRINT,
    VIDEO_REF,
    ;

    companion object {
        fun parse(raw: String?): HistoricalCategory =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: GAME
    }
}

internal enum class HistoricalDatePrecision(val rank: Int, val label: String) {
    EXACT_DAY(4, "Exact day"),
    EXACT_MONTH(3, "Exact month"),
    YEAR_ONLY(2, "Year only"),
    QUARTER(2, "Quarter"),
    DATE_RANGE(1, "Date range"),
    APPROXIMATE(1, "Approximate"),
    DISPUTED(1, "Disputed"),
    UNKNOWN(0, "Unknown"),
    ;

    companion object {
        fun parse(raw: String?): HistoricalDatePrecision =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: UNKNOWN
    }
}

internal enum class HistoricalEvidenceTier(val rank: Int, val label: String) {
    A(5, "Tier A · Primary documentary"),
    B(4, "Tier B · Institutional archive"),
    C(3, "Tier C · Structured secondary"),
    D(2, "Tier D · Community supplemental"),
    E(1, "Tier E · Approximate / unverified"),
    ;

    companion object {
        fun parse(raw: String?): HistoricalEvidenceTier =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: E
    }
}

internal enum class HistoricalVerificationStatus(val publishable: Boolean, val badge: String) {
    VERIFIED_PRIMARY(true, "VERIFIED PRIMARY"),
    VERIFIED_CORROBORATED(true, "CORROBORATED"),
    SOURCED_SECONDARY(true, "SOURCED"),
    APPROXIMATE(true, "APPROXIMATE"),
    DISPUTED(true, "DISPUTED"),
    UNVERIFIED(false, "UNVERIFIED"),
    REJECTED(false, "REJECTED"),
    ;

    companion object {
        fun parse(raw: String?): HistoricalVerificationStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: UNVERIFIED
    }
}

internal enum class HistoricalConflictStatus {
    NONE,
    CONFLICT_HIGHER_TIER_PREFERRED,
    DISPUTED,
    ;

    companion object {
        fun parse(raw: String?): HistoricalConflictStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: NONE
    }
}

internal enum class ProviderOperationalState {
    PENDING,
    LOADING,
    LOADED,
    VERIFIED_EMPTY,
    PARTIAL_RESULTS,
    OFFLINE,
    RATE_LIMITED,
    TEMPORARILY_UNAVAILABLE,
    SCHEMA_INCOMPATIBLE,
    FAILED,
    CANCELLED,
    DISABLED,
}

internal data class HistoricalProviderMeta(
    val providerId: String,
    val name: String,
    val license: String,
    val attribution: String,
    val defaultTier: HistoricalEvidenceTier,
    val sourceUrl: String,
    val snapshotVersion: String,
    val sourceSha256: String,
    val retrievedUtc: String,
    val admissionStatus: String,
)

internal data class HistoricalEvidenceRecord(
    val evidenceId: Long,
    val releaseId: Long,
    val providerId: String,
    val providerName: String,
    val providerRecordId: String,
    val lineageGroup: String,
    val evidenceTier: HistoricalEvidenceTier,
    val assertedYear: Int?,
    val assertedMonth: Int?,
    val assertedDay: Int?,
    val assertedPrecision: HistoricalDatePrecision,
    val recordUrl: String?,
    val originalEvidenceUrl: String?,
    val license: String,
    val attribution: String,
)

internal data class HistoricalConflictRecord(
    val conflictId: Long,
    val entityId: Long,
    val platformId: String?,
    val region: String,
    val title: String,
    val providerA: String,
    val dateA: String,
    val tierA: HistoricalEvidenceTier,
    val providerB: String,
    val dateB: String,
    val tierB: HistoricalEvidenceTier,
    val resolutionPolicy: HistoricalConflictStatus,
)

internal data class HistoricalArchiveRecord(
    val releaseId: Long,
    val entityId: Long,
    val category: HistoricalCategory,
    val title: String,
    val originalTitle: String?,
    val originalLanguage: String?,
    val platformId: String?,
    val region: String,
    val edition: String?,
    val releaseType: String,
    val eventType: String,
    val year: Int,
    val month: Int?,
    val day: Int?,
    val datePrecision: HistoricalDatePrecision,
    val verificationStatus: HistoricalVerificationStatus,
    val evidenceTier: HistoricalEvidenceTier,
    val conflictStatus: HistoricalConflictStatus,
    val primaryProviderId: String,
    val primaryProviderName: String,
    val primaryRecordId: String,
    val primaryRecordUrl: String?,
    val evidenceUrl: String?,
    val lineageCount: Int,
    val publisher: String?,
    val developer: String?,
    val originalPrice: String?,
    val mediaUploadDate: String?,
    val license: String,
    val attribution: String,
    val contentFingerprint: String,
    val aliases: List<String> = emptyList(),
) {
    /** Readable English / source-attested Latin title for newspaper & list display (never fabricates translations). */
    fun readableTitle(): String = if (category == HistoricalCategory.GAME) {
        historicalGameTitle(title, aliases)
    } else readableHistoricalTitle(title, aliases)

    fun formattedDate(): String = when (datePrecision) {
        HistoricalDatePrecision.EXACT_DAY -> if (month != null && day != null) {
            "%04d-%02d-%02d".format(year, month, day)
        } else "$year"
        HistoricalDatePrecision.EXACT_MONTH -> if (month != null) {
            "%04d-%02d".format(year, month)
        } else "$year"
        HistoricalDatePrecision.APPROXIMATE -> "c. $year"
        HistoricalDatePrecision.DISPUTED -> "$year (disputed)"
        else -> "$year"
    }
}

/** Input candidate observation used by the pure conflict & corroboration evaluator. */
internal data class HistoricalObservation(
    val providerId: String,
    val providerRecordId: String,
    val lineageGroup: String,
    val tier: HistoricalEvidenceTier,
    val year: Int,
    val month: Int?,
    val day: Int?,
    val precision: HistoricalDatePrecision,
)

internal data class EvaluatedHistoricalClaim(
    val primary: HistoricalObservation,
    val verificationStatus: HistoricalVerificationStatus,
    val conflictStatus: HistoricalConflictStatus,
    val independentLineageCount: Int,
    val conflictingObservations: List<Pair<HistoricalObservation, HistoricalObservation>>,
)

internal object HistoricalIntegrityRules {
    const val MIN_HISTORICAL_YEAR = 1958
    private val NON_ALNUM_RE = Regex("[^a-z0-9\\u3040-\\u30ff\\u4e00-\\u9fff]+")
    private val DIACRITICS_RE = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val ALLOWED_RECORD_HOSTS = setOf(
        "www.wikidata.org",
        "gacn.jp",
        "mediaarts-db.artmuseums.go.jp",
        "jasonsperske.github.io",
        "musicbrainz.org",
        "commons.wikimedia.org",
        "en.wikipedia.org",
        "archive.gamehistory.org",
        "www.loc.gov",
        "id.ndl.go.jp",
    )

    /** Normalizes titles consistently with `scripts/build_historical_archive.py` (preserving Japanese kana voicing). */
    fun normalizeArchiveTitle(raw: String): String {
        val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC).trim().lowercase()
        val stripped = Normalizer.normalize(nfkc, Normalizer.Form.NFD).replace(DIACRITICS_RE, "")
        val nfc = Normalizer.normalize(stripped, Normalizer.Form.NFC)
        return nfc.replace(NON_ALNUM_RE, " ").trim().replace(Regex("\\s+"), " ")
    }

    /** Validates a historical calendar date strictly without fabricating missing fields (INV-925). */
    fun isValidHistoricalDate(
        year: Int,
        month: Int?,
        day: Int?,
        precision: HistoricalDatePrecision,
        maxYear: Int = TemporalDate.today().year + 1,
    ): Boolean {
        if (year !in MIN_HISTORICAL_YEAR..maxYear) return false
        return when (precision) {
            HistoricalDatePrecision.EXACT_DAY -> {
                if (month == null || day == null || month !in 1..12) return false
                val maxDay = YearMonth.of(year, month).lengthOfMonth()
                day in 1..maxDay
            }
            HistoricalDatePrecision.EXACT_MONTH -> month != null && month in 1..12 && day == null
            HistoricalDatePrecision.YEAR_ONLY,
            HistoricalDatePrecision.APPROXIMATE,
            HistoricalDatePrecision.QUARTER,
            HistoricalDatePrecision.DATE_RANGE,
            HistoricalDatePrecision.DISPUTED,
            -> month == null && day == null
            HistoricalDatePrecision.UNKNOWN -> false
        }
    }

    /** Returns true when two observations disagree on any shared date component. */
    fun datesConflict(a: HistoricalObservation, b: HistoricalObservation): Boolean {
        if (a.year != b.year) return true
        if (a.month != null && b.month != null && a.month != b.month) return true
        if (a.day != null && b.day != null && a.day != b.day) return true
        return false
    }

    /**
     * Evaluates multi-provider observations under the claim-specific Evidence Hierarchy (INV-929, INV-930):
     * - Deduplicates shared `lineageGroup` before counting corroboration.
     * - Prefers higher authority tier (A > B > C > D > E), NEVER majority vote.
     * - Marks equal-tier disagreements as `DISPUTED`.
     */
    fun evaluateObservations(observations: List<HistoricalObservation>): EvaluatedHistoricalClaim? {
        if (observations.isEmpty()) return null
        val byLineage = LinkedHashMap<String, HistoricalObservation>()
        for (obs in observations) {
            val prev = byLineage[obs.lineageGroup]
            if (prev == null ||
                obs.tier.rank > prev.tier.rank ||
                (obs.tier.rank == prev.tier.rank && obs.precision.rank > prev.precision.rank)
            ) {
                byLineage[obs.lineageGroup] = obs
            }
        }
        val lineages = byLineage.values.toList()
        val sorted = lineages.sortedWith(
            compareByDescending<HistoricalObservation> { it.tier.rank }
                .thenByDescending { it.precision.rank }
                .thenBy { it.providerId },
        )
        val primary = sorted.first()
        val conflicts = ArrayList<Pair<HistoricalObservation, HistoricalObservation>>()
        for (i in lineages.indices) {
            for (j in i + 1 until lineages.size) {
                if (datesConflict(lineages[i], lineages[j])) {
                    conflicts.add(lineages[i] to lineages[j])
                }
            }
        }
        val agreeing = lineages.filter { !datesConflict(primary, it) }
        val disagreeing = lineages.filter { datesConflict(primary, it) }
        val (verStatus, confStatus, finalLineageCount) = if (conflicts.isEmpty()) {
            val vs = when {
                primary.tier == HistoricalEvidenceTier.A -> HistoricalVerificationStatus.VERIFIED_PRIMARY
                agreeing.size >= 2 -> HistoricalVerificationStatus.VERIFIED_CORROBORATED
                primary.precision == HistoricalDatePrecision.APPROXIMATE -> HistoricalVerificationStatus.APPROXIMATE
                else -> HistoricalVerificationStatus.SOURCED_SECONDARY
            }
            Triple(vs, HistoricalConflictStatus.NONE, agreeing.size)
        } else if (disagreeing.isEmpty()) {
            // Mixed precision conflict (e.g. Tier B year-only + two Tier C disagreeing months):
            // NEVER falsely mark corroborated; preserve DISPUTED conflict status (INV-930).
            Triple(HistoricalVerificationStatus.SOURCED_SECONDARY, HistoricalConflictStatus.DISPUTED, 1)
        } else {
            val maxDisagreeRank = disagreeing.maxOf { it.tier.rank }
            if (primary.tier.rank > maxDisagreeRank) {
                val vs = if (agreeing.size >= 2) {
                    HistoricalVerificationStatus.VERIFIED_CORROBORATED
                } else {
                    HistoricalVerificationStatus.SOURCED_SECONDARY
                }
                Triple(vs, HistoricalConflictStatus.CONFLICT_HIGHER_TIER_PREFERRED, agreeing.size)
            } else {
                Triple(HistoricalVerificationStatus.DISPUTED, HistoricalConflictStatus.DISPUTED, agreeing.size)
            }
        }
        return EvaluatedHistoricalClaim(
            primary = primary,
            verificationStatus = verStatus,
            conflictStatus = confStatus,
            independentLineageCount = finalLineageCount,
            conflictingObservations = conflicts,
        )
    }

    /** Deterministically builds a safe, allowlisted HTTPS provider record URL (INV-923). */
    fun buildProviderRecordUrl(providerId: String, recordId: String): String? {
        val clean = recordId.trim()
        if (clean.isEmpty()) return null
        val candidate = when (providerId.lowercase()) {
            "wikidata" -> {
                val qid = clean.substringBefore('#')
                if (qid.matches(Regex("^Q\\d{1,12}$"))) "https://www.wikidata.org/wiki/$qid" else null
            }
            "gps" -> if (clean.matches(Regex("^[0-9A-Za-z_-]{4,40}$"))) "https://gacn.jp/$clean" else null
            "madb" -> if (clean.matches(Regex("^[A-Za-z0-9_-]{2,40}$"))) {
                "https://mediaarts-db.artmuseums.go.jp/id/$clean"
            } else null
            "gamedb" -> if (
                clean.length in 3..160 &&
                !clean.contains("..") &&
                clean.none { it.isISOControl() || it.isWhitespace() || it == '#' || it == '?' || it == '\\' }
            ) {
                val encodedPath = clean.split('/').joinToString("/") { seg ->
                    URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
                }
                "https://jasonsperske.github.io/game-db/data/v1/games/$encodedPath.json"
            } else null
            "musicbrainz" -> if (clean.matches(Regex("^[0-9a-fA-F-]{36}$"))) {
                "https://musicbrainz.org/release-group/$clean"
            } else null
            "commons" -> if (clean.matches(Regex("^\\d{1,12}$"))) {
                "https://commons.wikimedia.org/?curid=$clean"
            } else null
            else -> null
        }
        return sanitizeExternalHistoricalUrl(candidate)
    }

    private val SAFE_FRAGMENT_RE = Regex("^[A-Za-z0-9_.-]{1,64}$")
    private const val FORBIDDEN_URL_CHARS = "\"<>^`{|} "

    /** Enforces strict HTTPS, standard port 443, HttpsTarget parsing, and allowlisted host validation. */
    fun sanitizeExternalHistoricalUrl(raw: String?): String? {
        val s = raw?.trim()?.takeIf { it.length in 10..500 } ?: return null
        if (s.any { it.isISOControl() || it.isWhitespace() || it in FORBIDDEN_URL_CHARS }) return null
        val hashIdx = s.indexOf('#')
        val base = if (hashIdx >= 0) {
            val frag = s.substring(hashIdx + 1)
            if (!SAFE_FRAGMENT_RE.matches(frag)) return null
            s.substring(0, hashIdx)
        } else {
            s
        }
        val parsed = HttpsTarget.parse(base) ?: return null
        return if (parsed.port == 443 && parsed.host.lowercase() in ALLOWED_RECORD_HOSTS) s else null
    }
}
