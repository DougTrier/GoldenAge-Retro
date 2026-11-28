/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import com.goldenageretro.launcher.SourceRule
import com.goldenageretro.persistence.LaunchRecord
import com.goldenageretro.persistence.LaunchState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The swap resolver (IMPLEMENTATION-BASELINE-558, LIVE-SWAP-INTERFACES-551 §6.1; IMP-05.02, IMP-05.05; INV-73, INV-76,
 * INV-149, proposed INV-453 and INV-454). It answers own control, a proven move or unavailable with a true reason, rests
 * only on evidence for the exact build and device, and never yields anything that sends the running game a launch. The
 * evidence lists here are test-owned; the bundled list is empty because nothing has been observed.
 */
class SwapCapabilityTest {
    private val thor = "ayn/thor"

    private fun route(id: String) = EmulatorRoutes.ALL.single { it.id == id }

    private fun launch(route: EmulatorRoute, version: String = "1.18.1", state: LaunchState = LaunchState.Dispatched) =
        LaunchRecord("00000000-0000-0000-0000-000000000558", "00000000-0000-0000-0000-000000000559",
            route.systems.first(), route.packageName, version, route.id, state, null, "library", null, 1_000L)

    private fun installed(route: EmulatorRoute, version: String = "1.18.1", code: Long = 11_810L) =
        InstalledEmulator(route.packageName, version, code)

    private fun build(route: EmulatorRoute, version: String = "1.18.1", code: Long = 11_810L, device: String = thor) =
        SwapBuild(route.id, route.packageName, version, code, device)

    private fun resolve(route: EmulatorRoute, evidence: List<SwapEvidence> = emptyList(), displays: Int = 2,
        front: Boolean = true, running: LaunchRecord? = launch(route), installed: InstalledEmulator? = installed(route),
        device: String? = thor) = SwapCapability.resolve(running, installed, displays, device, front, evidence)

    private fun unavailable(reason: SwapUnavailable) = SwapAnswer.Unavailable(reason)

    /** The only answers there are; a new kind (a relaunch, a dispatch) fails here before it can reach a game. */
    private fun kind(answer: SwapAnswer) = answer::class.java.simpleName

    @Test fun aRunningGameIsNeverSentALaunchToSwap() {
        for (route in EmulatorRoutes.ALL) {
            val evidenceSets = listOf(emptyList(), listOf(SwapEvidence.OwnControlObserved(build(route), "guide")),
                listOf(SwapEvidence.MoveProven(build(route))), listOf(SwapEvidence.MoveProven(build(route, "2.0"))))
            for (evidence in evidenceSets) for (displays in 0..3) for (front in listOf(true, false)) {
                for (state in LaunchState.entries) {
                    val answer = resolve(route, evidence, displays, front, launch(route, state = state))
                    val label = "${route.id} $evidence $displays $front $state"
                    assertTrue("$label: $answer", kind(answer) in setOf("OwnControl", "Move", "Unavailable"))
                    val proven = evidence.any { it is SwapEvidence.MoveProven && it.build == build(route) }
                    if (answer is SwapAnswer.Move) {
                        assertTrue("$label: a move only for its proven build", proven && front && displays == 2 &&
                            state == LaunchState.Dispatched)
                        assertEquals(build(route), answer.proven)
                    }
                }
            }
        }
        // The resolver's source builds no launch and reaches no dispatcher: it cannot send a game anywhere.
        val source = SourceRule.structural("src/main/java/com/goldenageretro/launcher/launch/SwapCapability.kt",
            rule = "the swap resolver builds no launch and reaches no dispatcher")
        for (forbidden in listOf("android.content.Intent", "Intent(", "startActivity", "startWithPath",
                "EmulatorRoutes.intent", "GameLauncher", "ActivityOptions")) {
            assertFalse(forbidden, source.contains(forbidden))
        }
    }

    @Test fun aMoveIsOfferedOnlyForAProvenVersion() {
        val ppsspp = route("ppsspp.view")
        val proven = listOf(SwapEvidence.MoveProven(build(ppsspp)))
        assertEquals(SwapAnswer.Move(build(ppsspp)), resolve(ppsspp, proven))
        for (other in listOf(build(ppsspp, version = "1.18.2"), build(ppsspp, code = 11_811L),
                build(ppsspp, device = "retroid/flip2"))) {
            assertEquals("$other", unavailable(SwapUnavailable.NotCheckedForThisVersion),
                resolve(ppsspp, listOf(SwapEvidence.MoveProven(other))))
        }
        // Another package under the same route ID (a fork, INV-406) is not this emulator at all.
        val fork = SwapBuild(ppsspp.id, "org.ppsspp.ppssppgold", "1.18.1", 11_810L, thor)
        assertEquals(unavailable(SwapUnavailable.NotChecked), resolve(ppsspp, listOf(SwapEvidence.MoveProven(fork))))
        assertEquals("evidence for another route", unavailable(SwapUnavailable.NotChecked),
            resolve(ppsspp, listOf(SwapEvidence.MoveProven(build(route("drastic.view"))))))
        assertEquals("an unknown device class matches nothing", unavailable(SwapUnavailable.NotCheckedForThisVersion),
            resolve(ppsspp, proven, device = null))
        assertEquals("only from Goldenage in front", unavailable(SwapUnavailable.LauncherNotInFront),
            resolve(ppsspp, proven, front = false))
    }

    @Test fun nothingIsProvenSoTheBundledEvidenceOffersNoSwap() {
        assertTrue(SwapCapability.OBSERVED.isEmpty())
        for (route in EmulatorRoutes.ALL) {
            val answer = SwapCapability.resolve(launch(route), installed(route), 2, thor, true)
            assertTrue("${route.id}: $answer", answer == unavailable(SwapUnavailable.NotChecked) ||
                answer == unavailable(SwapUnavailable.OneScreenEmulator))
        }
    }

    @Test fun anEmulatorWithItsOwnSwapGetsGuidanceNotAControl() {
        val drastic = route("drastic.view")
        val observed = SwapEvidence.OwnControlObserved(build(drastic), "drastic.screen-swap")
        assertEquals(SwapAnswer.OwnControl("drastic.screen-swap", build(drastic), checkedForThisBuild = true),
            resolve(drastic, listOf(observed)))
        // The emulator's own control wins over a move: never two controls for one swap.
        assertEquals(SwapAnswer.OwnControl("drastic.screen-swap", build(drastic), checkedForThisBuild = true),
            resolve(drastic, listOf(SwapEvidence.MoveProven(build(drastic)), observed)))
        // Another installed version keeps the guidance, labelled with the version it was checked with (INV-149).
        val newer = launch(drastic, version = "2.7")
        assertEquals(SwapAnswer.OwnControl("drastic.screen-swap", build(drastic), checkedForThisBuild = false),
            resolve(drastic, listOf(observed), running = newer, installed = installed(drastic, "2.7", 2_700L)))
        assertEquals(SwapAnswer.OwnControl("drastic.screen-swap", build(drastic), checkedForThisBuild = false),
            resolve(drastic, listOf(observed), device = "ayaneo/pocket-ds"))
    }

    @Test fun theUnavailableReasonsAreTheTrueOnes() {
        val ppsspp = route("ppsspp.view")
        for (displays in listOf(0, 1, 3)) {
            assertEquals(unavailable(SwapUnavailable.NotTwoScreens), resolve(ppsspp, displays = displays))
        }
        assertEquals("screens first", unavailable(SwapUnavailable.NotTwoScreens), resolve(ppsspp, displays = 1, running = null))
        assertEquals(unavailable(SwapUnavailable.NoRunningGame), resolve(ppsspp, running = null))
        for (state in LaunchState.entries - LaunchState.Dispatched) {
            assertEquals("$state", unavailable(SwapUnavailable.NoRunningGame),
                resolve(ppsspp, running = launch(ppsspp, state = state)))
        }
        assertEquals(unavailable(SwapUnavailable.UnknownRoute),
            resolve(ppsspp, running = launch(ppsspp).copy(route = "retired.route")))
        assertEquals("a record naming another package than its route", unavailable(SwapUnavailable.UnknownRoute),
            resolve(ppsspp, running = launch(ppsspp).copy(emulatorPackage = "org.ppsspp.ppssppgold")))
        assertEquals(unavailable(SwapUnavailable.VersionUnreadable), resolve(ppsspp, installed = null))
        assertEquals("updated while the game runs", unavailable(SwapUnavailable.EmulatorChanged),
            resolve(ppsspp, installed = installed(ppsspp, "1.19.0")))
        assertEquals(unavailable(SwapUnavailable.EmulatorChanged),
            resolve(ppsspp, installed = InstalledEmulator("org.ppsspp.ppssppgold", "1.18.1", 11_810L)))
        for (retroArchDs in EmulatorRoutes.ALL.filter { it.handoff is Handoff.RetroArchCore && "nintendo-ds" in it.systems }) {
            assertEquals(retroArchDs.id, unavailable(SwapUnavailable.OneScreenEmulator), resolve(retroArchDs))
        }
        assertEquals("a two-screen emulator never observed", unavailable(SwapUnavailable.NotChecked),
            resolve(route("drastic.view")))
        assertEquals("a one-screen game on RetroArch is a move, not proven", unavailable(SwapUnavailable.NotChecked),
            resolve(route("retroarch.aarch64.super-nintendo")))
    }
}
