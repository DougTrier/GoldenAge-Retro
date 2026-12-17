/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import java.util.Locale

/** Local query evidence assembled from audio tags (never file paths, timestamps, or filenames alone). */
internal data class HopAlbumQuery(
    val albumKey: String,
    val albumTitle: String,
    val albumArtist: String,
    val trackCount: Int = 0,
    val discCount: Int = 1,
    val year: String = "",
    val barcode: String = "",
    val catalogNumber: String = "",
    val mbReleaseId: String? = null,
    val mbReleaseGroupId: String? = null,
    val preferVinyl: Boolean = true,
)

/** One candidate release parsed from MusicBrainz `/ws/2/release` JSON. */
internal data class MbReleaseCandidate(
    val releaseMbid: String,
    val releaseGroupMbid: String,
    val title: String,
    val artist: String,
    val editionDate: String,
    val originalReleaseDate: String,
    val country: String,
    val status: String,
    val primaryType: String,
    val secondaryTypes: Set<String>,
    val mediaFormats: Set<String>,
    val trackCount: Int,
    val discCount: Int,
    val barcode: String,
    val catalogNumbers: Set<String>,
    val mbSearchScore: Int,
    val discIds: List<Set<String>> = emptyList(),
) {
    val isVinyl: Boolean get() = mediaFormats.any { it.contains("vinyl", ignoreCase = true) || it.contains("7\"", ignoreCase = true) || it.contains("12\"", ignoreCase = true) }
    val isCompilation: Boolean get() = "compilation" in secondaryTypes
}

// A simulated A/B split cannot identify a particular disc in a box, a multi-LP set or a CD bundle.
internal fun canIdentifyVinylSides(discs: Int, formats: Set<String>): Boolean =
    discs == 1 && formats.singleOrNull()?.contains("vinyl", ignoreCase = true) == true

private val labelSideA = Regex("""\b(?:side[ -]?(?:a|1)|a[ -]side)\b""")
private val labelSideB = Regex("""\b(?:side[ -]?(?:b|2)|b[ -]side)\b""")
private val otherMedium = Regex("""\b(?:cd|dvd|cassette|tape|sleeve|sticker|cover|both)\b|[ab12]\s*(?:/|&|\+|and)\s*[ab12]\b""")

/** Deterministic scoring result for one MusicBrainz candidate. */
internal data class ScoredMbCandidate(
    val candidate: MbReleaseCandidate,
    val confidence: Int,
    val exactEdition: Boolean,
    val reasons: List<String>,
)

/** Final deterministic match decision: never silently guesses on contradictory or tied evidence. */
internal sealed interface MbMatchDecision {
    data class ExactEdition(val match: ScoredMbCandidate) : MbMatchDecision
    data class ReleaseGroupFallback(val match: ScoredMbCandidate) : MbMatchDecision
    data class Ambiguous(val candidates: List<ScoredMbCandidate>) : MbMatchDecision
    data object NoMatch : MbMatchDecision
}

/** Validated Cover Art Archive image inventory parsed from `/release/{mbid}` or `/release-group/{mbid}` JSON. */
internal data class CaaArtInventory(
    val releaseMbid: String,
    val front250Url: String? = null,
    val front500Url: String? = null,
    val back500Url: String? = null,
    val labelSideAUrl: String? = null,
    val labelSideBUrl: String? = null,
    val labelVerifiedVinyl: Boolean = false,
    val cdDiscUrl: String? = null,
    val cassetteAUrl: String? = null,
    val cassetteBUrl: String? = null,
)

/**
 * Deterministic MusicBrainz release matcher and Cover Art Archive JSON parser for The Hop.
 *
 * Scoring thresholds are evidence-derived and tested across remasters, compilations, homonymous titles,
 * regional pressings, diacritics, multi-disc sets, and missing/malformed MBIDs:
 * - Contradictory artist or title evidence vetoes automatic selection immediately.
 * - `EXACT_EDITION_THRESHOLD = 85` requires strong title + artist match plus edition evidence (MBID, barcode,
 *   catalog number, track count, or matching release year).
 * - `RELEASE_GROUP_THRESHOLD = 72` allows canonical album cover fallback when artist+title match cleanly
 *   without edition contradiction, explicitly labeled as a release-group fallback rather than exact pressing.
 * - `AMBIGUITY_MARGIN = 8`: competing plausible candidates within 8 points stay unresolved (`Ambiguous`) so
 *   the user can pick manually instead of silently attaching the wrong cover.
 */
internal object HopMusicBrainzMatcher {
    const val EXACT_EDITION_THRESHOLD = 85
    const val RELEASE_GROUP_THRESHOLD = 72
    const val AMBIGUITY_MARGIN = 8

    /** Builds an escaped Lucene query string for MusicBrainz `/ws/2/release/?query=...&fmt=json`. */
    fun buildReleaseLuceneQuery(query: HopAlbumQuery): String {
        val parts = ArrayList<String>(4)
        val title = HopMediaMetadata.escapeLucene(query.albumTitle)
        val artist = HopMediaMetadata.escapeLucene(query.albumArtist)
        if (title.isNotEmpty()) parts.add("release:\"$title\"")
        if (artist.isNotEmpty() && !isVariousArtists(artist)) parts.add("artist:\"$artist\"")
        if (query.barcode.isNotBlank()) parts.add("barcode:${HopMediaMetadata.escapeLucene(query.barcode)}")
        if (query.year.length == 4) parts.add("date:${query.year}*")
        return parts.joinToString(" AND ")
    }

    /** Parses MusicBrainz `/ws/2/release` search JSON safely, ignoring malformed entries without throwing. */
    fun parseReleaseSearchJson(rawJson: String): List<MbReleaseCandidate> {
        val root = HopJson.parseObject(rawJson) ?: return emptyList()
        val releases = HopJson.arr(root["releases"])
        val out = ArrayList<MbReleaseCandidate>(releases.size)
        for (item in releases) {
            HopJson.obj(item)?.let(::parseSingleRelease)?.let(out::add)
        }
        return out
    }

    internal fun parseSingleRelease(obj: Map<String, Any?>): MbReleaseCandidate? {
        val id = HopMediaMetadata.validMbid(HopJson.str(obj, "id")) ?: return null
        val title = HopJson.str(obj, "title").trim()
        if (title.isEmpty()) return null
        val rg = HopJson.obj(obj["release-group"])
        val rgId = HopMediaMetadata.validMbid(HopJson.str(rg, "id")).orEmpty()
        val primaryType = HopJson.str(rg, "primary-type").trim()
        val secTypes = HashSet<String>()
        for (s in HopJson.arr(rg?.get("secondary-types"))) {
            val t = (s as? String)?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (t.isNotEmpty()) secTypes.add(t)
        }
        val artist = extractArtistCredit(obj)
        val mediaArr = HopJson.arr(obj["media"])
        val formats = HashSet<String>()
        var trackTotal = HopJson.int(obj, "track-count", 0)
        var discCount = 0
        if (mediaArr.isNotEmpty()) {
            discCount = mediaArr.size
            var summed = 0
            for (m in mediaArr) {
                val med = HopJson.obj(m) ?: continue
                val fmt = HopJson.str(med, "format").trim()
                if (fmt.isNotEmpty()) formats.add(fmt)
                summed += HopJson.int(med, "track-count", 0)
            }
            if (summed > 0) trackTotal = summed
        }
        val catNums = HashSet<String>()
        for (l in HopJson.arr(obj["label-info"])) {
            val cat = HopJson.str(HopJson.obj(l), "catalog-number").trim()
            if (cat.isNotEmpty()) catNums.add(cat)
        }
        return MbReleaseCandidate(
            releaseMbid = id,
            releaseGroupMbid = rgId,
            title = title,
            artist = artist,
            editionDate = sanitizeIsoDate(HopJson.str(obj, "date")),
            originalReleaseDate = sanitizeIsoDate(HopJson.str(rg, "first-release-date")),
            country = HopJson.str(obj, "country").trim().uppercase(Locale.ROOT),
            status = HopJson.str(obj, "status").trim(),
            primaryType = primaryType,
            secondaryTypes = secTypes,
            mediaFormats = formats,
            trackCount = trackTotal,
            discCount = discCount.coerceAtLeast(1),
            barcode = HopJson.str(obj, "barcode").trim(),
            catalogNumbers = catNums,
            discIds = mediaArr.mapIndexed { index, entry ->
                val medium = HopJson.obj(entry)
                if (HopJson.int(medium, "position", index + 1) != index + 1) emptySet()
                else HopJson.arr(medium?.get("discs")).mapNotNull { disc ->
                    HopJson.str(HopJson.obj(disc), "id").takeIf { it.length == 28 }
                }.toSet()
            },
            mbSearchScore = HopJson.int(obj, "score", 0).coerceIn(0, 100),
        )
    }

    /** Scores every candidate deterministically and picks ExactEdition, ReleaseGroupFallback, Ambiguous, or NoMatch. */
    fun decide(query: HopAlbumQuery, candidates: List<MbReleaseCandidate>): MbMatchDecision {
        if (candidates.isEmpty() || query.albumTitle.isBlank()) return MbMatchDecision.NoMatch
        val scored = candidates.map { scoreCandidate(query, it) }
            .filter { it.confidence > 0 }
            .sortedWith(
                compareByDescending<ScoredMbCandidate> { it.confidence }
                    .thenByDescending { it.exactEdition }
                    .thenByDescending { it.candidate.isVinyl }
                    .thenBy { it.candidate.editionDate.ifBlank { "9999" } }
                    .thenBy { it.candidate.releaseMbid },
            )
        if (scored.isEmpty()) return MbMatchDecision.NoMatch
        val top = scored.first()
        val runnerUp = scored.getOrNull(1)
        // If two different release groups tie closely, refuse to guess silently!
        if (runnerUp != null && top.confidence - runnerUp.confidence < AMBIGUITY_MARGIN &&
            top.candidate.releaseGroupMbid != runnerUp.candidate.releaseGroupMbid
        ) {
            return MbMatchDecision.Ambiguous(scored.take(5))
        }
        // If same release group has multiple distinct pressings tied closely without exact edition proof,
        // offer ReleaseGroupFallback rather than claiming an arbitrary pressing is the user's exact edition.
        val ambiguousPressings = runnerUp != null &&
            top.confidence - runnerUp.confidence < AMBIGUITY_MARGIN &&
            top.candidate.releaseMbid != runnerUp.candidate.releaseMbid &&
            query.mbReleaseId == null && query.barcode.isBlank() && query.catalogNumber.isBlank()
        return when {
            top.exactEdition && !ambiguousPressings && top.confidence >= EXACT_EDITION_THRESHOLD ->
                MbMatchDecision.ExactEdition(top)
            top.confidence >= RELEASE_GROUP_THRESHOLD && top.candidate.releaseGroupMbid.isNotEmpty() ->
                MbMatchDecision.ReleaseGroupFallback(top.copy(exactEdition = false))
            top.confidence >= 55 -> MbMatchDecision.Ambiguous(scored.take(5))
            else -> MbMatchDecision.NoMatch
        }
    }

    internal fun scoreCandidate(query: HopAlbumQuery, c: MbReleaseCandidate): ScoredMbCandidate {
        val reasons = ArrayList<String>()
        val qTitle = HopMediaMetadata.normalizeStripArticle(query.albumTitle)
        val cTitle = HopMediaMetadata.normalizeStripArticle(c.title)
        val qArtist = HopMediaMetadata.normalizeStripArticle(query.albumArtist)
        val cArtist = HopMediaMetadata.normalizeStripArticle(c.artist)
        if (qTitle.isEmpty() || cTitle.isEmpty()) return ScoredMbCandidate(c, 0, false, listOf("empty-title"))

        var score = 0
        // 1. Title check (contradictory title immediately vetoes).
        when {
            qTitle == cTitle -> { score += 45; reasons.add("title-exact") }
            cTitle.startsWith("$qTitle ") || qTitle.startsWith("$cTitle ") -> {
                score += 28; reasons.add("title-edition-prefix")
            }
            else -> return ScoredMbCandidate(c, 0, false, listOf("title-mismatch"))
        }

        // 2. Artist check (contradictory artist immediately vetoes — never confuse same-title different-artist!).
        if (qArtist.isNotEmpty() && !isVariousArtists(qArtist)) {
            when {
                qArtist == cArtist -> { score += 35; reasons.add("artist-exact") }
                cArtist.contains(qArtist) || qArtist.contains(cArtist) -> { score += 22; reasons.add("artist-partial") }
                else -> return ScoredMbCandidate(c, 0, false, listOf("artist-mismatch"))
            }
        } else if (isVariousArtists(cArtist) || c.isCompilation) {
            score += 18; reasons.add("compilation-match")
        }

        // 3. Edition-specific proof (exact MBID, barcode, catalog number, track count, disc count, date).
        var hasEditionProof = false
        val wantedRelease = HopMediaMetadata.validMbid(query.mbReleaseId)
        val wantedRg = HopMediaMetadata.validMbid(query.mbReleaseGroupId)
        if (wantedRelease != null) {
            if (c.releaseMbid == wantedRelease) { score += 30; hasEditionProof = true; reasons.add("mbid-release") }
            else { score -= 18; reasons.add("mbid-release-diff") }
        } else if (wantedRg != null && c.releaseGroupMbid == wantedRg) {
            score += 12; reasons.add("mbid-rg")
        }
        if (query.barcode.isNotBlank() && c.barcode.isNotBlank()) {
            if (query.barcode.filter(Char::isDigit) == c.barcode.filter(Char::isDigit)) {
                score += 25; hasEditionProof = true; reasons.add("barcode-exact")
            } else { score -= 15; reasons.add("barcode-mismatch") }
        }
        if (query.catalogNumber.isNotBlank() && c.catalogNumbers.isNotEmpty()) {
            val qCat = HopMediaMetadata.normalizeForMatch(query.catalogNumber)
            if (c.catalogNumbers.any { HopMediaMetadata.normalizeForMatch(it) == qCat }) {
                score += 20; hasEditionProof = true; reasons.add("catalog-exact")
            }
        }
        if (query.trackCount > 0 && c.trackCount > 0) {
            when {
                query.trackCount == c.trackCount -> { score += 10; hasEditionProof = true; reasons.add("tracks-exact") }
                kotlin.math.abs(query.trackCount - c.trackCount) <= 1 -> { score += 3; reasons.add("tracks-near") }
                else -> { score -= 16; reasons.add("tracks-mismatch") }
            }
        }
        if (query.discCount > 1 && c.discCount == query.discCount) {
            score += 5; hasEditionProof = true; reasons.add("discs-exact")
        }
        if (query.year.length == 4) {
            val edYear = c.editionDate.take(4)
            val origYear = c.originalReleaseDate.take(4)
            val qYr = query.year.toIntOrNull() ?: 0
            val edYr = edYear.toIntOrNull() ?: 0
            when {
                edYear == query.year -> { score += 8; hasEditionProof = true; reasons.add("edition-year") }
                edYear.length == 4 && kotlin.math.abs(edYr - qYr) >= 5 -> {
                    score -= 12; reasons.add("reissue-year-drift")
                    if (origYear == query.year) { score += 2; reasons.add("original-year-only") }
                }
                origYear == query.year -> { score += 4; reasons.add("original-year") }
            }
        }
        if (c.status.equals("Official", ignoreCase = true)) score += 3
        if (query.preferVinyl && c.isVinyl) { score += 4; reasons.add("vinyl-format") }
        if (c.isCompilation && !isVariousArtists(query.albumArtist) && !qTitle.contains("greatest") && !qTitle.contains("hits")) {
            score -= 10; reasons.add("unexpected-compilation")
        }
        return ScoredMbCandidate(c, score.coerceIn(0, 100), hasEditionProof, reasons)
    }

    /**
     * Parses Cover Art Archive `/release/{mbid}` or `/release-group/{mbid}` JSON safely.
     * Enforces strict vinyl-label verification: ONLY exposes `labelSideAUrl` / `labelSideBUrl` when
     * [releaseIsVerifiedVinyl] is true AND the CAA image is approved, typed `Medium`, and clearly identifies
     * vinyl Side A / Side B (never crops a CD disc face or arbitrary sticker/logo!).
     */
    fun parseCaaIndex(releaseMbid: String, rawJson: String, releaseIsVerifiedVinyl: Boolean): CaaArtInventory? {
        val root = HopJson.parseObject(rawJson) ?: return null
        val images = HopJson.arr(root["images"])
        var front250: String? = null
        var front500: String? = null
        var back500: String? = null
        var labelA: String? = null
        var labelB: String? = null
        var cdDisc: String? = null
        var cassetteA: String? = null
        var cassetteB: String? = null
        for (item in images) {
            val img = HopJson.obj(item) ?: continue
            if (!HopJson.bool(img, "approved", true)) continue
            val thumbs = HopJson.obj(img["thumbnails"])
            val t250 = safeHttpsUrl(HopJson.str(thumbs, "250").ifBlank { HopJson.str(thumbs, "small") })
            val t500 = safeHttpsUrl(HopJson.str(thumbs, "500").ifBlank { HopJson.str(thumbs, "large") })
            val types = HashSet<String>()
            for (t in HopJson.arr(img["types"])) {
                (t as? String)?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty)?.let(types::add)
            }
            val comment = HopJson.str(img, "comment").lowercase(Locale.ROOT)
            if (front250 == null && (HopJson.bool(img, "front", false) || "front" in types)) {
                front250 = t250 ?: t500
                front500 = t500 ?: t250
            }
            if (back500 == null && (HopJson.bool(img, "back", false) || "back" in types)) {
                back500 = t500 ?: t250
            }
            if ("medium" in types && t500 != null) {
                if (releaseIsVerifiedVinyl && img["approved"] == true && "front" !in types && "back" !in types &&
                    !otherMedium.containsMatchIn(comment) && ("label" in comment || "label" in types)) {
                    val a = labelSideA.containsMatchIn(comment)
                    val b = labelSideB.containsMatchIn(comment)
                    if (a && !b && labelA == null) labelA = t500
                    if (b && !a && labelB == null) labelB = t500
                } else if (!releaseIsVerifiedVinyl && !comment.contains("vinyl") && !comment.contains("cassette") && cdDisc == null) {
                    cdDisc = t500
                } else if (comment.contains("cassette") || comment.contains("tape")) {
                    if (cassetteA == null && !comment.contains("side b") && !comment.contains("side 2")) {
                        cassetteA = t500
                    } else if (cassetteB == null && (comment.contains("side b") || comment.contains("side 2"))) {
                        cassetteB = t500
                    }
                }
            }
        }
        if (front250 == null && front500 == null && back500 == null && labelA == null && labelB == null && cdDisc == null && cassetteA == null) return null
        return CaaArtInventory(
            releaseMbid = releaseMbid,
            front250Url = front250,
            front500Url = front500,
            back500Url = back500,
            labelSideAUrl = labelA,
            labelSideBUrl = labelB,
            labelVerifiedVinyl = releaseIsVerifiedVinyl && (labelA != null || labelB != null),
            cdDiscUrl = cdDisc,
            cassetteAUrl = cassetteA,
            cassetteBUrl = cassetteB,
        )
    }

    private fun extractArtistCredit(obj: Map<String, Any?>): String {
        val credits = HopJson.arr(obj["artist-credit"])
        val sb = StringBuilder()
        for (item in credits) {
            val m = HopJson.obj(item) ?: continue
            val name = HopJson.str(m, "name").ifBlank { HopJson.str(HopJson.obj(m["artist"]), "name") }
            sb.append(name)
            sb.append(HopJson.str(m, "joinphrase"))
        }
        return sb.toString().trim()
    }

    private fun sanitizeIsoDate(raw: String): String {
        val trimmed = raw.trim()
        return if (Regex("^\\d{4}(-\\d{2}(-\\d{2})?)?$").matches(trimmed)) trimmed else ""
    }

    internal fun safeHttpsUrl(raw: String?): String? {
        val s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val upgraded = if (s.startsWith("http://coverartarchive.org/", ignoreCase = true) ||
            s.startsWith("http://archive.org/", ignoreCase = true) ||
            Regex("^http://[a-z0-9-]+\\.archive\\.org/", RegexOption.IGNORE_CASE).containsMatchIn(s)
        ) "https://" + s.substring("http://".length) else s
        return upgraded.takeIf { it.startsWith("https://", ignoreCase = true) }
    }

    private fun isVariousArtists(artist: String): Boolean {
        val n = HopMediaMetadata.normalizeForMatch(artist)
        return n == "various artists" || n == "various" || n == "va"
    }
}
