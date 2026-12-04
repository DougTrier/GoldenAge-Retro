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
import org.junit.Assert.assertFalse
import org.junit.Test

/** Published standard VIEW handlers can replace a removed activity without widening the launch protocol. */
class PublicGameEntryPointTest {
    private val old = EmulatorRoute("example.view", "org.example.emulator", "org.example.emulator.OldActivity",
        setOf("nintendo-3ds"), Handoff.ViewData(clearTask = true), RouteFormats(setOf("3ds")))
    private val current = old.copy(activity = "org.example.emulator.GameActivity")

    @Test fun aUniqueUsableHandlerOfTheSameAppKeepsTheRouteIdAndContract() {
        val resolved = PublicGameEntryPoint.resolve(old, { it == current }) {
            listOf(current.packageName to current.activity)
        }
        assertEquals(current, resolved)
        assertEquals(old.id, resolved.id)
        assertEquals(old.handoff, resolved.handoff)
        assertEquals(old.formats, resolved.formats)
    }

    @Test fun aWorkingRecordedEntryIsKeptWithoutConsultingAlternatives() {
        var queried = false
        assertEquals(old, PublicGameEntryPoint.resolve(old, { true }) { queried = true; emptyList() })
        assertFalse(queried)
    }

    @Test fun anotherPackageOrAnUnavailableActivityNeverBecomesTheRoute() {
        assertEquals(old, PublicGameEntryPoint.resolve(old, { it != old }) {
            listOf("org.other.emulator" to current.activity)
        })
        assertEquals(old, PublicGameEntryPoint.resolve(old, { false }) {
            listOf(current.packageName to current.activity)
        })
    }

    @Test fun ambiguousOrUnreadableHandlersAreRefused() {
        assertEquals(old, PublicGameEntryPoint.resolve(old, { it != old }) {
            listOf(current.packageName to current.activity, current.packageName to "org.example.emulator.OtherActivity")
        })
        assertEquals(old, PublicGameEntryPoint.resolve(old, { false }) { throw SecurityException("unavailable") })
    }

    @Test fun specialContractsNeverAcquireAGenericViewFallback() {
        for (handoff in listOf(Handoff.ViewData(path = true), Handoff.ExtraLink("example.OPEN", "GamePath"),
                Handoff.ViewData(action = "example.OPEN"), Handoff.ViewData(titleDirectory = true),
                Handoff.ViewData(namedDocument = true))) {
            var queried = false
            val special = old.copy(handoff = handoff)
            assertEquals(special, PublicGameEntryPoint.resolve(special, { false }) { queried = true; emptyList() })
            assertFalse(queried)
        }
    }

    @Test fun currentArmsEntryPointIsAcceptedForThePublishedPlayStorePackage() {
        val legacy = EmulatorRoutes.forSystem("playstation-2").single { it.id == "armsx2-legacy.view" }
        val resolved = StandaloneEditions.resolve(legacy) { it.activity == "com.armsx2.MainActivity" }
        assertEquals("come.nanodata.armsx2", resolved.packageName)
        assertEquals("com.armsx2.MainActivity", resolved.activity)
        assertEquals(legacy.handoff, resolved.handoff)
    }
}
