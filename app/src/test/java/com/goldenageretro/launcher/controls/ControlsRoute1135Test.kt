/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.controls

import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.RouteChoiceReason
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * INV-819: a game's Controls shows the emulator Play would use: the recorded one, or the only one installed. Found on the
 * Thor, November 4, 2026: Pikmin 2 and Mario Kart 8 Deluxe played with Eden, the Switch's only emulator there, while
 * Controls said to choose one first.
 */
class ControlsRoute1135Test {
    private fun option(id: String, current: Boolean = false) = RouteOption(id, id, current, "fingerprint")

    private fun selected(reason: RouteChoiceReason, vararg options: RouteOption): RouteOption? {
        val absent = LaunchPreference(null, null, null, 0)
        val current = options.singleOrNull { it.current }
        val game = LaunchPreference(current?.routeId, current?.fingerprint, reason == RouteChoiceReason.AskEveryTime, 1)
        val snapshot = LaunchChoiceSnapshot(UUID(1, 1), 1, "game", "nes", UUID(2, 2), 1, game, absent)
        return RouteChoices(snapshot, options.toList(), reason).directPlayOption
    }

    @Test fun theOnlyInstalledEmulatorIsTheOnePlayUses1135() {
        assertEquals("eden", selected(RouteChoiceReason.SingleEmulator, option("eden"))?.packageName)
    }

    @Test fun aRecordedChoiceWinsOverTheOthers1135() {
        val recorded = selected(RouteChoiceReason.Current, option("a"), option("b", current = true), option("c"))
        assertEquals("b", recorded?.packageName)
    }

    @Test fun severalWithNoneRecordedAsksForAChoice1135() {
        assertNull(selected(RouteChoiceReason.Unchosen, option("a"), option("b")))
        assertNull(selected(RouteChoiceReason.Unchosen))
    }

    @Test fun customCoreUsesItsVerifiedPackageEvenWhenThereAreSeveralCoresInOneBuild() {
        val pkg = "com.retroarch.aarch64"
        val custom = EmulatorRoutes.customCore(pkg, "nes", "other_core")
        val first = option(custom.id).copy(packageName = custom.packageName)
        val second = option("retroarch.aarch64.nes").copy(packageName = pkg)
        assertEquals(first, selected(RouteChoiceReason.SingleEmulator, first, second))
        assertEquals(pkg, selected(RouteChoiceReason.Current, second, first.copy(current = true))?.packageName)
        assertNull(selected(RouteChoiceReason.Unchosen, first, second.copy(packageName = "com.retroarch")))
    }

    @Test fun askChangedMissingAndUnsupportedRoutesNeverFallBackToTheOnlyOtherInstallation() {
        assertNull(selected(RouteChoiceReason.AskEveryTime, option("a", current = true)))
        assertNull(selected(RouteChoiceReason.InstallationChanged, option("a")))
        assertNull(selected(RouteChoiceReason.ChosenMissing, option("b")))
        assertNull(selected(RouteChoiceReason.ChosenCannotOpen, option("b")))
        assertNull(selected(RouteChoiceReason.SingleEmulator, option("a").copy(fingerprint = null)))
        assertNull(selected(RouteChoiceReason.Current, option("a", current = true).copy(fingerprint = null)))
    }
}
