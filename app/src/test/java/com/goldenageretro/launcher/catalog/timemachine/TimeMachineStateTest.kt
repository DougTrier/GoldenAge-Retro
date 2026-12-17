/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeMachineStateTest {
    @Test fun androidReleaseUsesExactPackageAndRejectsAmbiguousOrInventedDates() {
        val record = "app.racing|2013-08-22|https://one.example|https://two.example"
        assertEquals("2013-08-22", androidReleaseDate("app.racing", sequenceOf(record)))
        assertEquals("2019-03", androidReleaseDate("app.racing", sequenceOf(record.replace("2013-08-22", "2019-03"))))
        assertNull(androidReleaseDate("app.racing.demo", sequenceOf(record)))
        assertNull(androidReleaseDate("app.racing", sequenceOf(record, record)))
        assertNull(androidReleaseDate("app.racing", sequenceOf(record.replace("08-22", "02-31"))))
        for (platform in listOf(null, "android")) {
            val fallback = resolveGameHistoricalTarget("Undated", platform, null, null, null)
            assertTrue(fallback.isEraEstimate)
            assertEquals(TemporalDate.today().year, fallback.year)
            assertNull(fallback.month)
        }
    }

    @Test fun newspaperTitleAndDatelineFollowCommittedPrecision() {
        val date = TemporalDate(2000, 2, 29)
        val year = NewspaperIssueDate(date, TemporalPrecision.YEAR)
        assertEquals("Year in Review", year.title)
        assertEquals("2000", year.dateline)
        assertNull(year.month)
        assertNull(year.day)
        val month = NewspaperIssueDate(date, TemporalPrecision.MONTH)
        assertEquals("Month in Review", month.title)
        assertEquals("FEB 2000", month.dateline)
        assertEquals("FEBRUARY 2000 EDITION", month.editionLabel)
        assertNull(month.day)
        val day = NewspaperIssueDate(date, TemporalPrecision.DAY)
        assertEquals("Day in Review", day.title)
        assertEquals("FEB 29, 2000", day.dateline)
        assertEquals("FEBRUARY 29, 2000 DAILY EDITION", day.editionLabel)
        val decade = NewspaperIssueDate(TemporalDate(1997, 12, 1), TemporalPrecision.DECADE)
        assertEquals("Decade in Review", decade.title)
        assertEquals("1990s", decade.dateline)
        assertNull(decade.month)
        assertNull(decade.day)
    }


    @Test fun freshSessionAlwaysStartsAtPresentAndDestinationChangesNeverMutateOrigin() {
        val today = TemporalDate(2026, 12, 13)
        val s0 = TemporalSession.startFresh(sessionId = 1L, today = today)
        assertEquals(today, s0.currentOrigin)
        assertEquals(today, s0.selectedDestination)
        assertFalse(s0.destinationSelected)

        val s1 = s0.selectDestination(TemporalDate(1985, 7, 15))
        assertEquals("Origin MUST stay present until arrival", today, s1.currentOrigin)
        assertEquals(TemporalDate(1985, 7, 15), s1.selectedDestination)
        assertTrue(s1.destinationSelected)
    }

    @Test fun chainedJourneysOriginateFromLastArrivedDestinationAndReopenResetsToPresent() {
        val today = TemporalDate(2026, 12, 13)
        var s = TemporalSession.startFresh(1L, today)

        // Trip 1: Dec 13, 2026 -> July 1985
        s = s.selectDestination(TemporalDate(1985, 7, 1)).engageWarp()
        val j1 = s.activeJourney!!
        assertTrue("Traveling backward has negative direction", j1.direction < 0)
        assertEquals(2026, j1.interpolatedYear(0f))
        assertEquals(1985, j1.interpolatedYear(1f))
        s = s.completeArrival(j1.journeyId)
        assertEquals(TemporalDate(1985, 7, 1), s.currentOrigin)
        assertFalse(s.destinationSelected)
        assertEquals(TemporalPhase.DESTINATION_RESULTS, s.phase)

        // Trip 2: July 1985 -> September 1996 (originates from July 1985, NOT 2026!)
        s = s.openCockpit().selectDestination(TemporalDate(1996, 9, 1)).engageWarp()
        val j2 = s.activeJourney!!
        assertEquals(TemporalDate(1985, 7, 1), j2.origin)
        assertTrue("Traveling forward has positive direction", j2.direction > 0)
        s = s.completeArrival(j2.journeyId)
        assertEquals(TemporalDate(1996, 9, 1), s.currentOrigin)

        // Automatic Return lever returns from 1996 back to actual present date
        s = s.openCockpit().engageAutomaticReturn(today)
        val ret = s.activeJourney!!
        assertTrue(ret.isAutomaticReturn)
        assertEquals(TemporalDate(1996, 9, 1), ret.origin)
        assertEquals(today, ret.destination)
        s = s.completeArrival(ret.journeyId)
        assertEquals(today, s.currentOrigin)
        assertEquals(TemporalPhase.COCKPIT_READY, s.phase)

        // Reentering Discover starts a brand-new session at present
        val reopened = TemporalSession.startFresh(2L, today)
        assertEquals(today, reopened.currentOrigin)
    }

    @Test fun cancelledWarpPreservesPreviousOriginAndRejectsStaleJourneyIds() {
        val today = TemporalDate(2026, 12, 13)
        val s0 = TemporalSession.startFresh(1L, today).selectDestination(TemporalDate(1989, 4, 21)).engageWarp()
        val oldId = s0.activeJourney!!.journeyId
        val aborted = s0.abortJourney()
        assertEquals(today, aborted.currentOrigin)
        assertNull(aborted.activeJourney)
        // Stale arrival callback must be ignored
        val afterStale = aborted.completeArrival(oldId)
        assertEquals(today, afterStale.currentOrigin)
    }

    @Test fun preVideoGameEraTriggersAnomalyWithoutCommittingInvalidOrigin() {
        val origin1991 = TemporalDate(1991, 8, 23)
        var s = TemporalSession.startFresh(1L, TemporalDate(2026, 12, 13))
            .selectDestination(origin1991).engageWarp()
        s = s.completeArrival(s.activeJourney!!.journeyId).openCockpit()
        assertEquals(origin1991, s.currentOrigin)

        // Dial back to 1850 (pre-video-game era!)
        val warping = s.selectDestination(TemporalDate(1850, 5, 1)).engageWarp(easterEggsEnabled = true)
        val j = warping.activeJourney!!
        assertTrue(j.isPreGamingAnomaly)
        assertNotNull(j.anomalyKind)

        val anomaly = warping.completeArrival(j.journeyId)
        assertEquals(TemporalPhase.TEMPORAL_ANOMALY, anomaly.phase)
        assertEquals("Invalid pre-gaming year must NEVER replace origin", origin1991, anomaly.currentOrigin)
        assertEquals(1, anomaly.anomalyCount)
        // Replaying completeArrival on an already-anomalous session must be idempotent (ASTRA-V01)
        val replayed = anomaly.completeArrival(j.journeyId)
        assertEquals(1, replayed.anomalyCount)

        val today = TemporalDate(2026, 12, 13)
        val recovered = anomaly.recoverFromAnomalyToPresent(j.journeyId, today)
        assertEquals(TemporalPhase.COCKPIT_READY, recovered.phase)
        assertEquals(today, recovered.currentOrigin)
        assertEquals(today, recovered.selectedDestination)
        assertNull(recovered.activeJourney)
    }

    @Test fun impossibleCalendarDatesNormalizeCleanlyWithLeapYears() {
        assertEquals(TemporalDate(2024, 2, 29), TemporalDate(2024, 2, 31).normalized())
        assertEquals(TemporalDate(2023, 2, 28), TemporalDate(2023, 2, 29).normalized())
        assertEquals(TemporalDate(1985, 4, 30), TemporalDate(1985, 4, 31).normalized())
        assertTrue(releaseYearMatchesDestination(1985, TemporalDate(1989, 1, 1), TemporalPrecision.DECADE))
        assertFalse(releaseYearMatchesDestination(1990, TemporalDate(1989, 1, 1), TemporalPrecision.DECADE))
        assertTrue(releaseYearMatchesDestination(1985, TemporalDate(1985, 7, 15), TemporalPrecision.MONTH))
        assertFalse(releaseYearMatchesDestination(null, TemporalDate(1985, 7, 15), TemporalPrecision.YEAR))
    }

    @Test fun historicalYearParsersAndEraPlatformsWorkFor1989() {
        assertEquals(1989, parseHistoricalYear("1989"))
        assertEquals(1989, parseHistoricalYear("1989-12-15"))
        assertEquals(1989, parseHistoricalYear("19891215T000000"))
        assertEquals(12, parseHistoricalMonth("1989-12-15"))
        assertEquals(12, parseHistoricalMonth("19891215T000000"))
        assertEquals(null, parseHistoricalMonth("1989"))
        assertEquals(1989, extractYearFromTitle("Tetris (1989) (USA).gb"))
        assertEquals(null, extractYearFromTitle("Super Mario Bros. (USA).nes"))
        val plats1989 = eraPlatformsForYear(1989)
        assertTrue("1989 must include NES", "nes" in plats1989)
        assertTrue("1989 must include Game Boy", "gameboy" in plats1989)
        assertTrue("1989 must include Sega Genesis", "mega-drive" in plats1989)
        val songDetail = TimeMachineAlmanac.detailForSong("Madonna - Like a Prayer", 1989)
        assertTrue(songDetail.actions.isNotEmpty() && songDetail.actions.all { it.url.startsWith("https://") })
        val movieDetail = TimeMachineAlmanac.detailForMovie("Batman", 1989)
        assertTrue(movieDetail.actions.isNotEmpty() && movieDetail.actions.all { it.url.startsWith("https://") })
        val sysDetail = TimeMachineAlmanac.detailForSystem(AlmanacSystemPrice("Nintendo Game Boy", "$89.99"), 1989)
        assertTrue(sysDetail.actions.isNotEmpty() && sysDetail.actions.all { it.url.startsWith("https://") })
    }

    @Test fun bundledYearInReviewAlmanacCoversEveryYear1958To2026WithHttpsLinks() {
        val raw = com.goldenageretro.launcher.SourceRule.structural(
            "src/main/assets/time-machine/year_almanac.json",
            rule = "almanac-1958-2026-coverage",
        )
        for (year in 1958..2026) {
            assertTrue("Missing Year in Review entry for $year", "\"year\": $year" in raw)
            val links = TimeMachineAlmanac.buildCuratedLinks(year)
            assertTrue("Links empty for $year", links.size >= 4)
            assertTrue("All links must be https for $year", links.all { it.url.startsWith("https://") })
        }
        assertTrue("1989 entry must list Nintendo Game Boy", "Nintendo Game Boy" in raw)
        assertTrue("1989 entry must list Sega Genesis", "Sega Genesis" in raw)
        // Future-proofing: January 2027 and 2035 must generate live editions cleanly without clamping back to 2026
        val fut2027 = TimeMachineAlmanac.futureProofRecord(2027)
        assertEquals(2027, fut2027.year)
        assertTrue(fut2027.links.all { it.url.contains("2027") && it.url.startsWith("https://") })
        val fut2035 = TimeMachineAlmanac.futureProofRecord(2035)
        assertEquals(2035, fut2035.year)
        assertTrue(fut2035.links.all { it.url.contains("2035") && it.url.startsWith("https://") })
    }

    @Test fun monthlyWikipediaEventsParserSeparatesMonthsAndHandlesSubBullets() {
        val sample = """
            == Events ==
            === January ===
            * [[Super Bowl III|January 12]] – The [[New York Jets]] defeat the [[Baltimore Colts (1947–1950)|Baltimore Colts]] 16–7 in Miami.<ref>{{cite news|title=Jets Win}}</ref>
            === August ===
            * [[August 2]] – U.S. President [[Richard Nixon]] visits [[Romania]], becoming the first incumbent U.S. president to visit a communist nation.
            * [[August 15]]
            ** The [[Woodstock]] Music & Art Fair opens in [[Bethel, New York]], drawing more than 400,000 attendees.<ref name="ws"/>
            ** [[File:Woodstock.jpg|thumb|Crowd]]
            === December ===
            * [[December 2]] – The [[Boeing 747]] jumbo jet makes its first passenger flight with 191 people aboard.
            === Date unknown ===
            * Undated trivia item that must not leak into December.
        """.trimIndent()

        val parsed = TimeMachineAlmanac.parseYearEventsByMonth(sample)
        assertEquals(setOf(1, 8, 12), parsed.keys)

        val jan = parsed[1].orEmpty()
        val aug = parsed[8].orEmpty()
        val dec = parsed[12].orEmpty()

        assertTrue("Jan should include Super Bowl III: $jan", jan.any { it.contains("Jan 12 —") && it.contains("New York Jets") })
        assertTrue("Aug should attach Aug 15 prefix to Woodstock sub-bullet: $aug", aug.any { it.contains("Aug 15 —") && it.contains("Woodstock") })
        assertFalse("File links must be stripped: $aug", aug.any { it.contains("File:") })
        assertFalse("Refs and templates must be stripped: $jan", jan.any { it.contains("<ref") || it.contains("{{") })
        assertTrue("Dec should include Boeing 747: $dec", dec.any { it.contains("Dec 2 —") && it.contains("Boeing 747") })
        assertFalse("Date unknown must not leak into December: $dec", dec.any { it.contains("Undated trivia") })
        assertFalse("Different months must produce distinct headlines", jan == aug || aug == dec || jan == dec)

        val leadAug = TimeMachineAlmanac.deriveMonthlyLeadHeadline(aug, "August", 1969)
        val leadDec = TimeMachineAlmanac.deriveMonthlyLeadHeadline(dec, "December", 1969)
        assertFalse("Lead headlines for Aug vs Dec must differ", leadAug == leadDec)
        assertTrue("U.S. abbreviation must never truncate lead headline: $leadAug", leadAug.contains("Richard Nixon"))
        val cleanedConvert = TimeMachineAlmanac.cleanWikitext("Mariner 7 makes its closest fly-by of Mars ({{convert|3430|km|mi}}) and empty ({{cite}}).")
        assertTrue("convert template should preserve distance: $cleanedConvert", cleanedConvert.contains("3430 km"))
        assertFalse("Empty parentheses must be removed: $cleanedConvert", cleanedConvert.contains("()"))
    }

    @Test fun newspaperZoomStateClampsScaleAndPanAndResetsCleanly() {
        val z = NewspaperZoomState()
        z.setViewport(1920f, 1080f)
        assertFalse(z.isZoomed)
        assertEquals(100, z.zoomPercent)

        z.stepZoom(0.75f)
        assertTrue(z.isZoomed)
        assertEquals(175, z.zoomPercent)

        // Panning far past viewport bounds clamps strictly to maxPan = viewport * (scale - 1) * 0.5
        z.panOrScroll(5000f, -5000f)
        assertEquals(1920f * 0.75f * 0.5f, z.panX, 0.5f)
        assertEquals(-1080f * 0.75f * 0.5f, z.panY, 0.5f)

        // Zooming past max clamps to MAX_SCALE
        z.applyScale(9.0f)
        assertEquals(NewspaperZoomState.MAX_SCALE, z.scale, 0.001f)

        // Returning to 1.0x snaps and recenters pan to (0, 0)
        z.applyScale(1.01f)
        assertFalse(z.isZoomed)
        assertEquals(0f, z.panX, 0.001f)
        assertEquals(0f, z.panY, 0.001f)

        // Quick-zoom toggle alternates 1.0x <-> 1.75x
        z.toggleQuickZoom()
        assertEquals(175, z.zoomPercent)
        z.toggleQuickZoom()
        assertEquals(100, z.zoomPercent)
    }

    @Test fun billboardAndBoxOfficeParsersProduceDistinctMonthlyHitsAndCarryRowspan() {
        val bbSample = """
            {| class="wikitable"
            |-
            | 210
            !scope=row|{{dts|January 4}}
            |align="center" rowspan="2"|"[[I Heard It Through the Grapevine]]"
            |align="center" rowspan="2"|{{sortname|Marvin|Gaye}}
            |-
            !scope=row|{{dts|February 1}}
            |-
            | 211
            !scope=row|{{dts|August 2}}
            |align="center"|"[[In the Year 2525]]"
            |align="center"|{{sort|Zager|[[Zager and Evans]]}}
            |-
            | 212
            !scope=row|{{dts|December 6}}
            |align="center"|"[[Na Na Hey Hey Kiss Him Goodbye]]"
            |align="center"|[[Steam (band)|Steam]]
            |}
        """.trimIndent()
        val songs = TimeMachineAlmanac.parseBillboardHot100ByMonth(bbSample)
        assertEquals(listOf("Marvin Gaye — \"I Heard It Through the Grapevine\""), songs[1])
        assertEquals("Rowspan carry-forward should populate Feb", listOf("Marvin Gaye — \"I Heard It Through the Grapevine\""), songs[2])
        assertEquals(listOf("Zager and Evans — \"In the Year 2525\""), songs[8])
        assertEquals(listOf("Steam — \"Na Na Hey Hey Kiss Him Goodbye\""), songs[12])

        val boSample = """
            ! Week ending
            ! Film
            |-
            | 1 || {{dts|link=off|1969|January|15}} || rowspan="2" |''[[Bullitt]]'' || $415,000
            |-
            | 5 || {{dts|link=off|1969|January|29}} || rowspan="4" |''[[Funny Girl (film)|Funny Girl]]'' || $500,000
            |-
            | 6 || {{dts|link=off|1969|February|5}} || || <ref>carry</ref>
            |-
            | 31 || {{dts|link=off|1969|August|6}} || ''[[Midnight Cowboy]]'' || $700,000
            |-
            | 49 || {{dts|link=off|1969|December|10}} || ''[[Butch Cassidy and the Sundance Kid]]'' || $900,000
        """.trimIndent()
        val movies = TimeMachineAlmanac.parseBoxOfficeMoviesByMonth(boSample)
        assertEquals(listOf("Bullitt", "Funny Girl"), movies[1])
        assertEquals("Rowspan carry-forward should populate Feb", listOf("Funny Girl"), movies[2])
        assertEquals(listOf("Midnight Cowboy"), movies[8])
        assertEquals(listOf("Butch Cassidy and the Sundance Kid"), movies[12])
    }

    @Test fun yearlyVideoGameReleasesParserMapsMonthsAndPlatformsAccurately() {
        val sample = """
            {| class="wikitable"
            |-
            | August 30
            | ''[[WWE Day of Reckoning]]''
            | GCN
            |-
            | September 6
            | ''[[Digimon Rumble Arena 2]]''
            | GCN
            |-
            | September 7
            | ''[[Burnout 3: Takedown]]''
            | PS2, XB
            |-
            | rowspan="2" | September 9
            | ''[[Pokémon FireRed and LeafGreen]]'' (NA)
            | GBA
            |-
            | ''[[Silent Hill 4: The Room]]''
            | WIN, PS2, XB
            |}
        """.trimIndent()
        val parsed = TimeMachineAlmanac.parseYearlyVideoGameReleasesByMonth(sample)
        val aug = parsed[8].orEmpty()
        val sep = parsed[9].orEmpty()
        assertEquals(1, aug.size)
        assertEquals("WWE Day of Reckoning", aug[0].title)
        assertEquals(listOf("gamecube"), aug[0].platformIds)

        assertEquals(4, sep.size)
        assertTrue(sep.any { it.title == "Digimon Rumble Arena 2" && "gamecube" in it.platformIds })
        assertTrue(sep.any { it.title == "Burnout 3: Takedown" && it.platformIds == listOf("playstation-2", "xbox") })
        assertTrue(sep.any { it.title == "Pokémon FireRed and LeafGreen" && it.platformIds == listOf("gameboy-advance") })
        assertTrue("Rowspan date should carry into Silent Hill 4", sep.any { it.title == "Silent Hill 4: The Room" && it.dayLabel == "Sep 9" })
        // ROM extensions and diacritics must normalize identically to Wikipedia release titles
        assertEquals(normalizedMatchTitle("Advance Guardian Heroes"), normalizedMatchTitle("Advance Guardian Heroes (USA).gba"))
        assertEquals(normalizedMatchTitle("Pokémon FireRed"), normalizedMatchTitle("Pokemon - FireRed (USA).gba"))
        assertEquals(normalizedMatchTitle("Mario Kart: Double Dash!!"), normalizedMatchTitle("Mario Kart - Double Dash!! (USA).rvz"))
    }

    @Test fun pocketWatchTargetResolverPrioritizesExactDateThenIndexThenEraFallback() {
        // 1. Exact ISO media date with month
        val exact = resolveGameHistoricalTarget(
            gameTitle = "GoldenEye 007",
            platformId = "nintendo-64",
            mediaYearRaw = "1997-08-25",
            indexedYear = null,
            indexedMonth = null,
        )
        assertEquals(1997, exact.year)
        assertEquals(8, exact.month)
        assertTrue(exact.hasExactMonth)

        // 2. Year-only media date inherits exact month from SQLite index when year matches
        val merged = resolveGameHistoricalTarget(
            gameTitle = "1942",
            platformId = "nes",
            mediaYearRaw = "1986",
            indexedYear = 1986,
            indexedMonth = 12,
        )
        assertEquals(1986, merged.year)
        assertEquals(12, merged.month)

        // 3. Explicit filename tag when unscraped
        val fromTag = resolveGameHistoricalTarget(
            gameTitle = "Super Mario Bros. (1985) (USA).nes",
            platformId = "nes",
            mediaYearRaw = null,
            indexedYear = null,
            indexedMonth = null,
        )
        assertEquals(1985, fromTag.year)
        assertNull(fromTag.month)

        // 4. Platform era fallback when completely undated
        val era = resolveGameHistoricalTarget(
            gameTitle = "Unknown Homebrew",
            platformId = "gamecube",
            mediaYearRaw = null,
            indexedYear = null,
            indexedMonth = null,
        )
        assertEquals(2001, era.year)
        assertEquals(11, era.month)
    }

    @Test fun preVideoGameEraEasterEggReturnsToCurrentDayAfterPlayback() {
        val today = TemporalDate(2026, 12, 13)
        val origin1991 = TemporalDate(1991, 8, 23)
        var s = TemporalSession.startFresh(1L, today)
            .selectDestination(origin1991).engageWarp()
        s = s.completeArrival(s.activeJourney!!.journeyId).openCockpit()
        assertEquals(origin1991, s.currentOrigin)

        // Warp before 1958 -> triggers Easter Egg anomaly
        val warping = s.selectDestination(TemporalDate(1920, 4, 1)).engageWarp(easterEggsEnabled = true)
        val j = warping.activeJourney!!
        assertTrue(j.isPreGamingAnomaly)
        val anomaly = warping.completeArrival(j.journeyId)
        assertEquals(TemporalPhase.TEMPORAL_ANOMALY, anomaly.phase)

        // Completing the Easter Egg returns all the way back to current day without committing 1920
        val returned = anomaly.recoverFromAnomalyToPresent(j.journeyId, today)
        assertEquals(TemporalPhase.COCKPIT_READY, returned.phase)
        assertEquals(today, returned.currentOrigin)
        assertEquals(today, returned.selectedDestination)
        assertNull(returned.activeJourney)
    }

    @Test fun securityValidatorsBlockQueryInjectionUntrustedHostsAndReDoS() {
        // AUD-18: MediaWiki section index must strictly be a positive integer
        assertEquals("12", TimeMachineAlmanac.safeWikiSectionIndex(" 12 "))
        assertNull(TimeMachineAlmanac.safeWikiSectionIndex("1&page=Evil&prop=links"))
        assertNull(TimeMachineAlmanac.safeWikiSectionIndex("0"))
        assertNull(TimeMachineAlmanac.safeWikiSectionIndex("-3"))
        assertNull(TimeMachineAlmanac.safeWikiSectionIndex("10000"))

        // AUD-19: External reference links must strictly use curated HTTPS hosts
        assertTrue(TimeMachineAlmanac.isAllowedExternalReferenceUrl("https://en.wikipedia.org/wiki/1989_in_video_games"))
        assertTrue(TimeMachineAlmanac.isAllowedExternalReferenceUrl("https://www.mobygames.com/search/?q=1942"))
        assertFalse(TimeMachineAlmanac.isAllowedExternalReferenceUrl("https://untrusted.example/phish"))
        assertFalse(TimeMachineAlmanac.isAllowedExternalReferenceUrl("http://en.wikipedia.org/wiki/1989"))
        assertFalse(TimeMachineAlmanac.isAllowedExternalReferenceUrl("javascript:alert(1)"))
        assertFalse(TimeMachineAlmanac.isAllowedExternalReferenceUrl("https://en.wikipedia.org@evil.example/x"))

        // AUD-20: Pathological ReDoS inputs must complete cleanly in bounded linear time (< 500 ms)
        val t0 = System.nanoTime()
        val unclosedComment = TimeMachineAlmanac.cleanWikitext("<!--".repeat(10_000) + "safe")
        val openParenSpaces = TimeMachineAlmanac.cleanWikitext("(" + " ".repeat(40_000))
        val badCellTable = TimeMachineAlmanac.parseYearlyVideoGameReleasesByMonth("|-" + "\n|" + " ".repeat(40_000))
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertTrue("Pathological wikitext cleaning took ${elapsedMs}ms (expected < 500ms)", elapsedMs < 500L)
        assertEquals("", unclosedComment)
        assertEquals("(", openParenSpaces)
        assertTrue(badCellTable.isEmpty())
        // Self-closing <ref name="x" /> must NEVER truncate trailing text (AUD-20 regression guard)
        assertEquals(
            "Apollo 11 lands on the Moon and returns safely.",
            TimeMachineAlmanac.cleanWikitext("Apollo 11 lands on the Moon<ref name=\"nasa\" /> and returns safely.<ref>footnote</ref>"),
        )
    }
}
