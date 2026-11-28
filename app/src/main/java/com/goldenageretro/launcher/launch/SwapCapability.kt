/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import com.goldenageretro.persistence.LaunchRecord
import com.goldenageretro.persistence.LaunchState

/** One installed emulator build as the package manager reports it: its version name and long version code. */
internal data class InstalledEmulator(val packageName: String, val versionName: String, val versionCode: Long)

/**
 * The exact route, package, version and device class an observation holds for (LIVE-SWAP-INTERFACES-551 §6.1). Another
 * version, another package (a fork is its own route, INV-406) or another device class is another build: a result on the
 * Thor is not a result on the Flip.
 */
internal data class SwapBuild(val routeId: String, val packageName: String, val versionName: String,
    val versionCode: Long, val deviceClass: String)

/** A device-observed result: the only evidence a swap answer rests on. Source reading and reports are never evidence. */
internal sealed interface SwapEvidence {
    val build: SwapBuild

    /**
     * The emulator's own swap kept the game, touch mapping and controls under a Goldenage launch (plan E3; INV-74,
     * INV-75). [guidance] is the key of the versioned "Controls for this game" entry naming that control (INV-149).
     */
    data class OwnControlObserved(override val build: SwapBuild, val guidance: String) : SwapEvidence

    /**
     * A running single-view game moved to the other display and passed all three conditions of plan §4: no recreation,
     * no new intent or content delivered to the game, and Goldenage in front from the user's own press (E4, E5, then
     * Goldenage's own press in an instrumented test; proposed INV-454).
     */
    data class MoveProven(override val build: SwapBuild) : SwapEvidence
}

/** Why no swap is offered: each is a plain, true reason the help can state (IMP-05.05). */
internal enum class SwapUnavailable {
    /** Fewer or more than two usable screens (INV-73). */
    NotTwoScreens,
    /** No game Goldenage sent is running. */
    NoRunningGame,
    /** The running game's route is not one this build of Goldenage has. */
    UnknownRoute,
    /** The emulator's installed version cannot be read. */
    VersionUnreadable,
    /** The installed emulator is not the build the game was sent to. */
    EmulatorChanged,
    /** This emulator shows a two-screen game on one display: RetroArch's cores have no second display. */
    OneScreenEmulator,
    /** This emulator was checked, but not this version on this device. */
    NotCheckedForThisVersion,
    /** No swap has been checked with this emulator on this device. */
    NotChecked,
    /** A proven move is offered only while Goldenage is in front, from the user's own press. */
    LauncherNotInFront,
}

/** What a swap request may lead to. None of these sends anything to the running game (proposed INV-453). */
internal sealed interface SwapAnswer {
    /**
     * The emulator swaps itself: show its [guidance], labelled "not checked for this version" unless
     * [checkedForThisBuild] (INV-149), and draw no Goldenage control beside the emulator's own.
     */
    data class OwnControl(val guidance: String, val checkedWith: SwapBuild, val checkedForThisBuild: Boolean) : SwapAnswer

    /**
     * A proven move of a single-view game, offered from Goldenage's own surface. It names the proven build only: how
     * that build's task is brought forward was measured with it (plan E5) and is never a launch of the game.
     */
    data class Move(val proven: SwapBuild) : SwapAnswer

    data class Unavailable(val reason: SwapUnavailable) : SwapAnswer
}

/**
 * Whether the running game's screens can be swapped, and how (IMPLEMENTATION-BASELINE-558, LIVE-SWAP-INTERFACES-551
 * §6.1; IMP-05.02, IMP-05.05). Pure: it reads the running launch, the installed build, the screens and the evidence, and
 * answers own control, a proven move or unavailable with a reason. It never builds a launch: a running game is never
 * sent a game to swap it, and anything not observed on this exact build and device stays unavailable (INV-76).
 */
internal object SwapCapability {
    /**
     * Device-observed results bundled with this build. Empty: no emulator's swap or move has been observed under a
     * Goldenage launch (plan experiments E0 to E5 not run), so nothing is offered.
     */
    val OBSERVED: List<SwapEvidence> = emptyList()

    /** Systems whose games have two screens; on a one-display emulator they cannot be swapped at all. */
    private val TWO_SCREEN_SYSTEMS = setOf("nintendo-ds", "nintendo-3ds")

    /**
     * [running] is the newest launch: only a dispatched one is a running game. [installed] is the package manager's
     * reading now, or null when unreadable. [deviceClass] names the device class evidence is recorded under, or null
     * when unknown, which matches nothing. [launcherInFront] is true only while the user is pressing a Goldenage surface.
     */
    fun resolve(running: LaunchRecord?, installed: InstalledEmulator?, usableDisplays: Int, deviceClass: String?,
        launcherInFront: Boolean, evidence: List<SwapEvidence> = OBSERVED,
        routes: List<EmulatorRoute> = EmulatorRoutes.ALL): SwapAnswer {
        if (usableDisplays != 2) return unavailable(SwapUnavailable.NotTwoScreens)
        if (running == null || running.state != LaunchState.Dispatched) return unavailable(SwapUnavailable.NoRunningGame)
        val route = routes.firstOrNull { it.id == running.route }?.takeIf { it.packageName == running.emulatorPackage }
            ?: return unavailable(SwapUnavailable.UnknownRoute)
        if (installed == null) return unavailable(SwapUnavailable.VersionUnreadable)
        if (installed.packageName != route.packageName || installed.versionName != running.emulatorVersion) {
            return unavailable(SwapUnavailable.EmulatorChanged)
        }
        val build = deviceClass?.let {
            SwapBuild(route.id, route.packageName, installed.versionName, installed.versionCode, it)
        }
        val exact = if (build == null) emptyList() else evidence.filter { it.build == build }
        exact.filterIsInstance<SwapEvidence.OwnControlObserved>().firstOrNull()?.let {
            return SwapAnswer.OwnControl(it.guidance, it.build, checkedForThisBuild = true)
        }
        if (exact.any { it is SwapEvidence.MoveProven }) {
            return if (launcherInFront) SwapAnswer.Move(requireNotNull(build))
                else unavailable(SwapUnavailable.LauncherNotInFront)
        }
        val sameEmulator = evidence.filter { it.build.routeId == route.id && it.build.packageName == route.packageName }
        sameEmulator.filterIsInstance<SwapEvidence.OwnControlObserved>().firstOrNull()?.let {
            return SwapAnswer.OwnControl(it.guidance, it.build, checkedForThisBuild = false)
        }
        if (route.handoff is Handoff.RetroArchCore && route.systems.any { it in TWO_SCREEN_SYSTEMS }) {
            return unavailable(SwapUnavailable.OneScreenEmulator)
        }
        return unavailable(if (sameEmulator.isEmpty()) SwapUnavailable.NotChecked
            else SwapUnavailable.NotCheckedForThisVersion)
    }

    private fun unavailable(reason: SwapUnavailable) = SwapAnswer.Unavailable(reason)
}
