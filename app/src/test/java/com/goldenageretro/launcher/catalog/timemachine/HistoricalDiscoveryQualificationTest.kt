/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import com.goldenageretro.launcher.catalog.CatalogRelease
import com.goldenageretro.launcher.catalog.MatchState
import com.goldenageretro.launcher.catalog.WikidataCatalog
import com.goldenageretro.launcher.isCompanionDeckInteractiveReady
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

    @Test fun timezoneRollbackDuringWarpRejectsFutureCommitAndPreservesOrigin_ASTRA_FINAL_002() {
        val easternToday = TemporalDate(2026, 12, 15)
        val rolledBackToday = TemporalDate(2026, 12, 14)
        val prevOrigin = TemporalDate(1989, 12, 23)
        // Arrive in a valid historical era first, then engage warp to 2026-12-15 while in eastern timezone.
        val s1 = TemporalSession.startFresh(1L, easternToday)
            .selectDestination(prevOrigin, easternToday)
            .engageWarp(easterEggsEnabled = true, today = easternToday)
        val arrivedHist = s1.completeArrival(s1.activeJourney!!.journeyId, today = easternToday)
        assertEquals(prevOrigin, arrivedHist.currentOrigin)

        val inFlightFuture = arrivedHist.openCockpit()
            .selectDestination(easternToday, easternToday)
            .engageWarp(easterEggsEnabled = true, today = easternToday)
        val jid = inFlightFuture.activeJourney!!.journeyId
        // Clock / timezone rolls backward to 2026-12-14 before arrival commits: MUST reject future commit!
        val rejected = inFlightFuture.completeArrival(jid, today = rolledBackToday)
        assertEquals(TemporalPhase.COCKPIT_READY, rejected.phase)
        assertEquals("Previous valid historical origin must be preserved", prevOrigin, rejected.currentOrigin)
        assertEquals("Ceiling must refresh to rolled-back local calendar", rolledBackToday, rejected.presentDate)
        assertEquals(
            "Selected destination must clamp to rolled-back ceiling",
            rolledBackToday,
            rejected.selectedDestination,
        )
        assertNull(rejected.activeJourney)

        // Automatic return pulled under 2026-12-15 must clamp to 2026-12-14 on commit!
        val autoRet = arrivedHist.engageAutomaticReturn(now = easternToday)
        val retCommitted = autoRet.completeArrival(autoRet.activeJourney!!.journeyId, today = rolledBackToday)
        assertEquals(TemporalPhase.COCKPIT_READY, retCommitted.phase)
        assertEquals(rolledBackToday, retCommitted.currentOrigin)
    }

    @Test fun ambiguousLocalOwnershipAndRegionalPermutationsAreDeterministic_ASTRA_FINAL_003() {
        fun rom(id: String, title: String) = LibraryGamePreview(
            gameId = UUID.fromString(id),
            platformId = "nes",
            title = title,
            titleSource = LibraryTitleSource.SOURCE_LABEL,
            unavailable = false,
            favorite = false,
            hidden = false,
            favoriteRevision = 0L,
            hiddenRevision = 0L,
            identityLinkRevision = 0L,
            editable = true,
        )
        val usRom = rom("00000000-0000-0000-0000-000000000001", "Batman (USA).nes")
        val jpRom = rom("00000000-0000-0000-0000-000000000002", "Batman (Japan).nes")
        val untaggedA = rom("00000000-0000-0000-0000-000000000003", "Batman.nes")
        val untaggedB = rom("00000000-0000-0000-0000-000000000004", "Batman [Rev 1].nes")
        val regions = setOf("JP", "NA")

        // Permuting (usRom, jpRom) vs (jpRom, usRom) must produce identical explicit region bindings.
        for (order in listOf(listOf(usRom, jpRom), listOf(jpRom, usRom))) {
            assertEquals(usRom.gameId, LocalOwnershipMatcher.resolveUnambiguousOwner(order, "NA", regions)?.gameId)
            assertEquals(jpRom.gameId, LocalOwnershipMatcher.resolveUnambiguousOwner(order, "JP", regions)?.gameId)
            assertNull(LocalOwnershipMatcher.resolveUnambiguousOwner(order, "UNSPECIFIED", regions))
        }
        // Two untagged local ROMs sharing (platform, title) must stay non-actionable in BOTH orders.
        for (order in listOf(listOf(untaggedA, untaggedB), listOf(untaggedB, untaggedA))) {
            assertNull(LocalOwnershipMatcher.resolveUnambiguousOwner(order, "NA", setOf("NA")))
            assertNull(LocalOwnershipMatcher.resolveUnambiguousOwner(order, "JP", regions))
        }
        // One untagged ROM against TWO regional archive rows must stay non-actionable regardless of row order.
        assertNull(LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(untaggedA), "JP", regions))
        assertNull(LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(untaggedA), "NA", regions))
        // One untagged ROM against ONE single regional row binds cleanly.
        assertEquals(
            untaggedA.gameId,
            LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(untaggedA), "JP", setOf("JP"))?.gameId,
        )
    }

    @Test fun companionDeckReadinessRequiresPositiveRenderedPresence_ASTRA_FINAL_004() {
        // Non-refused is NOT enough before companionActivity actually renders a frame!
        assertFalse(
            isCompanionDeckInteractiveReady(
                hasDisplay = true, reservedForGames = false, coverWallOn = false,
                detailsCount = 0, restingShown = false, restingRefused = false,
            ),
        )
        // Ready only when rendered AND non-refused AND unobstructed.
        assertTrue(
            isCompanionDeckInteractiveReady(
                hasDisplay = true, reservedForGames = false, coverWallOn = false,
                detailsCount = 0, restingShown = true, restingRefused = false,
            ),
        )
        // Any refusal, Cover Wall, details modal, game reservation, or disconnect falls back immediately.
        assertFalse(isCompanionDeckInteractiveReady(true, false, false, 0, true, true))
        assertFalse(isCompanionDeckInteractiveReady(true, false, true, 0, true, false))
        assertFalse(isCompanionDeckInteractiveReady(true, false, false, 1, true, false))
        assertFalse(isCompanionDeckInteractiveReady(true, true, false, 0, true, false))
        assertFalse(isCompanionDeckInteractiveReady(false, false, false, 0, true, false))
    }

    @Test fun pocketWatchCatalogFallbackRejectsAmbiguousYearDuplicates_UNI081() {
        val r1989 = CatalogRelease("Q100", "Shinobi", 1989, emptyList())
        val r1993 = CatalogRelease("Q200", "Shinobi", 1993, emptyList())
        val r1989Dup = CatalogRelease("Q050", "Shinobi", 1989, emptyList())

        // Ambiguous differing years MUST return null in BOTH orders (never pick whichever came first).
        assertNull(resolveUnambiguousCatalogYear(listOf(r1989, r1993), "shinobi"))
        assertNull(resolveUnambiguousCatalogYear(listOf(r1993, r1989), "shinobi"))
        // Agreeing duplicate entries resolve deterministically to the shared year.
        assertEquals(1989, resolveUnambiguousCatalogYear(listOf(r1989, r1989Dup), "shinobi"))
        assertEquals(1989, resolveUnambiguousCatalogYear(listOf(r1989Dup, r1989), "shinobi"))
    }

    @Test fun explicitRegionMismatchRejectedBeforeSingleCandidateShortcutAndSameRegionDuplicatesOwned_D02_CFC002() {
        fun rom(id: String, title: String) = LibraryGamePreview(
            gameId = UUID.fromString(id),
            platformId = "super-nintendo",
            title = title,
            titleSource = LibraryTitleSource.SOURCE_LABEL,
            unavailable = false,
            favorite = false,
            hidden = false,
            favoriteRevision = 0L,
            hiddenRevision = 0L,
            identityLinkRevision = 0L,
            editable = true,
        )
        val usaRom = rom("00000000-0000-0000-0000-000000000101", "Super Mario Kart (USA).sfc")
        val usaRev1 = rom("00000000-0000-0000-0000-000000000102", "Super Mario Kart (USA) (Rev 1).sfc")
        val worldRom = rom("00000000-0000-0000-0000-000000000103", "Super Mario Kart (World).sfc")
        val dualTagRom = rom("00000000-0000-0000-0000-000000000104", "Super Mario Kart (USA, Europe).sfc")

        // D02: Even when ONLY a sole JP archive row exists in Aug 1992, a (USA) ROM must NEVER bind to it!
        assertNull(LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(usaRom), "JP", setOf("JP")))
        assertNull(LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(usaRom), "EU", setOf("EU")))
        // Same (USA) ROM binds cleanly to its own NA release.
        assertEquals(
            usaRom.gameId,
            LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(usaRom), "NA", setOf("NA"))?.gameId,
        )

        // CFC-002: Two same-region dumps ((USA) + (USA) (Rev 1)) remain deterministically owned in BOTH orders.
        val fwd = LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(usaRom, usaRev1), "NA", setOf("JP", "NA"))
        val rev = LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(usaRev1, usaRom), "NA", setOf("JP", "NA"))
        assertEquals(usaRom.gameId, fwd?.gameId)
        assertEquals(usaRom.gameId, rev?.gameId)
        assertNull(LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(usaRom, usaRev1), "JP", setOf("JP", "NA")))

        // (World) and multi-region (USA, Europe) tags bind cleanly to matching territories and reject non-matching.
        val allRegs = setOf("JP", "NA", "EU")
        assertEquals(
            worldRom.gameId,
            LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(worldRom), "JP", setOf("JP", "NA"))?.gameId,
        )
        assertEquals(
            dualTagRom.gameId,
            LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(dualTagRom), "NA", allRegs)?.gameId,
        )
        assertEquals(
            dualTagRom.gameId,
            LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(dualTagRom), "EU", allRegs)?.gameId,
        )
        assertNull(LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(dualTagRom), "JP", allRegs))
    }

    @Test fun savedFutureOriginAndTimezoneRollbackClampSafelyToCockpit_D03_CFC003() {
        val eastToday = TemporalDate(2026, 12, 15)
        val westToday = TemporalDate(2026, 12, 14)

        // Activity restore after timezone rollback: saved Dec 15 results MUST NOT restore on Dec 14.
        val restored = TemporalSession.startFresh(1L, westToday).restoreSavedOrigin(
            savedOrigin = eastToday,
            savedPrecision = TemporalPrecision.DAY,
            savedInResults = true,
            today = westToday,
        )
        assertEquals(westToday, restored.currentOrigin)
        assertEquals(TemporalPhase.COCKPIT_READY, restored.phase)

        // Valid historical origin restores cleanly.
        val historical = TemporalDate(1989, 12, 23)
        val restoredHist = TemporalSession.startFresh(1L, westToday).restoreSavedOrigin(
            savedOrigin = historical,
            savedPrecision = TemporalPrecision.MONTH,
            savedInResults = true,
            today = westToday,
        )
        assertEquals(historical, restoredHist.currentOrigin)
        assertEquals(TemporalPhase.DESTINATION_RESULTS, restoredHist.phase)

        // withPresentDate after timezone rollback clamps future currentOrigin and exits future DESTINATION_RESULTS,
        // while preserving valid historical origins untouched.
        val futureInResults = TemporalSession.startFresh(1L, eastToday).copy(phase = TemporalPhase.DESTINATION_RESULTS)
        val resumed = futureInResults.withPresentDate(westToday)
        assertEquals(westToday, resumed.currentOrigin)
        assertEquals(TemporalPhase.COCKPIT_READY, resumed.phase)

        val histInResults = restoredHist.withPresentDate(westToday)
        assertEquals(historical, histInResults.currentOrigin)
        assertEquals(TemporalPhase.DESTINATION_RESULTS, histInResults.phase)

        // Rejected Warp from a fresh session whose origin became future after rollback must not retain future origin.
        val warpingFromEast = TemporalSession.startFresh(1L, eastToday).engageWarp(today = eastToday)
        val rejected = warpingFromEast.completeArrival(warpingFromEast.activeJourney!!.journeyId, today = westToday)
        assertEquals(westToday, rejected.currentOrigin)
        assertEquals(TemporalPhase.COCKPIT_READY, rejected.phase)
    }

    @Test fun filteredDiscoveryDerivesLocalFallbackWhenSharedIndexAbsentOrStale_D04() {
        // Absent index + platform filter -> must derive filtered local fallback (not return 0 hits!).
        assertEquals(
            LocalIndexAction.DERIVE_FILTERED_FALLBACK,
            decideLocalDateIndexAction(true, "nes", null, "v5:change:1:0", 1_000L, 0L, 30_000L),
        )
        // Unfiltered query with absent index -> rebuilds shared full index.
        assertEquals(
            LocalIndexAction.REBUILD_SHARED_INDEX,
            decideLocalDateIndexAction(true, null, null, "v5:change:1:0", 1_000L, 0L, 30_000L),
        )
        // Filtered query with matching fresh shared index -> reads persisted SQLite index directly.
        assertEquals(
            LocalIndexAction.USE_PERSISTED_INDEX,
            decideLocalDateIndexAction(true, "nes", "v5:change:1:0", "v5:change:1:0", 2_000L, 0L, 30_000L),
        )
        // Filtered query after library replacement -> derives filtered fallback immediately.
        assertEquals(
            LocalIndexAction.DERIVE_FILTERED_FALLBACK,
            decideLocalDateIndexAction(true, "nes", "v5:change:1:0", "v5:change:2:0", 3_000L, 0L, 30_000L),
        )
        // Failed snapshot read -> uses persisted index safely.
        assertEquals(
            LocalIndexAction.USE_PERSISTED_INDEX,
            decideLocalDateIndexAction(false, "nes", "v5:change:1:0", "v5:change:2:0", 3_000L, 0L, 30_000L),
        )
    }

    @Test fun pocketWatchArchiveSelectorHonorsExplicitRegionAndExcludesReissues_CFC006_CFC008() {
        fun rec(
            id: Long,
            region: String,
            year: Int,
            month: Int,
            eventType: String = "ORIGINAL_RELEASE",
            tier: HistoricalEvidenceTier = HistoricalEvidenceTier.B,
        ) = HistoricalArchiveRecord(
            releaseId = id, entityId = 1L, category = HistoricalCategory.GAME,
            title = "Super Mario World", originalTitle = null, originalLanguage = "en",
            platformId = "super-nintendo", region = region, edition = null,
            releaseType = if (eventType == "REISSUE") "BUDGET_REISSUE" else "PHYSICAL_PACKAGE",
            eventType = eventType, year = year, month = month, day = 21,
            datePrecision = HistoricalDatePrecision.EXACT_DAY,
            primaryProviderId = "madb", primaryRecordId = "M$id",
            primaryRecordUrl = "https://mediaarts-db.artmuseums.go.jp/",
            evidenceUrl = "https://mediaarts-db.artmuseums.go.jp/",
            verificationStatus = HistoricalVerificationStatus.SOURCED_SECONDARY,
            evidenceTier = tier, conflictStatus = HistoricalConflictStatus.NONE,
            lineageCount = 1, publisher = "Nintendo", developer = null, originalPrice = null,
            mediaUploadDate = null, contentFingerprint = "fp$id",
            primaryProviderName = "MADB", license = "CC0-1.0", attribution = "MADB",
        )
        val jpOriginal = rec(1L, "JP", 1990, 11, "ORIGINAL_RELEASE", HistoricalEvidenceTier.B)
        val naOriginal = rec(2L, "NA", 1991, 8, "ORIGINAL_RELEASE", HistoricalEvidenceTier.D)
        val jpReissue = rec(3L, "JP", 2002, 1, "REISSUE", HistoricalEvidenceTier.B)

        // CFC-006: Super Mario World (USA) must land on Aug 1991 (NA), NOT Nov 1990 (JP).
        val naPick = selectBestPocketWatchRecord(listOf(jpOriginal, naOriginal), "NA")
        assertEquals(1991, naPick?.year)
        assertEquals(8, naPick?.month)
        assertEquals("NA", naPick?.region)

        // Untagged ROM with disagreeing regional dates falls back honestly to YEAR_ONLY (no fabricated regional month).
        val untaggedPick = selectBestPocketWatchRecord(listOf(jpOriginal, naOriginal), null)
        assertEquals(1990, untaggedPick?.year)
        assertEquals(null, untaggedPick?.month)
        assertEquals(HistoricalDatePrecision.YEAR_ONLY, untaggedPick?.datePrecision)

        // CFC-008: Budget/digital REISSUE rows never override ORIGINAL_RELEASE rows.
        val origOverReissue = selectBestPocketWatchRecord(listOf(jpReissue, jpOriginal), "JP")
        assertEquals(1990, origOverReissue?.year)
        assertEquals("ORIGINAL_RELEASE", origOverReissue?.eventType)

        // ASTRA-RELEASE-010: Unmatched explicit NA ROM MUST NOT borrow JP's December 2005 month!
        val mkDsJp = rec(14590L, "JP", 2005, 12, "ORIGINAL_RELEASE", HistoricalEvidenceTier.B)
        val mkDsNaOrig = rec(14591L, "NA", 2005, 11, "ORIGINAL_RELEASE", HistoricalEvidenceTier.C)
        val mkDsNaReissue = rec(14592L, "NA", 2015, 4, "REISSUE", HistoricalEvidenceTier.C)
        assertNull("Unmatched US ROM must never borrow JP month", selectBestPocketWatchRecord(listOf(mkDsJp), "NA"))
        assertNull(
            "US reissue-only must never fall through to JP",
            selectBestPocketWatchRecord(listOf(mkDsJp, mkDsNaReissue), "NA"),
        )
        val mkDsNa = selectBestPocketWatchRecord(listOf(mkDsJp, mkDsNaOrig), "NA")
        assertEquals(2005, mkDsNa?.year)
        assertEquals(11, mkDsNa?.month)
        assertEquals("NA", mkDsNa?.region)
        // Over-16 pool: explicit NA row past index 16 must still be selected when present in candidate list.
        val over16 = (1L..20L).map { rec(it, "JP", 2005, 12) } + mkDsNaOrig
        assertEquals(11, selectBestPocketWatchRecord(over16, "NA")?.month)
        assertNull("Empty pool returns null", selectBestPocketWatchRecord(emptyList(), "NA"))
    }

    @Test fun combinedAndNonMainstreamTerritoryTagsNeverDecayToUntagged_ASTRA_RELEASE_001() {
        fun rom(id: String, title: String) = LibraryGamePreview(
            gameId = UUID.fromString(id),
            platformId = "nintendo-ds",
            title = title,
            titleSource = LibraryTitleSource.SOURCE_LABEL,
            unavailable = false,
            favorite = false,
            hidden = false,
            favoriteRevision = 0L,
            hiddenRevision = 0L,
            identityLinkRevision = 0L,
            editable = true,
        )
        val usaBrazil = rom("00000000-0000-0000-0000-000000000201", "Mario Kart DS (USA, Brazil).nds")
        val brazilOnly = rom("00000000-0000-0000-0000-000000000202", "Mario Kart DS (Brazil).nds")
        val chinaOnly = rom("00000000-0000-0000-0000-000000000203", "Mario Kart DS (China).nds")
        val usaUnknown = rom("00000000-0000-0000-0000-000000000204", "Mario Kart DS (USA, MysteryLand).nds")
        val revOnly = rom("00000000-0000-0000-0000-000000000205", "Mario Kart DS (Rev 1).nds")
        val langOnly = rom("00000000-0000-0000-0000-000000000206", "Mario Kart DS (En,Fr,De).nds")
        val japanRom = rom("00000000-0000-0000-0000-000000000207", "Mario Kart DS (Japan).nds")

        assertEquals(setOf("NA", "BR"), LocalOwnershipMatcher.extractExplicitRegions(usaBrazil.title))
        assertEquals(setOf("BR"), LocalOwnershipMatcher.extractExplicitRegions(brazilOnly.title))
        assertEquals(setOf("CN"), LocalOwnershipMatcher.extractExplicitRegions(chinaOnly.title))
        assertEquals(setOf("NA", "OTHER_GEO"), LocalOwnershipMatcher.extractExplicitRegions(usaUnknown.title))
        assertEquals(emptySet<String>(), LocalOwnershipMatcher.extractExplicitRegions(revOnly.title))
        assertEquals(emptySet<String>(), LocalOwnershipMatcher.extractExplicitRegions(langOnly.title))

        // Sole JP archive row MUST reject USA+Brazil, Brazil, China, and USA+Unknown!
        assertNull(LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(usaBrazil), "JP", setOf("JP")))
        assertNull(LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(brazilOnly), "JP", setOf("JP")))
        assertNull(LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(chinaOnly), "JP", setOf("JP")))
        assertNull(LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(usaUnknown), "JP", setOf("JP")))
        // USA+Brazil binds cleanly to NA, Japan binds cleanly to JP, revision-only binds to sole JP.
        assertEquals(
            usaBrazil.gameId,
            LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(usaBrazil), "NA", setOf("NA"))?.gameId,
        )
        assertEquals(
            japanRom.gameId,
            LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(japanRom), "JP", setOf("JP"))?.gameId,
        )
        assertEquals(
            revOnly.gameId,
            LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(revOnly), "JP", setOf("JP"))?.gameId,
        )
    }

    @Test fun archiveTruncationFlagTracksRawArchivePagingNotMixedCardCount_ASTRA_RELEASE_011() {
        val d = TemporalDate(2015, 5, 28)
        fun fakeCards(n: Int): List<TemporalGameMatch> = (1..n).map { i ->
            TemporalGameMatch(
                id = "c$i", title = "Title $i", platformId = "wii-u", platformName = "Wii U",
                releaseYear = 2015, inLibrary = false, matchState = MatchState.NotInLibrary,
                qid = null, scores = emptyList(), localGame = null, yearOnlyPrecision = false,
            )
        }
        // Complete page (10 of 10 raw rows, 9 grouped cards): MUST NOT claim truncation!
        val completeGrouped = TemporalQueryResult(
            journeyId = 1L, destination = d, precision = TemporalPrecision.MONTH, platformFilter = "wii-u",
            items = fakeCards(9), cachedPlatformsRead = 0, archiveReturnedCount = 10, totalArchiveMatches = 10,
        )
        assertFalse("10/10 raw rows grouped into 9 cards is NOT truncated", completeGrouped.archiveTruncated)

        // Real cut (220 of 225 raw rows) with 6 extra local cards (226 displayed): MUST STILL report truncated!
        val realCutWithExtras = TemporalQueryResult(
            journeyId = 1L, destination = d, precision = TemporalPrecision.YEAR, platformFilter = null,
            items = fakeCards(226), cachedPlatformsRead = 0, archiveReturnedCount = 220, totalArchiveMatches = 225,
        )
        assertTrue("220/225 raw rows must stay truncated even when items.size=226", realCutWithExtras.archiveTruncated)
    }

    @Test fun unmappedCountriesAndLanguageRuListsHandledAccurately_ASTRA_RELEASE_001_010_015() {
        fun rom(idx: Int, title: String) = LibraryGamePreview(
            gameId = UUID.fromString("00000000-0000-0000-0000-0000000003%02d".format(idx)),
            platformId = "nintendo-ds",
            title = title,
            titleSource = LibraryTitleSource.SOURCE_LABEL,
            unavailable = false,
            favorite = false,
            hidden = false,
            favoriteRevision = 0L,
            hiddenRevision = 0L,
            identityLinkRevision = 0L,
            editable = true,
        )
        val mkDsJp = HistoricalArchiveRecord(
            releaseId = 14421L, entityId = 14421L, category = HistoricalCategory.GAME,
            title = "Mario Kart DS", originalTitle = null, originalLanguage = "ja",
            platformId = "nintendo-ds", region = "JP", edition = null,
            releaseType = "PHYSICAL_PACKAGE", eventType = "ORIGINAL_RELEASE",
            year = 2005, month = 12, day = 8,
            datePrecision = HistoricalDatePrecision.EXACT_DAY,
            primaryProviderId = "madb", primaryRecordId = "M720001",
            primaryRecordUrl = "https://mediaarts-db.artmuseums.go.jp/id/M720001",
            evidenceUrl = "https://mediaarts-db.artmuseums.go.jp/id/M720001",
            verificationStatus = HistoricalVerificationStatus.SOURCED_SECONDARY,
            evidenceTier = HistoricalEvidenceTier.B, conflictStatus = HistoricalConflictStatus.NONE,
            lineageCount = 1, publisher = "Nintendo", developer = null, originalPrice = null,
            mediaUploadDate = null, contentFingerprint = "fp14421",
            primaryProviderName = "MADB", license = "CC0-1.0", attribution = "MADB",
        )

        // ASTRA-RELEASE-001 & 010: Standalone non-mainstream AND unknown countries MUST NEVER decay to untagged!
        val foreignCountries = listOf(
            "Singapore" to "SG",
            "Malaysia" to "MY",
            "Thailand" to "TH",
            "Vietnam" to "VN",
            "Philippines" to "PH",
            "Indonesia" to "ID",
            "Colombia" to "CO",
            "Peru" to "PE",
            "Atlantis" to "OTHER_GEO",
        )
        foreignCountries.forEachIndexed { idx, (country, expectedCode) ->
            val file = rom(idx + 1, "Mario Kart DS ($country).nds")
            val parsed = LocalOwnershipMatcher.extractExplicitRegions(file.title)
            assertEquals("Country $country must map explicitly", setOf(expectedCode), parsed)
            assertNull(
                "Country $country must NOT bind to JP PLAY",
                LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(file), "JP", setOf("JP")),
            )
            assertNull(
                "Country $country must NOT borrow JP December month in Pocket Watch",
                selectBestPocketWatchRecord(listOf(mkDsJp), parsed),
            )
        }

        // ASTRA-RELEASE-015: Language lists containing Ru/Uk MUST NOT create false Russia/region restrictions!
        val langCases = listOf(
            "Mario Kart DS (En,Fr,De,Es,It).nds",
            "Mario Kart DS (En,Fr,De,Es,It,Ru).nds",
            "Mario Kart DS (En,Ru).nds",
            "Mario Kart DS (en, ru).nds",
            "Mario Kart DS (EN,RU).nds",
            "Mario Kart DS (Ru).nds",
            "Mario Kart DS (En,Uk).nds",
            "Mario Kart DS (Rev 1).nds",
            "Mario Kart DS (Beta).nds",
            "Mario Kart DS (Disc 1).nds",
            "Mario Kart DS (1989).nds",
        )
        langCases.forEachIndexed { idx, title ->
            val file = rom(30 + idx, title)
            val parsed = LocalOwnershipMatcher.extractExplicitRegions(file.title)
            assertEquals("Non-territory tag $title must stay empty", emptySet<String>(), parsed)
            assertEquals(
                "Untagged/language-only $title binds single-region JP",
                file.gameId,
                LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(file), "JP", setOf("JP"))?.gameId,
            )
            assertEquals(12, selectBestPocketWatchRecord(listOf(mkDsJp), parsed)?.month)
        }

        // Explicit Russia, UK, and region + language combinations preserved accurately.
        assertEquals(setOf("RU"), LocalOwnershipMatcher.extractExplicitRegions("Mario Kart DS (Russia).nds"))
        assertEquals(setOf("EU"), LocalOwnershipMatcher.extractExplicitRegions("Mario Kart DS (UK).nds"))
        assertEquals(setOf("JP"), LocalOwnershipMatcher.extractExplicitRegions("Mario Kart DS (Japan) (En,Ru).nds"))
        assertEquals(
            setOf("NA", "EU"),
            LocalOwnershipMatcher.extractExplicitRegions("Mario Kart DS (USA, Europe) (En,Fr,De,Es,It,Ru).nds"),
        )
        val russiaFile = rom(60, "Mario Kart DS (Russia).nds")
        assertNull(LocalOwnershipMatcher.resolveUnambiguousOwner(listOf(russiaFile), "JP", setOf("JP")))
        assertNull(selectBestPocketWatchRecord(listOf(mkDsJp), setOf("RU")))
    }

    @Test fun readableHistoricalTitleAndKanaVoicingPreserved_ASTRA_RELEASE_013() {
        // Latin passes through untouched.
        assertEquals("Golden Axe", readableHistoricalTitle("Golden Axe", listOf("Goruden Akkusu")))
        // Source-attested Latin alias from MADB/GPS preferred for non-Latin script.
        assertEquals("Akumajo Densetsu", readableHistoricalTitle("悪魔城伝説", listOf("Akumajo Densetsu")))
        // Pure Kana with no alias transliterates deterministically via Modified Hepburn.
        assertEquals("Supa Mario Burazazu", readableHistoricalTitle("スーパー・マリオ・ブラザーズ"))
        assertEquals("Supamarioburazazu", readableHistoricalTitle("スーパーマリオブラザーズ"))
        // Kanji with NO alias stays verbatim (never fabricates a translation).
        assertEquals("悪魔城伝説", readableHistoricalTitle("悪魔城伝説"))
        assertFalse(isReadableEnglishDisplay("謎の村雨城 オリジナル・サウンドトラック"))
        assertTrue(isReadableEnglishDisplay("Down Comes the Hammer — Real Life"))
        // Japanese Yen price formatting & official corporate publisher English names (zero fabrication).
        assertEquals("¥5,040 (tax incl.)", readableHistoricalPrice("¥5040円(税込)"))
        assertEquals("¥5,900 (pre-tax)", readableHistoricalPrice("¥5900円(税抜)"))
        assertEquals("Open price", readableHistoricalPrice("オープン価格"))
        assertEquals("$49.99", readableHistoricalPrice("$49.99"))
        assertEquals("Nintendo", readableHistoricalPublisher("任天堂株式会社"))
        assertEquals("Sony Computer Entertainment", readableHistoricalPublisher("株式会社ソニー・コンピュータエンタテインメント"))
        assertEquals("Electronic Arts", readableHistoricalPublisher("エレクトロニック・アーツ株式会社"))
        assertEquals("Sofel", readableHistoricalPublisher("ソフエル"))
        assertEquals("Sunsoft", readableHistoricalPublisher("サンソフト"))
        assertNull(readableHistoricalPublisher("未知出版社", omitUnmappedKanji = true))
        // NFC Japanese kana voicing preserved in normalizeArchiveTitle while Latin accents still fold.
        assertNotEquals(
            HistoricalIntegrityRules.normalizeArchiveTitle("が"),
            HistoricalIntegrityRules.normalizeArchiveTitle("か"),
        )
        assertNotEquals(
            HistoricalIntegrityRules.normalizeArchiveTitle("パ"),
            HistoricalIntegrityRules.normalizeArchiveTitle("ハ"),
        )
        assertEquals("pokemon", HistoricalIntegrityRules.normalizeArchiveTitle("Pokémon"))
    }

    @Test fun newspaperGamesPaginationMathMatches12CardsPerBroadsheetPage() {
        assertEquals(1, newspaperGamePageCount(0))
        assertEquals(4, newspaperTotalPages(0))
        assertEquals(1, newspaperGamePageCount(12))
        assertEquals(4, newspaperTotalPages(12))
        assertEquals(2, newspaperGamePageCount(13))
        assertEquals(5, newspaperTotalPages(13))
        assertEquals(19, newspaperGamePageCount(218))
        assertEquals(22, newspaperTotalPages(218))
        assertEquals("Carnival", cleanNewspaperGameTitle("Carnival (1982) [a1].col"))
        assertEquals("Cosmic Avenger", cleanNewspaperGameTitle("Cosmic Avenger (1982) (Universal) [a1].col"))
        assertEquals("E.T. the Extra-Terrestrial", cleanNewspaperGameTitle("E.T. the Extra-Terrestrial"))
        // Responsive card column breakpoints without nested BoxWithConstraints/IntrinsicSize.
        assertEquals(3, newspaperCardGridColumns(640f))
        assertEquals(3, newspaperCardGridColumns(476f))
        assertEquals(2, newspaperCardGridColumns(360f))
        assertEquals(1, newspaperCardGridColumns(260f))
        // Half-screen page-turn sound latch: plays ONCE at 50% curl, never repeats when rocking back and forth.
        val latch = PageTurnSoundLatch(initialPage = 0)
        assertFalse(latch.onPagerSample(0, 0.25f, settledPage = 0, scrollInProgress = true))
        assertFalse(latch.onPagerSample(0, 0.49f, settledPage = 0, scrollInProgress = true))
        // Crosses half screen -> fires ONCE right in the middle of the flip!
        assertTrue(latch.onPagerSample(1, -0.49f, settledPage = 0, scrollInProgress = true))
        // Rocking back and forth across 50% repeatedly -> stays completely silent!
        assertFalse(latch.onPagerSample(0, 0.48f, settledPage = 0, scrollInProgress = true))
        assertFalse(latch.onPagerSample(1, -0.48f, settledPage = 0, scrollInProgress = true))
        assertFalse(latch.onPagerSample(0, 0.40f, settledPage = 0, scrollInProgress = true))
        assertFalse(latch.onPagerSample(1, -0.10f, settledPage = 0, scrollInProgress = true))
        // Settles on page 1 -> rearms cleanly without double-playing!
        assertFalse(latch.onPagerSample(1, 0.0f, settledPage = 1, scrollInProgress = false))
        // Next flip to page 2 -> fires ONCE again at 50% curl!
        assertFalse(latch.onPagerSample(1, 0.30f, settledPage = 1, scrollInProgress = true))
        assertTrue(latch.onPagerSample(2, -0.49f, settledPage = 1, scrollInProgress = true))
        assertFalse(latch.onPagerSample(2, 0.0f, settledPage = 2, scrollInProgress = false))
    }
}
