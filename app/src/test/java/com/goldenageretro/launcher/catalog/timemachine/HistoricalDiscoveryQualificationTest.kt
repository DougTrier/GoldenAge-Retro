/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import com.goldenageretro.launcher.catalog.MatchState
import com.goldenageretro.launcher.catalog.WikidataCatalog
import java.io.ByteArrayInputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Executable behavioral verification suite for Historical Discovery Source Expansion,
 * Permanent December 1989 Qualification (Section 23), Historical PALOB Adversarial Matrix (Section 24),
 * and Permanent Invariants (`INV-923` through `INV-940`).
 */
class HistoricalDiscoveryQualificationTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun invalidLeapDaysAndFabricatedMonthsAreRejected_INV925() {
        assertFalse(HistoricalIntegrityRules.isValidHistoricalDate(1989, 2, 29, HistoricalDatePrecision.EXACT_DAY))
        assertFalse(HistoricalIntegrityRules.isValidHistoricalDate(1900, 2, 29, HistoricalDatePrecision.EXACT_DAY))
        assertFalse(HistoricalIntegrityRules.isValidHistoricalDate(1989, 4, 31, HistoricalDatePrecision.EXACT_DAY))
        assertTrue(HistoricalIntegrityRules.isValidHistoricalDate(1988, 2, 29, HistoricalDatePrecision.EXACT_DAY))
        assertTrue(HistoricalIntegrityRules.isValidHistoricalDate(2000, 2, 29, HistoricalDatePrecision.EXACT_DAY))

        // YEAR_ONLY must reject any fabricated month/day (INV-924, INV-925)
        assertFalse(HistoricalIntegrityRules.isValidHistoricalDate(1989, 1, 1, HistoricalDatePrecision.YEAR_ONLY))
        assertFalse(HistoricalIntegrityRules.isValidHistoricalDate(1989, 6, null, HistoricalDatePrecision.YEAR_ONLY))
        assertTrue(HistoricalIntegrityRules.isValidHistoricalDate(1989, null, null, HistoricalDatePrecision.YEAR_ONLY))
        assertTrue(HistoricalIntegrityRules.isValidHistoricalDate(1989, 12, null, HistoricalDatePrecision.EXACT_MONTH))
        assertFalse(HistoricalIntegrityRules.isValidHistoricalDate(1989, 12, 15, HistoricalDatePrecision.EXACT_MONTH))
    }

    @Test fun sharedEvidenceLineageNeverInflatesCorroboration_INV929() {
        // GPS and MADB citing the same JAN/GACN manifestation share lineageGroup -> lineageCount MUST stay 1!
        val gpsObs = HistoricalObservation(
            providerId = "gps",
            providerRecordId = "8811000373009",
            lineageGroup = "jp-pkg:8811000373009",
            tier = HistoricalEvidenceTier.B,
            year = 1989,
            month = 12,
            day = 23,
            precision = HistoricalDatePrecision.EXACT_DAY,
        )
        val madbSameLineage = HistoricalObservation(
            providerId = "madb",
            providerRecordId = "M727319",
            lineageGroup = "jp-pkg:8811000373009",
            tier = HistoricalEvidenceTier.B,
            year = 1989,
            month = 12,
            day = 23,
            precision = HistoricalDatePrecision.EXACT_DAY,
        )
        val evaluated = HistoricalIntegrityRules.evaluateObservations(listOf(gpsObs, madbSameLineage))
        assertNotNull(evaluated)
        assertEquals(1, evaluated!!.independentLineageCount)
        assertEquals(HistoricalVerificationStatus.SOURCED_SECONDARY, evaluated.verificationStatus)
        assertEquals(HistoricalConflictStatus.NONE, evaluated.conflictStatus)

        // Adding a genuinely independent lineage corroborates -> VERIFIED_CORROBORATED!
        val wdIndependent = HistoricalObservation(
            providerId = "wikidata",
            providerRecordId = "Q12345",
            lineageGroup = "wikidata:Q12345",
            tier = HistoricalEvidenceTier.C,
            year = 1989,
            month = 12,
            day = 23,
            precision = HistoricalDatePrecision.EXACT_DAY,
        )
        val corroborated = HistoricalIntegrityRules.evaluateObservations(
            listOf(gpsObs, madbSameLineage, wdIndependent),
        )
        assertEquals(2, corroborated!!.independentLineageCount)
        assertEquals(HistoricalVerificationStatus.VERIFIED_CORROBORATED, corroborated.verificationStatus)
    }

    @Test fun conflictsFollowEvidenceHierarchyNeverMajorityVote_INV930() {
        // Two Tier D community claims vs one Tier B institutional archive claim -> Tier B MUST win, NEVER majority!
        val tierB = HistoricalObservation(
            "madb", "M1", "madb:M1", HistoricalEvidenceTier.B, 1989, 12, 23, HistoricalDatePrecision.EXACT_DAY,
        )
        val tierD1 = HistoricalObservation(
            "gamedb", "g1", "gamedb:g1", HistoricalEvidenceTier.D, 1989, 11, 15, HistoricalDatePrecision.EXACT_DAY,
        )
        val tierD2 = HistoricalObservation(
            "wikidata", "Q1", "wikidata:Q1", HistoricalEvidenceTier.D, 1989, 11, 15, HistoricalDatePrecision.EXACT_DAY,
        )
        val res = HistoricalIntegrityRules.evaluateObservations(listOf(tierD1, tierD2, tierB))!!
        assertEquals("madb", res.primary.providerId)
        assertEquals(12, res.primary.month)
        assertEquals(HistoricalConflictStatus.CONFLICT_HIGHER_TIER_PREFERRED, res.conflictStatus)
        assertTrue(res.conflictingObservations.isNotEmpty())

        // Equal-tier disagreement MUST stay DISPUTED rather than silently picking one!
        val tierC1 = HistoricalObservation(
            "wikidata", "Q2", "wikidata:Q2", HistoricalEvidenceTier.C, 1989, 12, 15, HistoricalDatePrecision.EXACT_DAY,
        )
        val tierC2 = HistoricalObservation(
            "gps", "G2", "gps:G2", HistoricalEvidenceTier.C, 1989, 11, 20, HistoricalDatePrecision.EXACT_DAY,
        )
        val disputed = HistoricalIntegrityRules.evaluateObservations(listOf(tierC1, tierC2))!!
        assertEquals(HistoricalVerificationStatus.DISPUTED, disputed.verificationStatus)
        assertEquals(HistoricalConflictStatus.DISPUTED, disputed.conflictStatus)

        // P1-4 regression: mixed precision (Tier B year-only + two Tier C disagreeing months)
        // must NEVER crash or falsely report VERIFIED_CORROBORATED!
        val tierBYear = HistoricalObservation(
            "madb", "M9", "jp-preservation", HistoricalEvidenceTier.B,
            1989, null, null, HistoricalDatePrecision.YEAR_ONLY,
        )
        val mixed = HistoricalIntegrityRules.evaluateObservations(listOf(tierBYear, tierC1, tierC2))!!
        assertEquals(HistoricalConflictStatus.DISPUTED, mixed.conflictStatus)
        assertEquals(HistoricalVerificationStatus.SOURCED_SECONDARY, mixed.verificationStatus)
        assertEquals(1, mixed.independentLineageCount)
    }

    @Test fun wikidataYearSkipsDeprecatedAndRespectsPlatformQualifier_INV924_INV926() {
        val claims = listOf(
            WikidataCatalog.WikidataDateClaim(1980, 9, deprecated = true, platformQualifiers = emptyList()),
            WikidataCatalog.WikidataDateClaim(1987, 10, deprecated = false, platformQualifiers = listOf("Q192851")),
            WikidataCatalog.WikidataDateClaim(1989, 11, deprecated = false, platformQualifiers = listOf("Q172742")),
        )
        // For NES (Q172742), must pick 1989 — NEVER deprecated 1980 or Arcade (Q192851) 1987!
        assertEquals(1989, WikidataCatalog.selectPlatformReleaseYear(claims, "Q172742"))
        // For Arcade (Q192851), must pick 1987!
        assertEquals(1987, WikidataCatalog.selectPlatformReleaseYear(claims, "Q192851"))
        // For an unrelated platform (SNES Q183259) with no unqualified claims, must NOT leak Arcade/NES dates!
        assertNull(WikidataCatalog.selectPlatformReleaseYear(claims, "Q183259"))
    }

    @Test fun unsafeExternalUrlsAreRejectedAndValidRecordUrlsAreAllowlisted_INV923() {
        assertNull(HistoricalIntegrityRules.sanitizeExternalHistoricalUrl("http://www.wikidata.org/wiki/Q1"))
        assertNull(HistoricalIntegrityRules.sanitizeExternalHistoricalUrl("javascript:alert(1)"))
        assertNull(HistoricalIntegrityRules.sanitizeExternalHistoricalUrl("file:///etc/passwd"))
        assertNull(HistoricalIntegrityRules.sanitizeExternalHistoricalUrl("https://evil.example/payload"))
        assertNull(HistoricalIntegrityRules.buildProviderRecordUrl("gamedb", "../../etc/passwd"))
        assertEquals(
            "https://www.wikidata.org/wiki/Q1049164",
            HistoricalIntegrityRules.buildProviderRecordUrl("wikidata", "Q1049164#stmt-1"),
        )
        assertEquals(
            "https://mediaarts-db.artmuseums.go.jp/id/M727319",
            HistoricalIntegrityRules.buildProviderRecordUrl("madb", "M727319"),
        )
        assertEquals(
            "https://gacn.jp/8811000373009",
            HistoricalIntegrityRules.buildProviderRecordUrl("gps", "8811000373009"),
        )
        assertEquals(
            "https://musicbrainz.org/release-group/0245071e-7501-422c-93ca-8a989a6bbb8f",
            HistoricalIntegrityRules.buildProviderRecordUrl("musicbrainz", "0245071e-7501-422c-93ca-8a989a6bbb8f"),
        )
        // P1-3 regression: GameDB titles with apostrophes and ampersands must percent-encode cleanly.
        val bonkUrl = HistoricalIntegrityRules.buildProviderRecordUrl("gamedb", "Nintendo/GB/us/Bonk's_Adventure")
        assertNotNull(bonkUrl)
        assertTrue(bonkUrl!!.startsWith("https://jasonsperske.github.io/game-db/data/v1/games/Nintendo/GB/us/"))
        val btUrl = HistoricalIntegrityRules.buildProviderRecordUrl(
            "gamedb",
            "Nintendo/GB/us/Battletoads_&_Double_Dragon_The_Ultimate_Team",
        )
        assertNotNull(btUrl)
        assertTrue(btUrl!!.contains("%26"))
    }

    @Test fun atomicInstallerRejectsBadChecksumAndPreservesPriorDataset_INV938() {
        val dir = tmp.newFolder("archive")
        val target = File(dir, "historical.db").apply { writeText("PRIOR_QUALIFIED_ARCHIVE") }
        val tmpFile = File(dir, "historical.db.tmp")
        val shaFile = File(dir, "historical.sha256").apply { writeText("prior-sha") }

        val ok = HistoricalArchiveStore.installAtomically(
            sourceStream = { ByteArrayInputStream("CORRUPTED_DOWNLOAD".toByteArray()) },
            expectedSha256 = "0".repeat(64),
            target = target,
            tmp = tmpFile,
            shaFile = shaFile,
        )
        assertFalse("Mismatched SHA-256 must fail closed", ok)
        assertEquals("Prior qualified dataset must remain untouched", "PRIOR_QUALIFIED_ARCHIVE", target.readText())
        assertFalse("Temp file must be cleaned up", tmpFile.exists())
        assertEquals("prior-sha", shaFile.readText())
    }

    @Test fun detailInspectorPreservesProvenanceAndSeparatesUploadDate_INV923_INV940() {
        val rec = HistoricalArchiveRecord(
            releaseId = 42L,
            entityId = 7L,
            category = HistoricalCategory.VIDEO_REF,
            title = "1989 Arcade Commercial",
            originalTitle = "1989 Arcade Commercial",
            originalLanguage = "en",
            platformId = null,
            region = "NA",
            edition = "video/webm",
            releaseType = "OPEN_ARCHIVE_MEDIA",
            eventType = "HISTORICAL_RECORDING",
            year = 1989,
            month = 12,
            day = null,
            datePrecision = HistoricalDatePrecision.EXACT_MONTH,
            verificationStatus = HistoricalVerificationStatus.SOURCED_SECONDARY,
            evidenceTier = HistoricalEvidenceTier.B,
            conflictStatus = HistoricalConflictStatus.NONE,
            primaryProviderId = "commons",
            primaryProviderName = "Wikimedia Commons Open Media",
            primaryRecordId = "999999",
            primaryRecordUrl = "https://commons.wikimedia.org/?curid=999999",
            evidenceUrl = "https://commons.wikimedia.org/?curid=999999",
            lineageCount = 1,
            publisher = "Wikimedia Commons",
            developer = null,
            originalPrice = null,
            mediaUploadDate = "2024-05-11",
            license = "CC0-1.0",
            attribution = "Wikimedia Commons (CC0)",
            contentFingerprint = "abc123",
        )
        val detail = TimeMachineAlmanac.detailForArchiveRecord(rec)
        assertTrue(detail.category.contains("1989-12"))
        assertTrue(detail.summary.contains("2024-05-11"))
        assertTrue(detail.summary.contains("strictly separate"))
        assertTrue(detail.provenance.contains("Wikimedia Commons"))
        assertTrue(detail.provenance.contains("999999"))
        assertTrue(detail.actions.any { it.url == "https://commons.wikimedia.org/?curid=999999" })

        val gameMatch = TemporalGameMatch(
            id = "archive:101",
            title = "GOLDEN AXE",
            platformId = "mega-drive",
            platformName = "Genesis / Mega Drive",
            releaseYear = 1989,
            inLibrary = false,
            matchState = MatchState.NotInLibrary,
            qid = null,
            scores = emptyList(),
            localGame = null,
            yearOnlyPrecision = false,
            archiveReleaseId = 101L,
            releaseMonth = 12,
            releaseDay = 23,
            region = "JP",
            datePrecision = HistoricalDatePrecision.EXACT_DAY,
            verificationStatus = HistoricalVerificationStatus.VERIFIED_CORROBORATED,
            evidenceTier = HistoricalEvidenceTier.B,
            conflictStatus = HistoricalConflictStatus.NONE,
            primaryProviderId = "madb",
            primaryProviderName = "Japan Media Arts Database (MADB)",
            primaryRecordId = "M727319",
            primaryRecordUrl = "https://mediaarts-db.artmuseums.go.jp/id/M727319",
            lineageCount = 2,
            publisher = "SEGA",
            originalPrice = "¥6000",
            providerAttribution = "Media Arts Database Dataset v1.2.22",
        )
        val gameDetail = TimeMachineAlmanac.detailForGame(gameMatch)
        assertTrue(gameDetail.category.contains("1989-12-23"))
        assertTrue(gameDetail.summary.contains("Region: JP"))
        assertTrue(gameDetail.summary.contains("CORROBORATED"))
        assertTrue(gameDetail.summary.contains("¥6000"))
        assertTrue(gameDetail.provenance.contains("M727319"))
        assertNull("Non-library discovery match must never carry a launchable localGame", gameDetail.localGame)
        assertTrue(gameDetail.actions.any { it.url == "https://mediaarts-db.artmuseums.go.jp/id/M727319" })

        val ev = listOf(
            HistoricalEvidenceRecord(
                evidenceId = 1L, releaseId = 101L, providerId = "madb",
                providerName = "Japan Media Arts Database (MADB)", providerRecordId = "M727319",
                lineageGroup = "jp-preservation", evidenceTier = HistoricalEvidenceTier.B,
                assertedYear = 1989, assertedMonth = 12, assertedDay = 23,
                assertedPrecision = HistoricalDatePrecision.EXACT_DAY,
                recordUrl = "https://mediaarts-db.artmuseums.go.jp/id/M727319",
                originalEvidenceUrl = null, license = "MADB-Free-Reuse",
                attribution = "Media Arts Database Dataset v1.2.22",
            ),
            HistoricalEvidenceRecord(
                evidenceId = 2L, releaseId = 101L, providerId = "wikidata",
                providerName = "Wikidata", providerRecordId = "Q1049164",
                lineageGroup = "wikidata", evidenceTier = HistoricalEvidenceTier.C,
                assertedYear = 1989, assertedMonth = 12, assertedDay = 22,
                assertedPrecision = HistoricalDatePrecision.EXACT_DAY,
                recordUrl = "https://www.wikidata.org/wiki/Q1049164",
                originalEvidenceUrl = null, license = "CC0-1.0",
                attribution = "Wikidata contributors (CC0 1.0 Universal)",
            ),
        )
        val conf = listOf(
            HistoricalConflictRecord(
                conflictId = 1L, entityId = 50L, platformId = "mega-drive", region = "JP",
                title = "GOLDEN AXE", providerA = "madb", dateA = "1989-12-23",
                tierA = HistoricalEvidenceTier.B, providerB = "wikidata", dateB = "1989-12-22",
                tierB = HistoricalEvidenceTier.C,
                resolutionPolicy = HistoricalConflictStatus.CONFLICT_HIGHER_TIER_PREFERRED,
            ),
        )
        val enriched = TimeMachineAlmanac.detailForGame(gameMatch, ev, conf)
        assertTrue(enriched.summary.contains("Recorded conflicts:"))
        assertTrue(enriched.summary.contains("madb (1989-12-23, Tier B) vs wikidata (1989-12-22, Tier C)"))
        assertTrue(enriched.provenance.contains("Evidence records:"))
        assertTrue(enriched.provenance.contains("Wikidata (Q1049164)"))
    }
}
