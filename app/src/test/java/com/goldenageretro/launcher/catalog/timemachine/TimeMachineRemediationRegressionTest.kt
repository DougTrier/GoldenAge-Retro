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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Behavioral regression tests for unified audit remediations in Time Machine & Year in Review. */
class TimeMachineRemediationRegressionTest {

    @Test fun december1989ProseBulletListAndDtsWikiTableBothParseReleases() {
        val prose1989 = """
            === Notable releases ===
            ==== December ====
            * December 15 – ''[[Castlevania III: Dracula's Curse]]'' (Famicom / NES)
            * December 22 – ''[[Final Fight]]'' (Arcade)
            * December – ''[[Phantasy Star II]]'' is released for the Sega Genesis.
            ==== Date unknown ====
            * ''[[Mystery Title]]'' (NES)
        """.trimIndent()
        val parsedProse = TimeMachineAlmanac.parseYearlyVideoGameReleasesByMonth(prose1989)
        val dec = parsedProse[12].orEmpty()
        assertTrue(
            "Expected Castlevania III in Dec 1989 prose: $dec",
            dec.any { it.title.contains("Castlevania III") && "nes" in it.platformIds },
        )
        assertTrue(
            "Expected Final Fight in Dec 1989 prose: $dec",
            dec.any { it.title == "Final Fight" && "arcade" in it.platformIds },
        )
        assertTrue(
            "Expected Phantasy Star II in Dec 1989 prose: $dec",
            dec.any { it.title == "Phantasy Star II" && "mega-drive" in it.platformIds },
        )
        assertFalse("Date unknown must not leak into December: $dec", dec.any { it.title == "Mystery Title" })

        val dtsTable = """
            {| class="wikitable"
            |-
            | {{dts|link=off|1989|December|14}}
            | ''[[Batman: The Video Game]]''
            | NES
            |-
            | {{dts|December 20}}
            | ''[[Super Mario Land]]''
            | GB
            |-
            | {{dts|1989|12|15}}
            | ''[[Final Fantasy Legend]]''
            | GB
            |-
            | {{dts|December|1989}}
            | ''[[Zero Wing]]''
            | Arcade
            |}
        """.trimIndent()
        val parsedDts = TimeMachineAlmanac.parseYearlyVideoGameReleasesByMonth(dtsTable)
        val decDts = parsedDts[12].orEmpty()
        assertEquals(4, decDts.size)
        assertTrue(
            decDts.any { it.title == "Batman: The Video Game" && it.dayLabel == "Dec 14" && "nes" in it.platformIds },
        )
        assertTrue(
            decDts.any { it.title == "Super Mario Land" && it.dayLabel == "Dec 20" && "gameboy" in it.platformIds },
        )
        assertTrue(
            decDts.any { it.title == "Final Fantasy Legend" && it.dayLabel == "Dec 15" && "gameboy" in it.platformIds },
        )
        assertTrue(
            decDts.any { it.title == "Zero Wing" && it.dayLabel == "Dec" && "arcade" in it.platformIds },
        )
    }

    @Test fun emuStationJan1PlaceholderIsYearOnlyNotExactJanuary() {
        assertNull("YYYY0101T000000 placeholder must not fabricate January", parseHistoricalMonth("19890101T000000"))
        assertEquals(1989, parseHistoricalYear("19890101T000000"))
        assertEquals(12, parseHistoricalMonth("19891215T000000"))
        assertEquals(1, parseHistoricalMonth("1989-01-15"))
    }

    @Test fun undatedRomEraFallbackMarksHasExactMonthFalseAndEraEstimateTrue() {
        val resolved = resolveGameHistoricalTarget(
            gameTitle = "Undated Homebrew",
            platformId = "nes",
            mediaYearRaw = null,
            indexedYear = null,
            indexedMonth = null,
        )
        assertEquals(1985, resolved.year)
        assertEquals(10, resolved.month)
        assertFalse("Era fallback must not claim exact release month", resolved.hasExactMonth)
        assertTrue("Era fallback must be flagged as era estimate", resolved.isEraEstimate)
    }

    @Test fun anomalyCompleteArrivalIsIdempotentAndRecoveryValidatesPhaseAndJourney() {
        val today = TemporalDate(2026, 12, 14)
        val s0 = TemporalSession.startFresh(1L, today)
            .selectDestination(TemporalDate(1900, 1, 1))
            .engageWarp(easterEggsEnabled = true, today = today)
        val jid = s0.activeJourney!!.journeyId
        val anomaly1 = s0.completeArrival(jid)
        assertEquals(TemporalPhase.TEMPORAL_ANOMALY, anomaly1.phase)
        assertEquals(1, anomaly1.anomalyCount)

        // Duplicate completeArrival must NOT double-increment anomalyCount (ASTRA-V01)
        val anomaly2 = anomaly1.completeArrival(jid)
        assertEquals(1, anomaly2.anomalyCount)

        // Mismatched journeyId must NOT clear anomaly
        val wrongId = anomaly1.recoverFromAnomalyToPresent(jid + 99L, today)
        assertEquals(TemporalPhase.TEMPORAL_ANOMALY, wrongId.phase)

        // Anomaly copy aligns with present-day return contract (ASTRA-T05)
        assertFalse(PrehistoricAnomalyKind.MEDIEVAL_CONTROLLER.message.contains("LAST STABLE"))
        assertTrue(PrehistoricAnomalyKind.MEDIEVAL_CONTROLLER.message.contains("PRESENT DAY"))

        // Timezone rollback ceiling prevents committing a future date (ASTRA-T11)
        val earlierTz = TemporalDate(2026, 12, 13)
        val clamped = TemporalSession.startFresh(2L, today)
            .engageWarp(easterEggsEnabled = true, today = earlierTz)
        assertEquals(earlierTz, clamped.activeJourney!!.destination)
    }
}
