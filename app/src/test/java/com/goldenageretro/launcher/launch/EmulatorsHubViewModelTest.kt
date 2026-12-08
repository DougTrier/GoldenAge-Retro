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

    @Test fun disambiguateEmulatorLabelsFallsBackToTwoSegmentsAndFullPackageOnCollision() {
        val twoSegInput = linkedMapOf(
            "com.alpha.emu" to "Emu",
            "org.beta.emu" to "Emu",
        )
        val twoSeg = disambiguateEmulatorLabels(twoSegInput)
        assertEquals("Emu (alpha.emu)", twoSeg["com.alpha.emu"])
        assertEquals("Emu (beta.emu)", twoSeg["org.beta.emu"])

        val fullPkgInput = linkedMapOf(
            "com.same.emu" to "Emu",
            "org.same.emu" to "Emu",
        )
        val fullPkg = disambiguateEmulatorLabels(fullPkgInput)
        assertEquals("Emu (com.same.emu)", fullPkg["com.same.emu"])
        assertEquals("Emu (org.same.emu)", fullPkg["org.same.emu"])
    }

    @Test fun overlappingSetSystemDefaultWritesAreSerializedWithoutLostUpdates() = runBlocking {
        val firstSaveGate = CompletableDeferred<Boolean>()
        val saveOrder = mutableListOf<String>()
        val sample = EmulatorsHubSnapshot(
            installed = emptyList(),
            systems = listOf(
                SystemDefaultSummary(
                    platformId = "playstation",
                    displayName = "PlayStation (PS1)",
                    activeRouteId = null,
                    availablePlayers = listOf(SystemPlayerOption("duckstation", "DuckStation", false)),
                ),
                SystemDefaultSummary(
                    platformId = "snes",
                    displayName = "SNES",
                    activeRouteId = null,
                    availablePlayers = listOf(SystemPlayerOption("snes9x", "Snes9x EX+", false)),
                ),
            ),
        )
        val repo = object : EmulatorsHubRepository {
            override suspend fun scan(): EmulatorsHubSnapshot = sample
            override suspend fun setSystemDefault(platformId: String, routeId: String?): Boolean {
                saveOrder += "start:$platformId"
                val ok = if (platformId == "playstation") firstSaveGate.await() else true
                saveOrder += "end:$platformId"
                return ok
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = EmulatorsHubViewModel(repository = repo, ioDispatcher = Dispatchers.Unconfined, testScope = scope)
        vm.ensureLoaded()

        var ps1Ok: Boolean? = null
        var snesOk: Boolean? = null
        vm.setSystemDefault("playstation", "duckstation") { ps1Ok = it }
        vm.setSystemDefault("snes", "snes9x") { snesOk = it }
        // Second save must wait for opMutex until first save completes.
        assertEquals(listOf("start:playstation"), saveOrder)

        firstSaveGate.complete(true)
        assertEquals(listOf("start:playstation", "end:playstation", "start:snes", "end:snes"), saveOrder)
        assertEquals(true, ps1Ok)
        assertEquals(true, snesOk)
        assertEquals("duckstation", vm.state.value.systems.first { it.platformId == "playstation" }.activeRouteId)
        assertEquals("snes9x", vm.state.value.systems.first { it.platformId == "snes" }.activeRouteId)
        assertNull(vm.state.value.savingPlatformId)
    }

    @Test fun setSystemDefaultClearsSavingPlatformIdAndReportsFalseWhenRepositoryThrows() = runBlocking {
        val repo = object : EmulatorsHubRepository {
            override suspend fun scan(): EmulatorsHubSnapshot = EmulatorsHubSnapshot(emptyList(), emptyList())
            override suspend fun setSystemDefault(platformId: String, routeId: String?): Boolean {
                throw IllegalStateException("simulated write failure")
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = EmulatorsHubViewModel(repository = repo, ioDispatcher = Dispatchers.Unconfined, testScope = scope)
        vm.ensureLoaded()

        var doneResult: Boolean? = null
        vm.setSystemDefault("snes", "snes9x") { doneResult = it }
        assertEquals(false, doneResult)
        assertNull("savingPlatformId must clear cleanly on exception", vm.state.value.savingPlatformId)
    }

    @Test fun refreshClearsLoadingWhenRepositoryThrows() = runBlocking {
        val repo = object : EmulatorsHubRepository {
            override suspend fun scan(): EmulatorsHubSnapshot {
                throw IllegalStateException("simulated scan failure")
            }
            override suspend fun setSystemDefault(platformId: String, routeId: String?): Boolean = true
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = EmulatorsHubViewModel(repository = repo, ioDispatcher = Dispatchers.Unconfined, testScope = scope)
        vm.refresh()
        assertFalse("loading must clear cleanly on scan exception", vm.state.value.loading)
    }

    @Test fun setSystemDefaultNullClearsActiveRouteBackToAuto() = runBlocking {
        val sample = EmulatorsHubSnapshot(
            installed = emptyList(),
            systems = listOf(
                SystemDefaultSummary(
                    platformId = "snes",
                    displayName = "SNES",
                    activeRouteId = "snes9x",
                    availablePlayers = listOf(SystemPlayerOption("snes9x", "Snes9x EX+", false)),
                ),
            ),
        )
        val repo = object : EmulatorsHubRepository {
            override suspend fun scan(): EmulatorsHubSnapshot = sample
            override suspend fun setSystemDefault(platformId: String, routeId: String?): Boolean = true
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = EmulatorsHubViewModel(repository = repo, ioDispatcher = Dispatchers.Unconfined, testScope = scope)
        vm.ensureLoaded()
        assertEquals("snes9x", vm.state.value.systems.single().activeRouteId)

        var done: Boolean? = null
        vm.setSystemDefault("snes", null) { done = it }
        assertEquals(true, done)
        assertNull(vm.state.value.systems.single().activeRouteId)
    }

    @Test fun closeFallbackCancelsInFlightScanJobCleanly() = runBlocking {
        val gate = CompletableDeferred<EmulatorsHubSnapshot>()
        var cancelled = false
        val repo = object : EmulatorsHubRepository {
            override suspend fun scan(): EmulatorsHubSnapshot {
                try {
                    return gate.await()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    cancelled = true
                    throw e
                }
            }
            override suspend fun setSystemDefault(platformId: String, routeId: String?): Boolean = true
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = EmulatorsHubViewModel(repository = repo, ioDispatcher = Dispatchers.Unconfined, testScope = scope)
        vm.refresh()
        assertTrue(vm.state.value.loading)

        vm.closeFallback()
        assertTrue("closeFallback must cancel in-flight refresh job", cancelled)
    }
}
