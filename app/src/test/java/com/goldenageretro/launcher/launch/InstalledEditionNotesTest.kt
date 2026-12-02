/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import org.junit.Assert.assertEquals
import org.junit.Test

class InstalledEditionNotesTest {
    private val route = EmulatorRoute("example.view", "org.example.emulator", "org.example.emulator.GameActivity",
        setOf("nintendo-3ds"), Handoff.ViewData(), RouteFormats(setOf("3ds")))
    private val edition = InstalledEditionNotes.Edition("Example emulator", "1.2")

    @Test fun anInstalledUnavailableEditionIsReportedOnceAcrossItsRoutes() {
        val read = InstalledEditionNotes.read(listOf(route, route.copy(id = "other")), emptySet(), { false }) {
            edition
        }
        assertEquals(InstalledEditionNotes.Read.Ready(listOf(edition)), read)
    }

    @Test fun anyUsableRouteForTheSamePackageSuppressesTheUnavailableWarning() {
        val alternative = route.copy(id = "other")
        val read = InstalledEditionNotes.read(listOf(route, alternative), setOf(route.packageName),
            { it == alternative }) { error("A usable package must not be reported unavailable") }
        assertEquals(InstalledEditionNotes.Read.Ready(emptyList()), read)
    }

    @Test fun aMissingOrHiddenInstallationDoesNotBecomeAnInstalledClaim() {
        val read = InstalledEditionNotes.read(listOf(route), emptySet(), { false }) { null }
        assertEquals(InstalledEditionNotes.Read.Ready(emptyList()), read)
    }

    @Test fun anUnreadableInventoryIsNotAnEmptyInventory() {
        val read = InstalledEditionNotes.read(listOf(route), emptySet(), { false }) {
            throw SecurityException("Unavailable")
        }
        assertEquals(InstalledEditionNotes.Read.Unavailable, read)
    }

    @Test fun presenceOnlyPackagesCanBeExplainedWithoutAddingLaunchRoutes() {
        val read = InstalledEditionNotes.read(emptyList(), setOf(route.packageName), { error("No routes exist") }) {
            if (it == route.packageName) edition else null
        }
        assertEquals(InstalledEditionNotes.Read.Ready(listOf(edition)), read)
    }

    @Test fun optionalRetroArchRoutesAreNotReportedAsUnavailableStandaloneEditions() {
        val retroArch = EmulatorRoutes.ALL.first { it.handoff is Handoff.RetroArchCore }
        val read = InstalledEditionNotes.read(listOf(retroArch), emptySet(), { false }) {
            error("RetroArch is optional and must not appear in standalone diagnostics")
        }
        assertEquals(InstalledEditionNotes.Read.Ready(emptyList()), read)
    }
}
