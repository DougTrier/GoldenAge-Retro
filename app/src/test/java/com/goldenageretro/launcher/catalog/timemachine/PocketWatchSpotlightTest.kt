/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketWatchSpotlightTest {

    @Test fun parseHistoricalDayValidatesCalendarAndRejectsPlaceholders() {
        assertEquals(14, parseHistoricalDay("2005-11-14"))
        assertEquals(11, parseHistoricalDay("19950311T000000"))
        assertEquals(29, parseHistoricalDay("1996-02-29"))
        assertNull("Non-leap Feb 29 must be rejected", parseHistoricalDay("1995-02-29"))
        assertNull("Invalid Feb 30 must be rejected", parseHistoricalDay("1991-02-30"))
        assertNull("Year-only has no exact day", parseHistoricalDay("1989"))
        assertNull("Unverified ES Jan 1 timestamp placeholder must not fabricate Jan 1", parseHistoricalDay("19910101T000000"))
    }

    @Test fun formatSpotlightDateDisplayHonorsActualPrecision() {
        assertEquals("November 14, 2005", formatSpotlightDateDisplay(2005, 11, 14, isEraEstimate = false))
        assertEquals("November 2005", formatSpotlightDateDisplay(2005, 11, null, isEraEstimate = false))
        assertEquals("1991", formatSpotlightDateDisplay(1991, null, null, isEraEstimate = false))
        assertEquals("Est. 1985 Hardware Era", formatSpotlightDateDisplay(1985, 10, null, isEraEstimate = true))
    }

    @Test fun partitionDailyAndMonthlyNewsSeparatesSameDayFromMonthlyRoundup() {
        val part = partitionDailyAndMonthlyNews(
            year = 2005,
            month = 11,
            day = 14,
            monthName = "November",
            onThisDayEvents = listOf("Nov 14 — NASA announces lunar crater survey findings."),
            monthlyEvents = listOf(
                "Nov 14 — Nintendo launches Wi-Fi Connection alongside Mario Kart DS.",
                "Nov 22 — Xbox 360 launches in North America.",
                "Nov 28 — First partial face transplant performed in France.",
            ),
        )
        assertEquals("On This Day — November 14, 2005", part.exactDayHeading)
        assertEquals("Also In November 2005 (Monthly Roundup)", part.monthlyHeading)
        assertNull(part.exactDayEmptyNote)
        assertEquals(2, part.exactDayEvents.size)
        assertEquals(2, part.monthlyRoundupEvents.size)
        assertTrue(part.monthlyRoundupEvents.none { it.startsWith("Nov 14") })
    }

    @Test fun partitionDailyAndMonthlyNewsNeverPretendsMonthlyItemHappenedOnReleaseDay() {
        val part = partitionDailyAndMonthlyNews(
            year = 1995,
            month = 3,
            day = 11,
            monthName = "March",
            onThisDayEvents = emptyList(),
            monthlyEvents = listOf(
                "Mar 20 — Tokyo subway sarin attack occurs.",
                "Mar 27 — 67th Academy Awards held in Los Angeles.",
            ),
        )
        assertEquals("On This Day — March 11, 1995", part.exactDayHeading)
        assertEquals("In March 1995 (Monthly Roundup)", part.monthlyHeading)
        assertNotNull(part.exactDayEmptyNote)
        assertTrue(part.exactDayEvents.isEmpty())
        assertEquals(2, part.monthlyRoundupEvents.size)
    }

    @Test fun partitionDailyAndMonthlyNewsKeepsMonthlyLabelWhenNoExactDay() {
        val part = partitionDailyAndMonthlyNews(
            year = 1982,
            month = 12,
            day = null,
            monthName = "December",
            onThisDayEvents = emptyList(),
            monthlyEvents = listOf("Dec 2 — First artificial heart implanted."),
        )
        assertNull(part.exactDayHeading)
        assertEquals("In The News — December 1982 (Monthly Edition)", part.monthlyHeading)
        assertNull(part.exactDayEmptyNote)
        assertEquals(1, part.monthlyRoundupEvents.size)
    }

    @Test fun validatedOnlineGameProfileAcceptsGameAndRejectsNonGameOrUnsafeUrl() {
        val parsed = buildValidatedOnlineGameProfile(
            pageType = "standard",
            articleTitle = "Mario Kart DS",
            description = "2005 kart racing video game",
            extract = "Mario Kart DS is a 2005 kart racing video game developed and published by Nintendo for the Nintendo DS.",
            rawDesktopUrl = "https://en.wikipedia.org/wiki/Mario_Kart_DS",
            gameTitle = "Mario Kart DS",
            platformName = "Nintendo DS",
        )
        assertNotNull(parsed)
        assertEquals("Mario Kart DS", parsed?.articleTitle)
        assertEquals("https://en.wikipedia.org/wiki/Mario_Kart_DS", parsed?.wikipediaUrl)

        assertNull(
            buildValidatedOnlineGameProfile(
                pageType = "disambiguation",
                articleTitle = "Doom",
                description = "Topics referred to by the same term",
                extract = "Doom may refer to: Doom (1993 video game), a first-person shooter.",
                rawDesktopUrl = "https://en.wikipedia.org/wiki/Doom",
                gameTitle = "Doom",
                platformName = "MS-DOS",
            ),
        )

        assertNull(
            buildValidatedOnlineGameProfile(
                pageType = "standard",
                articleTitle = "Jousting",
                description = "Medieval martial sport",
                extract = "Jousting is a medieval martial game between two horsemen wielding lances with blunted tips.",
                rawDesktopUrl = "https://en.wikipedia.org/wiki/Jousting",
                gameTitle = "Joust",
                platformName = "Atari 2600",
            ),
        )

        assertNull(
            buildValidatedOnlineGameProfile(
                pageType = "standard",
                articleTitle = "Mario Kart DS",
                description = "2005 video game",
                extract = "Mario Kart DS is a 2005 kart racing video game developed and published by Nintendo for the Nintendo DS.",
                rawDesktopUrl = "https://evil.example/Mario_Kart_DS",
                gameTitle = "Mario Kart DS",
                platformName = "Nintendo DS",
            ),
        )
    }

    @Test fun filterExactYearOnThisDayEventsKeepsOnlyTargetYear() {
        val parsed = filterExactYearOnThisDayEvents(
            entries = listOf(
                1969 to "Apollo 12 launches toward the Moon from Kennedy Space Center.",
                2005 to "Nintendo launches Nintendo Wi-Fi Connection for Nintendo DS.",
                2005 to "Major astronomy milestone announced on November 14, 2005.",
            ),
            targetYear = 2005,
            monthName = "November",
            day = 14,
        )
        assertEquals(2, parsed.size)
        assertTrue(parsed.all { it.startsWith("Nov 14 — ") })
        assertTrue(parsed.none { it.contains("Apollo 12") })
    }

    @Test fun buildSpotlightReferenceLinksSanitizesAndIncludesVerifiedTargets() {
        val sampleGame = LibraryGamePreview(
            gameId = UUID.randomUUID(),
            platformId = "snes",
            title = "Chrono Trigger (USA)",
            titleSource = LibraryTitleSource.SOURCE_LABEL,
            unavailable = false,
            favorite = false,
            hidden = false,
            favoriteRevision = 0L,
            hiddenRevision = 0L,
            identityLinkRevision = 0L,
            editable = true,
        )
        val focus = PocketWatchGameFocus(
            game = sampleGame,
            displayTitle = "Chrono Trigger",
            platformId = "snes",
            platformName = "Super Nintendo",
            releaseYear = 1995,
            releaseMonth = 3,
            releaseDay = 11,
            datePrecision = HistoricalDatePrecision.EXACT_DAY,
            isEraEstimate = false,
            releaseDateDisplay = "March 11, 1995",
            evidenceLinks = listOf(
                HistoricalEvidenceRecord(
                    evidenceId = 1L,
                    releaseId = 1L,
                    providerId = "evil",
                    providerName = "Untrusted",
                    providerRecordId = "bad",
                    lineageGroup = "evil",
                    evidenceTier = HistoricalEvidenceTier.C,
                    assertedYear = 1995,
                    assertedMonth = 3,
                    assertedDay = 11,
                    assertedPrecision = HistoricalDatePrecision.EXACT_DAY,
                    recordUrl = "javascript:alert(1)",
                    originalEvidenceUrl = null,
                    license = "CC0",
                    attribution = "",
                ),
            ),
        )
        val profile = PocketWatchOnlineProfile(
            summary = "Chrono Trigger is a 1995 role-playing video game developed and published by Square.",
            articleTitle = "Chrono Trigger",
            wikipediaUrl = "https://en.wikipedia.org/wiki/Chrono_Trigger",
            fromCache = true,
        )
        val links = buildSpotlightReferenceLinks(focus, profile)
        assertTrue(links.any { it.url == "https://en.wikipedia.org/wiki/Chrono_Trigger" })
        assertTrue(links.any { it.url.startsWith("https://www.youtube.com/results?search_query=") })
        assertFalse(links.any { it.url.startsWith("javascript:") })
    }

    @Test fun trimAtSentenceBoundaryNeverEndsMidClause() {
        val sample = "Mario Kart 64 is a 1996 kart racing game for the Nintendo 64. " +
            "Developed and published by Nintendo, it is the second installment in the series. " +
            "Tracks contain obstacles to slow the player down and item boxes which give the player power-ups to aid them."
        val trimmed = trimAtSentenceBoundary(sample, maxChars = 160)
        assertTrue("Expected complete sentence ending, got: $trimmed", trimmed.endsWith("."))
        assertFalse(trimmed.contains("to aid"))
    }

    @Test fun spotlightFocusSerializationRoundTripsAcrossActivityRecreation() {
        val game = LibraryGamePreview(
            gameId = UUID.randomUUID(),
            platformId = "snes",
            title = "Super Mario World (USA)",
            titleSource = LibraryTitleSource.SOURCE_LABEL,
            unavailable = false,
            favorite = true,
            hidden = false,
            favoriteRevision = 0L,
            hiddenRevision = 0L,
            identityLinkRevision = 0L,
            editable = true,
        )
        val original = PocketWatchGameFocus(
            game = game,
            displayTitle = "Super Mario World",
            platformId = "snes",
            platformName = "Super Nintendo",
            releaseYear = 1991,
            releaseMonth = 8,
            releaseDay = 23,
            datePrecision = HistoricalDatePrecision.EXACT_DAY,
            isEraEstimate = false,
            releaseDateDisplay = "August 23, 1991",
            localDescription = "Classic platformer.",
            publisher = "Nintendo",
            genre = "Platform",
            coverUriString = "content://example/cover.png",
        )
        val restored = deserializeSpotlightFocus(serializeSpotlightFocus(original))
        assertNotNull(restored)
        assertEquals(original.game.gameId, restored?.game?.gameId)
        assertEquals(original.displayTitle, restored?.displayTitle)
        assertEquals(original.releaseYear, restored?.releaseYear)
        assertEquals(original.releaseMonth, restored?.releaseMonth)
        assertEquals(original.releaseDay, restored?.releaseDay)
        assertEquals(true, restored?.hasExactDay)
        assertEquals(true, restored?.game?.favorite)
        assertEquals("content://example/cover.png", restored?.coverUriString)
        assertNull(deserializeSpotlightFocus(emptyList()))
    }

    @Test fun percentDecodeAndCandidateSlugsPreventDoubleEncodingAndKeepBaseSlug() {
        assertEquals("Pokémon_Red_and_Blue", percentDecodeUrlSegment("Pok%C3%A9mon_Red_and_Blue"))
        assertEquals("Tony_Hawk's_Pro_Skater", percentDecodeUrlSegment("Tony_Hawk%27s_Pro_Skater"))
        assertEquals("C++", percentDecodeUrlSegment("C++"))

        val game = LibraryGamePreview(
            gameId = UUID.randomUUID(),
            platformId = "gb",
            title = "Pokémon Red",
            titleSource = LibraryTitleSource.SOURCE_LABEL,
            unavailable = false,
            favorite = false,
            hidden = false,
            favoriteRevision = 0L,
            hiddenRevision = 0L,
            identityLinkRevision = 0L,
            editable = true,
        )
        val archive = HistoricalArchiveRecord(
            releaseId = 1L, entityId = 1L, category = HistoricalCategory.GAME, title = "Pokémon Red",
            originalTitle = null, originalLanguage = null, platformId = "gb", region = "NA",
            edition = null, releaseType = "retail", eventType = "release", year = 1998, month = 9, day = 28,
            datePrecision = HistoricalDatePrecision.EXACT_DAY,
            verificationStatus = HistoricalVerificationStatus.VERIFIED_CORROBORATED,
            evidenceTier = HistoricalEvidenceTier.B, conflictStatus = HistoricalConflictStatus.NONE,
            primaryProviderId = "wp", primaryProviderName = "Wikipedia", primaryRecordId = "wp1",
            primaryRecordUrl = "https://en.wikipedia.org/wiki/Pok%C3%A9mon_Red_and_Blue",
            evidenceUrl = null, lineageCount = 1, publisher = "Nintendo", developer = "Game Freak",
            originalPrice = null, mediaUploadDate = null, license = "CC-BY-SA", attribution = "Wikipedia",
            contentFingerprint = "fp",
        )
        val focus = PocketWatchGameFocus(
            game = game, displayTitle = "Pokémon Red", platformId = "gb", platformName = "Game Boy",
            releaseYear = 1998, releaseMonth = 9, releaseDay = 28,
            datePrecision = HistoricalDatePrecision.EXACT_DAY, isEraEstimate = false,
            releaseDateDisplay = "September 28, 1998", archiveRecord = archive,
        )
        val slugs = PocketWatchSpotlightLoader.buildCandidateWikipediaSlugs(focus)
        assertEquals("Pokémon_Red_and_Blue", slugs.first())
        assertTrue("Base slug must not be evicted by archive slug", slugs.contains("Pokémon_Red"))
    }

    @Test fun parseAtomicDateRejectsAllUnverifiedJan1PlaceholdersAndClampsFutureDates() {
        assertNull(parseAtomicHistoricalDate("1991-01-01"))
        assertNull(parseAtomicHistoricalDate("19910101"))
        assertNull(parseAtomicHistoricalDate("19910101T000000"))
        assertEquals(ParsedExactDate(1995, 3, 11), parseAtomicHistoricalDate("1995-3-11"))

        val today = TemporalDate(2026, 6, 15)
        val (y, m, d) = clampDateToToday(2026, 11, 20, today = today)
        assertEquals(2026, y)
        assertEquals(6, m)
        assertNull("Future day in clamped current month must not survive", d)
        val (_, m2, d2) = clampDateToToday(2026, 11, 10, today = today)
        assertEquals(6, m2)
        assertNull("Day from clamped future month must never transfer to today's month", d2)
    }

    @Test fun offlineAndFailedDailyWireNeverClaimsVerifiedEmptyHistory() {
        val offline = partitionDailyAndMonthlyNews(
            year = 1995, month = 3, day = 11, monthName = "March",
            onThisDayEvents = emptyList(), monthlyEvents = emptyList(),
            dailyWireStatus = DailyWireStatus.OFFLINE,
        )
        assertTrue(offline.exactDayEmptyNote.orEmpty().contains("Offline mode"))
        assertFalse(offline.exactDayEmptyNote.orEmpty().contains("shown below"))

        val failed = partitionDailyAndMonthlyNews(
            year = 1995, month = 3, day = 11, monthName = "March",
            onThisDayEvents = emptyList(), monthlyEvents = listOf("Mar 20 — Example."),
            dailyWireStatus = DailyWireStatus.FAILED,
        )
        assertTrue(failed.exactDayEmptyNote.orEmpty().contains("unavailable"))
        assertTrue(failed.exactDayEmptyNote.orEmpty().contains("monthly roundup shown below"))

        val now = 10_000_000_000L
        assertTrue(isFreshNegativeSentinel(now - 3_600_000L, nowMs = now))
        assertFalse(isFreshNegativeSentinel(now - SPOTLIGHT_NEGATIVE_TTL_MS - 1L, nowMs = now))
    }
}
