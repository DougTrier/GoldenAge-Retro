/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Deterministic JVM tests for [EmulatorsHubViewModel] UDF state, label disambiguation, and write serialization. */
class EmulatorsHubViewModelTest {
    @Test fun ensureLoadedScansOnceAndRefreshRescans() = runBlocking {
        var scans = 0
        val sample = EmulatorsHubSnapshot(
            installed = listOf(
                InstalledEmulatorSummary(
                    packageName = "com.retroarch.aarch64",
                    label = "RetroArch (AArch64)",
                    systems = listOf("NES", "SNES"),
                    coreStatus = RetroArchCoreStatus.Verified(12),
                ),
            ),
            systems = listOf(
                SystemDefaultSummary(
                    platformId = "playstation",
                    displayName = "PlayStation (PS1)",
                    activeRouteId = null,
                    availablePlayers = listOf(
                        SystemPlayerOption("duckstation", "DuckStation", isRetroArch = false),
                        SystemPlayerOption("ra-swanstation", "RetroArch · swanstation", isRetroArch = true),
                    ),
                ),
            ),
        )
        val repo = object : EmulatorsHubRepository {
            override suspend fun scan(): EmulatorsHubSnapshot {
                scans++
                return sample
            }
            override suspend fun setSystemDefault(platformId: String, routeId: String?): Boolean = true
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = EmulatorsHubViewModel(repository = repo, ioDispatcher = Dispatchers.Unconfined, testScope = scope)

        assertTrue(vm.state.value.loading)
        vm.ensureLoaded()
        assertEquals(1, scans)
        assertFalse(vm.state.value.loading)
        assertEquals(1, vm.state.value.installed.size)
        assertEquals(1, vm.state.value.systems.size)

        vm.ensureLoaded()
        assertEquals(1, scans)

        vm.refresh()
        assertEquals(2, scans)
    }

    @Test fun tabSwitchingSaveAndStaleRefreshCancellation() = runBlocking {
        val gate = CompletableDeferred<EmulatorsHubSnapshot>()
        var firstScan = true
        val sample = EmulatorsHubSnapshot(
            installed = emptyList(),
            systems = listOf(
                SystemDefaultSummary(
                    platformId = "playstation",
                    displayName = "PlayStation (PS1)",
                    activeRouteId = null,
                    availablePlayers = listOf(
                        SystemPlayerOption("duckstation", "DuckStation", isRetroArch = false),
                    ),
                ),
            ),
        )
        var shouldSucceed = true
        val repo = object : EmulatorsHubRepository {
            override suspend fun scan(): EmulatorsHubSnapshot =
                if (firstScan) { firstScan = false; sample } else gate.await()
            override suspend fun setSystemDefault(platformId: String, routeId: String?): Boolean = shouldSucceed
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = EmulatorsHubViewModel(repository = repo, ioDispatcher = Dispatchers.Unconfined, testScope = scope)
        vm.ensureLoaded()

        assertEquals(EmulatorsHubTab.INSTALLED, vm.state.value.tab)
        vm.toggleTab()
        assertEquals(EmulatorsHubTab.BY_SYSTEM, vm.state.value.tab)
        vm.selectTab(EmulatorsHubTab.INSTALLED)
        assertEquals(EmulatorsHubTab.INSTALLED, vm.state.value.tab)

        // Start a slow refresh, then save a default: refresh MUST be cancelled so stale scan cannot overwrite save.
        vm.refresh()
        var lastResult: Boolean? = null
        vm.setSystemDefault("playstation", "duckstation") { lastResult = it }
        gate.complete(sample)
        assertEquals(true, lastResult)
        assertEquals("duckstation", vm.state.value.systems.single().activeRouteId)
        assertEquals("DuckStation", vm.state.value.systems.single().activePlayerLabel)
        assertNull(vm.state.value.savingPlatformId)

        shouldSucceed = false
        vm.setSystemDefault("playstation", null) { lastResult = it }
        assertEquals(false, lastResult)
        assertEquals("duckstation", vm.state.value.systems.single().activeRouteId)
    }

    @Test fun disambiguateEmulatorLabelsAddsPackageSuffixOnlyForDuplicates() {
        val input = linkedMapOf(
            "org.citra.citra_emu" to "Citra",
            "org.citra.emu.mmj" to "Citra",
            "com.github.stenzek.duckstation" to "DuckStation",
        )
        val result = disambiguateEmulatorLabels(input)
        assertEquals("Citra (citra_emu)", result["org.citra.citra_emu"])
        assertEquals("Citra (mmj)", result["org.citra.emu.mmj"])
        assertEquals("DuckStation", result["com.github.stenzek.duckstation"])
    }
}
