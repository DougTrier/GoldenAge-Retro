/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Deterministic JVM tests for [EmulatorsHubViewModel] UDF state, tab toggling, and per-system default updates. */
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
        val vm = EmulatorsHubViewModel(
            ioDispatcher = Dispatchers.Unconfined,
            testRepository = repo,
            testScope = scope,
        )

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

    @Test fun tabSwitchingAndSystemDefaultSaveUpdateStateCleanly() = runBlocking {
        val savedCalls = ArrayList<Pair<String, String?>>()
        var shouldSucceed = true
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
        val repo = object : EmulatorsHubRepository {
            override suspend fun scan(): EmulatorsHubSnapshot = sample
            override suspend fun setSystemDefault(platformId: String, routeId: String?): Boolean {
                savedCalls += platformId to routeId
                return shouldSucceed
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = EmulatorsHubViewModel(
            ioDispatcher = Dispatchers.Unconfined,
            testRepository = repo,
            testScope = scope,
        )
        vm.ensureLoaded()

        assertEquals(EmulatorsHubTab.INSTALLED, vm.state.value.tab)
        vm.toggleTab()
        assertEquals(EmulatorsHubTab.BY_SYSTEM, vm.state.value.tab)
        vm.selectTab(EmulatorsHubTab.INSTALLED)
        assertEquals(EmulatorsHubTab.INSTALLED, vm.state.value.tab)

        var lastResult: Boolean? = null
        vm.setSystemDefault(platformId = "playstation", routeId = "duckstation") { lastResult = it }
        assertEquals(true, lastResult)
        assertEquals("duckstation", vm.state.value.systems.single().activeRouteId)
        assertEquals("DuckStation", vm.state.value.systems.single().activePlayerLabel)
        assertNull(vm.state.value.savingPlatformId)

        shouldSucceed = false
        vm.setSystemDefault(platformId = "playstation", routeId = null) { lastResult = it }
        assertEquals(false, lastResult)
        assertEquals("duckstation", vm.state.value.systems.single().activeRouteId)
        assertEquals(2, savedCalls.size)
    }
}
