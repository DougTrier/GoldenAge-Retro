/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.Context
import android.content.pm.PackageManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Verified core-inventory summary for an installed RetroArch build. */
internal sealed interface RetroArchCoreStatus {
    data object NotRetroArch : RetroArchCoreStatus
    data class Verified(val count: Int) : RetroArchCoreStatus
    data object Unverified : RetroArchCoreStatus
}

/** Snapshot of one installed emulator package discovered across built-in routes. */
internal data class InstalledEmulatorSummary(
    val packageName: String,
    val label: String,
    val systems: List<String>,
    val coreStatus: RetroArchCoreStatus,
)

/** Immutable UI state owned by [EmulatorsHubViewModel]. */
internal data class EmulatorsHubUiState(
    val loading: Boolean = true,
    val installed: List<InstalledEmulatorSummary> = emptyList(),
)

/**
 * Lifecycle-scoped UDF state holder for the Emulators & Cores Settings Hub.
 * Performs all PackageManager and RetroArch core-inventory verification off the main thread.
 */
internal class EmulatorsHubViewModel : ViewModel() {
    private val _state = MutableStateFlow(EmulatorsHubUiState())
    val state: StateFlow<EmulatorsHubUiState> = _state.asStateFlow()
    private var loaded = false

    fun ensureLoaded(context: Context) {
        if (loaded) return
        loaded = true
        refresh(context)
    }

    fun refresh(context: Context) {
        val app = context.applicationContext
        _state.value = _state.value.copy(loading = true)
        viewModelScope.launch {
            val found = withContext(Dispatchers.IO) { scanInstalledEmulatorsWithCores(app) }
            _state.value = EmulatorsHubUiState(loading = false, installed = found)
        }
    }
}

/** Fast, read-only count of installed emulator packages for onboarding checklists. */
internal fun countInstalledEmulators(context: Context): Int {
    val routes = EmulatorRoutes.offered()
    val packages = LinkedHashSet<String>()
    for (route in routes) {
        if (BorrowedEmulatorPackages.allows(context, route)) packages += route.packageName
    }
    val pm = context.packageManager
    var count = 0
    for (pkg in packages) {
        val present = try {
            pm.getApplicationInfo(pkg, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
        if (present) count++
    }
    return count
}

/**
 * Full read-only IO scan of installed emulators known to [EmulatorRoutes.offered], including actual
 * [RetroArchCoreInventory] verification for any installed RetroArch package (never guessing core presence).
 */
internal suspend fun scanInstalledEmulatorsWithCores(context: Context): List<InstalledEmulatorSummary> {
    val routes = EmulatorRoutes.offered()
    val byPackage = LinkedHashMap<String, MutableList<EmulatorRoute>>()
    for (route in routes) {
        if (!BorrowedEmulatorPackages.allows(context, route)) continue
        byPackage.getOrPut(route.packageName) { ArrayList() }.add(route)
    }
    val pm = context.packageManager
    val coreInventory = RetroArchCoreInventory(context)
    val found = ArrayList<InstalledEmulatorSummary>()
    for ((pkg, pkgRoutes) in byPackage) {
        val label = try {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().take(48)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } ?: continue
        val systems = pkgRoutes.flatMap { it.systems }.distinct().map(::formatSystemName).sorted()
        val coreStatus = if (pkg in EmulatorRoutes.retroArchPackages) {
            val distinctCoreRoutes = pkgRoutes
                .filter { it.handoff is Handoff.RetroArchCore }
                .distinctBy { (it.handoff as Handoff.RetroArchCore).core }
            var verifiedCount = 0
            for (route in distinctCoreRoutes) {
                if (coreInventory.inspect(route) is CorePresence.Verified) verifiedCount++
            }
            if (verifiedCount > 0) RetroArchCoreStatus.Verified(verifiedCount) else RetroArchCoreStatus.Unverified
        } else {
            RetroArchCoreStatus.NotRetroArch
        }
        found += InstalledEmulatorSummary(
            packageName = pkg,
            label = label,
            systems = systems,
            coreStatus = coreStatus,
        )
    }
    return found.sortedWith(
        compareByDescending<InstalledEmulatorSummary> { it.coreStatus !is RetroArchCoreStatus.NotRetroArch }
            .thenBy { it.label.lowercase() },
    )
}

private fun formatSystemName(id: String): String = when (id) {
    "3do" -> "3DO"
    "amstrad-cpc" -> "Amstrad CPC"
    "c64" -> "C64"
    "dos" -> "DOS"
    "msx" -> "MSX"
    "pc-engine" -> "PC Engine"
    "pc-engine-cd" -> "PC Engine CD"
    "pc-fx" -> "PC-FX"
    "sg-1000" -> "SG-1000"
    "zx-spectrum" -> "ZX Spectrum"
    "nes" -> "NES"
    "super-nintendo" -> "SNES"
    "nintendo-64" -> "N64"
    "gamecube" -> "GameCube"
    "wii" -> "Wii"
    "switch" -> "Switch"
    "gameboy" -> "Game Boy"
    "gameboy-color" -> "GBC"
    "gameboy-advance" -> "GBA"
    "nintendo-ds" -> "DS"
    "nintendo-3ds" -> "3DS"
    "playstation" -> "PS1"
    "playstation-2" -> "PS2"
    "playstation-3" -> "PS3"
    "psp" -> "PSP"
    "ps-vita" -> "PS Vita"
    "mega-drive" -> "Genesis"
    "master-system" -> "Master System"
    "game-gear" -> "Game Gear"
    "saturn" -> "Saturn"
    "dreamcast" -> "Dreamcast"
    "arcade" -> "Arcade"
    "windows" -> "PC / Windows"
    else -> id.split('-').joinToString(" ") { part ->
        part.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }
}
