/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import com.goldenageretro.launcher.launch.RouteChoiceReason
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * IMP-32.22, INV-796 through one Needs review row, its trial sent to a recorder instead of an emulator: picking a system
 * keeps nothing; Test sends the game under that system; back from it, only Yes keeps the system, No keeps nothing, and a
 * trial that could not start says why. Doug, 2026-11-04: "Test that game on that system => if works then we save".
 */
@RunWith(AndroidJUnit4::class)
class ReviewTrial1122Test {
    @get:Rule val ui = createComposeRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val gamecube = NeedsReviewService.System("gamecube", "GameCube")
    private val dreamcast = NeedsReviewService.System("dreamcast", "Dreamcast")
    private val file = NeedsReviewService.File("trial1122-game", "trial1122-doc", "Resident Evil (USA).m3u", "trial1122-root")
    private val group = NeedsReviewService.Group(NeedsReviewService.Kind.Unresolved, "trial1122-root", "trial1122-folder",
        ".m3u", listOf(file), listOf(dreamcast), "gc", gamecube)
    private val sent = mutableListOf<Pair<LaunchTarget, String?>>()
    private val kept = mutableListOf<NeedsReviewService.System>()

    @After fun clear() { ReviewTrials.asking = null }

    private fun mount(outcome: LaunchOutcome) {
        val review = NeedsReviewService.open(app)
        ui.setContent {
            Column {
                ReviewFileRow1122(theme, review, group, file, ".m3u file in gc", listOf(gamecube, dreamcast),
                    send = { target, route -> sent += target to route; outcome },
                    names = mapOf("gamecube" to listOf("Dolphin"), "dreamcast" to emptyList())) { kept += it }
            }
        }
        ui.waitForIdle()
    }

    private fun click(text: String) = ui.onNode(hasText(text)).performClick().also { ui.waitForIdle() }
    private fun shown(text: String) = ui.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    @Test fun pickTestThenKeepOnlyWhenItStarted1122() {
        mount(LaunchOutcome.Sent("Dolphin"))
        click("GameCube")
        assertEquals("picking keeps nothing", emptyList<NeedsReviewService.System>(), kept)
        // INV-798: what plays it here is said where it is picked.
        ui.onNode(hasText(app.resources.getQuantityString(R.plurals.names1123_selected, 1, "GameCube", "Dolphin"))).assertExists()
        click(app.getString(R.string.trial1122_test, "GameCube"))
        assertEquals(listOf(LaunchTarget("trial1122-game", "gamecube") to null), sent)
        ui.waitUntil(5_000) { shown(app.getString(R.string.trial1122_ask, "Resident Evil (USA)", "GameCube")) }
        assertEquals("a trial keeps nothing by itself", emptyList<NeedsReviewService.System>(), kept)
        click(app.getString(R.string.trial1122_yes, "GameCube"))
        assertEquals(listOf(gamecube), kept)
    }

    @Test fun noKeepsNothingAndTheGameCanBeTriedAgain1122() {
        mount(LaunchOutcome.Sent("Dolphin"))
        click("GameCube")
        click(app.getString(R.string.trial1122_test, "GameCube"))
        ui.waitUntil(5_000) { shown(app.getString(R.string.trial1122_no)) }
        click(app.getString(R.string.trial1122_no))
        assertEquals(emptyList<NeedsReviewService.System>(), kept)
        // The row is back to its choices, ready for the next system.
        ui.waitUntil(5_000) { shown("Dreamcast") }
    }

    @Test fun aTrialThatCannotStartSaysWhyAndKeepsNothing1122() {
        mount(LaunchOutcome.Refused(LaunchOutcome.Reason.NoEmulator))
        click("Dreamcast")
        click(app.getString(R.string.trial1122_test, "Dreamcast"))
        ui.waitUntil(5_000) { ui.onAllNodes(hasText(app.getString(R.string.trial1122_stopped, "MARK1122").substringBefore("MARK1122"), substring = true))
            .fetchSemanticsNodes().isNotEmpty() }
        assertEquals(emptyList<NeedsReviewService.System>(), kept)
        // Keeping without a test stays possible, by its own press.
        click(app.getString(R.string.trial1122_keep, "Dreamcast"))
        assertEquals(listOf(dreamcast), kept)
    }

    private fun choices(unknown: List<String> = emptyList(), missing: List<String> = emptyList(),
        checkable: Boolean = false) = RouteChoices(
        LaunchChoiceSnapshot(UUID(0, 1), 1L, "trial1122-game", "snes", UUID(0, 3), 1L,
            LaunchPreference(null, null, null, 1L), LaunchPreference(null, null, null, 1L)),
        emptyList(), RouteChoiceReason.Unchosen, coreInventoryUnknown = unknown.isNotEmpty(),
        missingCores = missing.isNotEmpty(),
        coreAccessRequests = if (!checkable) emptyList() else listOf(RetroArchCoreAccessRequest("com.retroarch.aarch64",
            "RetroArch (AArch64)", "com.retroarch.aarch64.documents", "/data/data/com.retroarch.aarch64",
            "f1".repeat(32), android.net.Uri.parse("content://com.retroarch.aarch64.documents/tree/cores"))),
        unknownCoresIn = unknown, missingCoresIn = missing)

    /**
     * The hands-on walkthrough on the Thor (November 28, 2026): with RetroArch installed and its cores not yet
     * checked, Test said "No emulator for Super Nintendo is installed" beside the line naming RetroArch as what plays
     * it. A trial with nothing to test says why as it is; only a system with no emulator at all is told none is
     * installed.
     */
    @Test fun aTrialWithNothingToTestSaysWhyAsItIs1122() {
        val res = app.resources
        assertEquals(app.getString(R.string.trial1122_cores_unchecked, "RetroArch (AArch64)", "Super Nintendo"),
            nothingToTest(res, choices(unknown = listOf("RetroArch (AArch64)"), checkable = true), "Super Nintendo"))
        assertEquals(app.getString(R.string.trial1122_cores_uncheckable, "RetroArch (32-bit)"),
            nothingToTest(res, choices(unknown = listOf("RetroArch (32-bit)")), "Super Nintendo"))
        assertEquals(app.getString(R.string.trial1122_cores_missing, "RetroArch (AArch64) · snes9x"),
            nothingToTest(res, choices(missing = listOf("RetroArch (AArch64) · snes9x")), "Super Nintendo"))
        assertEquals(app.getString(R.string.trial1122_no_emulator, "Super Nintendo"),
            nothingToTest(res, choices(), "Super Nintendo"))
        // Through the row: the reported case is said as cores to check, never as no emulator installed.
        mount(LaunchOutcome.NeedsChoice(choices(unknown = listOf("RetroArch (AArch64)"), checkable = true)))
        click("GameCube")
        click(app.getString(R.string.trial1122_test, "GameCube"))
        val unchecked = app.getString(R.string.trial1122_cores_unchecked, "RetroArch (AArch64)", "GameCube")
        ui.waitUntil(5_000) { shown(unchecked) }
        assertEquals(false, shown(app.getString(R.string.trial1122_no_emulator, "GameCube")))
        assertEquals(emptyList<NeedsReviewService.System>(), kept)
    }
}
