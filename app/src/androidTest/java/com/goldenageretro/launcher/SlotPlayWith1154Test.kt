/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.RouteChoiceReason
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteConfirmation
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.persistence.LaunchChoiceCommand
import com.goldenageretro.persistence.LaunchChoiceResult
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-841 (the Thor, 2026-11-05: PLAY on Duck Dodgers said to go to the Library; Doug: "The Slot machine should use the
 * emulator the user has set up but for one that are not se we can have a choose emulator option") and INV-842 (Doug:
 * "be helpful if the game does not launch because maybe they dont have the core for like retroarch").
 */
@RunWith(AndroidJUnit4::class)
class SlotPlayWith1154Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val game = ReelGame("00000000-0000-0000-0000-000000000002", "Duck Dodgers Starring Daffy Duck (USA)",
        "nintendo-64", 1L)
    private val snapshot = LaunchChoiceSnapshot(UUID.fromString("00000000-0000-0000-0000-000000000001"), 1L, game.id,
        "nintendo-64", UUID.fromString("00000000-0000-0000-0000-000000000003"), 1L,
        LaunchPreference(null, null, null, 1L), LaunchPreference(null, null, null, 1L))
    private val mupen = RouteOption("route_mupen", "Mupen64Plus FZ", current = false, fingerprint = "a".repeat(64))
    private val retro = RouteOption("route_ra", "RetroArch · mupen64plus_next", current = false, fingerprint = "b".repeat(64))
    private fun choices(vararg options: RouteOption) =
        RouteChoices(preferences = snapshot, offered = options.toList(), reason = RouteChoiceReason.Unchosen)

    private fun reviewed(sheet: SlotPlayWith, option: RouteOption = mupen): Any {
        sheet.show(checkNotNull(sheet.pick(sheet.token, option)))
        return sheet.token
    }

    @Test fun aPressFromAnEarlierStateChoosesNothing() {
        val sheet = SlotPlayWith(game, choices(mupen, retro))
        val first = sheet.token
        val review = checkNotNull(sheet.pick(first, mupen))
        assertEquals("the first choice applies to the platform", LaunchChoiceScope.System, review.scope)
        sheet.show(review)
        assertNull("the earlier state's press is ignored", sheet.pick(first, retro))
        assertNull("an option that was never offered is ignored", sheet.pick(sheet.token,
            RouteOption("route_other", "Other", current = false, fingerprint = "c".repeat(64))))
    }

    @Test fun theChoiceIsSavedBeforeTheGameIsSentWithThatConfirmation() = runBlocking {
        val sheet = SlotPlayWith(game, choices(mupen, retro))
        val rendered = reviewed(sheet)
        val order = mutableListOf<String>()
        var saved: LaunchChoiceCommand? = null
        var sentWith: Pair<RouteOption, RouteConfirmation>? = null
        var told: LaunchOutcome? = null
        val refused = LaunchOutcome.Refused(LaunchOutcome.Reason.EmulatorRefused, "Mupen64Plus FZ")
        confirmSlotChoice(sheet, rendered, choose = { saved = it; order += "save"; LaunchChoiceResult.Durable(snapshot, it.operationId) },
            send = { option, confirmation -> order += "send"; sentWith = option to confirmation; refused }) { told = it }
        assertEquals(listOf("save", "send"), order)
        assertEquals(mupen.routeId, saved!!.routeId)
        assertSame(mupen, sentWith!!.first)
        assertSame(saved, sentWith.second.command)
        assertSame("what the launch said is passed on", refused, told)
    }

    @Test fun aSaveThatIsNotConfirmedSendsNothingAndRetriesTheSameCommand() = runBlocking {
        val sheet = SlotPlayWith(game, choices(mupen, retro))
        var sends = 0
        val commands = mutableListOf<LaunchChoiceCommand>()
        confirmSlotChoice(sheet, reviewed(sheet), choose = { commands += it; LaunchChoiceResult.Unknown(it.operationId) },
            send = { _, _ -> sends++; LaunchOutcome.Busy }) { }
        assertTrue(sheet.state is LibraryPlayWithState.ChoiceFailed)
        assertEquals(0, sends)
        confirmSlotChoice(sheet, sheet.token, choose = { commands += it; LaunchChoiceResult.Durable(snapshot, it.operationId) },
            send = { _, _ -> sends++; LaunchOutcome.Busy }) { }
        assertSame("Retry resolves the exact original command", commands[0], commands[1])
        assertEquals(1, sends)
    }

    @Test fun aChoiceOvertakenElsewhereSendsNothing() = runBlocking {
        val sheet = SlotPlayWith(game, choices(mupen, retro))
        var sends = 0
        confirmSlotChoice(sheet, reviewed(sheet), choose = { LaunchChoiceResult.Conflict(snapshot) },
            send = { _, _ -> sends++; LaunchOutcome.Busy }) { }
        assertEquals(LibraryPlayWithState.ChoiceChanged, sheet.state)
        assertEquals(0, sends)
    }

    @Test fun anEmulatorGoneAfterTheSaveIsOfferedAgainNeverSubstituted() = runBlocking {
        val sheet = SlotPlayWith(game, choices(mupen, retro))
        val fresh = choices(retro)
        var told = false
        confirmSlotChoice(sheet, reviewed(sheet), choose = { LaunchChoiceResult.Durable(snapshot, it.operationId) },
            send = { _, _ -> LaunchOutcome.NeedsChoice(fresh) }) { told = true }
        assertSame(fresh, (sheet.state as LibraryPlayWithState.Ready).choices)
        assertTrue("the chooser stays open", !told)
    }

    @Test fun aStalePressNeverSavesOrSends() = runBlocking {
        val sheet = SlotPlayWith(game, choices(mupen, retro))
        val old = sheet.token
        reviewed(sheet)
        var calls = 0
        confirmSlotChoice(sheet, old, choose = { calls++; LaunchChoiceResult.Durable(snapshot, it.operationId) },
            send = { _, _ -> calls++; LaunchOutcome.Busy }) { calls++ }
        assertEquals(0, calls)
    }

    @Test fun aMissingRetroArchCoreIsNamedWithWhereToInstallIt() {
        val named = launchMessage(context.resources,
            LaunchOutcome.Refused(LaunchOutcome.Reason.CoreMissing, "RetroArch (AArch64) · mednafen_pce_fast"), "TurboGrafx-CD")!!
        assertTrue(named, "TurboGrafx-CD" in named && "mednafen_pce_fast" in named)
        assertTrue(named, "Online Updater" in named && "Core Downloader" in named)
        val unnamed = launchMessage(context.resources, LaunchOutcome.Refused(LaunchOutcome.Reason.CoreMissing), "TurboGrafx-CD")!!
        assertTrue("without names it still says where: $unnamed", "Core Downloader" in unnamed)
    }
}
