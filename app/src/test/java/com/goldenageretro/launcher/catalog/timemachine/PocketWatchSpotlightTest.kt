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
}
