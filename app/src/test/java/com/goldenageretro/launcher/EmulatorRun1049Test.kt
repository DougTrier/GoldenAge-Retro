/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.launch.EmulatorRoutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Regressions for the Goldenage findings of the Oct 27 emulator run on the Thor and Odin (baseline 1049). */
class EmulatorRun1049Test {
    private fun source(path: String) = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/$path",
        until = "phase 4: launch preparation as its own typed step (Q10)")

    /** INV-621: Play refused only for unverified RetroArch cores opens Play with, where Verify cores is, and says how. */
    @Test fun unverifiedRetroArchCoresLeadToVerifyCoresNotADeadEnd() {
        val launcher = source("launch/GameLauncher.kt")
        val choose = launcher.indexOf("choices.coreInventoryUnknown && choices.coreAccessRequests.isNotEmpty() ->")
        assertTrue("opens Play with when access can be asked for", choose > 0)
        assertTrue("before the plain refusal",
            choose < launcher.indexOf("choices.coreInventoryUnknown -> LaunchOutcome.Refused(LaunchOutcome.Reason.CoreUnknown)"))
        assertTrue(launcher.substring(choose).substringBefore("\n            choices.coreInventoryUnknown ->").contains("LaunchOutcome.NeedsChoice(choices)"))
        val strings = SourceRule.structural("src/main/res/values/resources-launch280.xml",
            rule = "a refusal names the way that works")
        val refusal = strings.substringAfter("name=\"launch280_core_unknown\">").substringBefore("</string>")
        assertTrue("names the way that works", refusal.contains("Play with") && refusal.contains("Verify cores"))
        assertTrue("never the Apps page", !refusal.contains("from Apps"))
        assertTrue("the picker steps are said", source("LibraryPlayWith.kt").contains("R.string.emulator1049_verify_steps"))
    }

    /** INV-622: the chooser's core note names the RetroArch build or core it is about. */
    @Test fun theCoreNoteNamesTheBuildAndCore() {
        val launcher = source("launch/GameLauncher.kt")
        assertTrue(launcher.contains("if (inspection.core == CorePresence.Unknown) unknownIn += label(route.packageName)"))
        assertTrue(launcher.contains("if (inspection.core == CorePresence.Missing) missingIn += label(route.packageName)"))
        val returnedChoices = launcher.substringAfter("return RouteChoices(snapshot,")
            .substringBefore("\n    }")
        assertTrue("the chooser gets both named core lists in order before the platform result",
            returnedChoices.contains("unknownIn.toList(), missingIn.toList(), platformProblem)"))
        val sheet = source("LibraryPlayWith.kt")
        assertTrue(sheet.contains("R.string.emulator1049_cores_unchecked, choices.unknownCoresIn.joinToString"))
        val unknown = sheet.substringAfter("private fun coreUnknownNote(").substringBefore("/** Which RetroArch cores are not installed")
        assertTrue("Verify cores is named only when its row is shown",
            unknown.indexOf("choices.coreAccessRequests.isEmpty()") in 1 until unknown.indexOf("emulator1049_cores_unchecked"))
        assertTrue(unknown.contains("R.string.emulator1049_cores_uncheckable"))
        assertTrue(sheet.contains("R.string.emulator1049_cores_missing, choices.missingCoresIn.joinToString"))
        assertTrue("every note goes through the named form",
            !sheet.contains("Copy(stringResource(R.string.emulator280_missing_cores)") &&
                !sheet.contains("Copy(stringResource(R.string.emulator280_core_inventory_unknown)"))
    }

    /** INV-623: in the review step Play comes before the choices that apply to it. */
    @Test fun playComesFirstInTheReviewStep() {
        val review = source("LibraryPlayWith.kt").substringAfter("is LibraryPlayWithState.Review -> {")
            .substringBefore("is LibraryPlayWithState.PendingChoice ->")
        val play = review.indexOf("R.string.launch264_confirm")
        assertTrue(play > 0)
        assertTrue("before Just this game", play < review.indexOf("R.string.launch264_game_scope"))
        assertTrue("before Ask every time", play < review.indexOf("R.string.launch264_ask_off"))
        assertEquals("once", 1, Regex("R.string.launch264_confirm").findAll(review).count())
    }

    /**
     * INV-624: the Xbox emulator installed on the Thor has a route; X360 Mobile uses its verified
     * FrontendLaunchActivity contract (never its MainActivity or SplashActivity, which rejected external URIs in
     * baseline 1049).
     */
    @Test fun theXboxEmulatorAndX360MobileUseTheirVerifiedActivities() {
        val x1 = EmulatorRoutes.ALL.single { it.id == "x1box.view" }
        assertEquals("com.izzy2lost.x1box", x1.packageName)
        assertEquals("com.izzy2lost.x1box.LauncherActivity", x1.activity)
        assertEquals(setOf("xbox"), x1.systems)
        assertTrue("on-device Xbox handoff is available in release", EmulatorRoutes.RELEASE_ROUTES.any { it.id == "x1box.view" })
        val x360 = EmulatorRoutes.ALL.single { it.packageName == "emu.x360mobile.com" }
        assertEquals("x360-mobile.view", x360.id)
        assertEquals("jp.xenia.emulator.FrontendLaunchActivity", x360.activity)
        assertEquals(setOf("xbox-360"), x360.systems)
    }

    /** INV-625: a double extension's inner part ("Game (USA).xiso.iso") is never shown as part of the region. */
    @Test fun aFormatMarkerBeforeTheExtensionIsNotARegion() {
        assertEquals("Crash Nitro Kart" to "USA", GameTitles.split("Crash Nitro Kart (USA).xiso.iso"))
        assertEquals("Godzilla - Destroy All Monsters Melee" to "(USA, Europe) (En,Fr,De,Es,It)",
            GameTitles.split("Godzilla - Destroy All Monsters Melee (USA, Europe) (En,Fr,De,Es,It).xiso.iso"))
        assertEquals("Metroid Prime" to "USA", GameTitles.split("Metroid Prime (USA).nkit.iso"))
        assertEquals("only a known marker is removed", "Dr. Mario", GameTitles.clean("Dr. Mario.nes"))
        assertEquals("Final Fantasy VII", GameTitles.clean("Final Fantasy VII.iso"))
        assertEquals("a marker alone is kept as written", "xiso", GameTitles.clean("xiso.iso"))
    }

    /** INV-626: choosing another platform clears the message about a game of the one being left. */
    @Test fun anotherPlatformClearsTheLastMessage() {
        val pick = source("LibraryBrowser.kt")
            .substringAfter("    fun pick(next: PlatformLibraryView?) {").substringBefore("\n    }")
        assertTrue(pick.contains("vm.onPickPlatform("))
        val vm = LibraryBrowserViewModel()
        vm.setMessage("Could not start game")
        vm.onPickPlatform(null)
        assertEquals(null, vm.current.message)
    }

    /**
     * INV-629: a start that drew its frame in front is claimed at once and its health read finishes even when the
     * person leaves; leaving before it finished counted the start as failed, and a few in a row opened recovery.
     */
    @Test fun aStartLeftQuicklyStillCountsAsHealthy() {
        val verified = source("recovery/StartupPreparation.kt").substringAfter("suspend fun verified(")
            .substringBefore("suspend fun failed(")
        val claim = verified.indexOf("if (!owner.claim()) return@withContext")
        assertTrue("claimed first, while in front", claim > 0)
        assertTrue("before the health read", claim < verified.indexOf("ready.folders.readiness()"))
        assertTrue("the read is not cancelled by leaving", verified.indexOf("withContext(NonCancellable)") in claim until
            verified.indexOf("ready.folders.readiness()"))
        assertTrue("the counter is still reset only on a healthy read",
            verified.contains("if (healthy && prepared === ready && ready.guard.succeeded())"))
    }

    /** INV-627: a kept shortcut is available when Android still has exactly it, whichever app made it. */
    @Test fun aKeptShortcutFromAnyAppIsCheckedWithAndroid() {
        val available = source("ProviderPlayWith.kt").substringAfter("private fun available(").substringBefore("\n    }")
        assertTrue(available.contains("GameShortcuts.exists(app,"))
        assertTrue("not limited to the apps offered for adding", !available.contains("GameShortcuts.offered("))
        val exists = source("shortcuts/AppShortcuts.kt").substringAfter("fun exists(").substringBefore("\n    }")
        assertTrue(exists.contains("setPackage(shortcut.packageName).setShortcutIds(listOf(shortcut.shortcutId))"))
        assertTrue(exists.contains("FLAG_MATCH_PINNED"))
        assertTrue("never the provider list", !exists.contains("PROVIDERS"))
    }
}
