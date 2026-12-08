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
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.SearchLibrary
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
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

/** One installed, ready-to-launch player option for a given system (standalone emulator or verified RetroArch core). */
internal data class SystemPlayerOption(
    val routeId: String,
    val label: String,
    val isRetroArch: Boolean,
)

/** Per-system emulator readiness & active default route summary for the By System view. */
internal data class SystemDefaultSummary(
    val platformId: String,
    val displayName: String,
    val activeRouteId: String?,
    val availablePlayers: List<SystemPlayerOption>,
) {
    val activePlayerLabel: String?
        get() = activeRouteId?.let { id -> availablePlayers.firstOrNull { it.routeId == id }?.label }
}

internal enum class EmulatorsHubTab { INSTALLED, BY_SYSTEM }

internal data class EmulatorsHubSnapshot(
    val installed: List<InstalledEmulatorSummary>,
    val systems: List<SystemDefaultSummary>,
)

/** Immutable UI state owned by [EmulatorsHubViewModel]. */
internal data class EmulatorsHubUiState(
    val loading: Boolean = true,
    val tab: EmulatorsHubTab = EmulatorsHubTab.INSTALLED,
    val installed: List<InstalledEmulatorSummary> = emptyList(),
    val systems: List<SystemDefaultSummary> = emptyList(),
    val savingPlatformId: String? = null,
)

internal interface EmulatorsHubRepository {
    suspend fun scan(): EmulatorsHubSnapshot
    suspend fun setSystemDefault(platformId: String, routeId: String?): Boolean
}

private class AndroidEmulatorsHubRepository(private val app: Context) : EmulatorsHubRepository {
    override suspend fun scan(): EmulatorsHubSnapshot = scanEmulatorsHubSnapshot(app)
    override suspend fun setSystemDefault(platformId: String, routeId: String?): Boolean =
        saveSystemDefaultRoute(app, platformId, routeId)
}

/**
 * Lifecycle-scoped UDF state holder for the Emulators & Cores Settings Hub.
 * Performs all PackageManager, RetroArch core-inventory, and durable system-default operations off Main.
 */
internal class EmulatorsHubViewModel(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val testRepository: EmulatorsHubRepository? = null,
    private val testScope: CoroutineScope? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(EmulatorsHubUiState())
    val state: StateFlow<EmulatorsHubUiState> = _state.asStateFlow()
    private var loaded = false

    private val workScope: CoroutineScope get() = testScope ?: viewModelScope

    private fun repo(context: Context?): EmulatorsHubRepository =
        testRepository ?: AndroidEmulatorsHubRepository(requireNotNull(context).applicationContext)

    fun ensureLoaded(context: Context? = null) {
        if (loaded) return
        loaded = true
        refresh(context)
    }

    fun selectTab(tab: EmulatorsHubTab) {
        if (_state.value.tab != tab) {
            _state.value = _state.value.copy(tab = tab)
        }
    }

    fun toggleTab() {
        val next = if (_state.value.tab == EmulatorsHubTab.INSTALLED) {
            EmulatorsHubTab.BY_SYSTEM
        } else {
            EmulatorsHubTab.INSTALLED
        }
        _state.value = _state.value.copy(tab = next)
    }

    fun refresh(context: Context? = null) {
        val repository = repo(context)
        _state.value = _state.value.copy(loading = true)
        workScope.launch {
            val snap = withContext(ioDispatcher) { repository.scan() }
            _state.value = _state.value.copy(
                loading = false,
                installed = snap.installed,
                systems = snap.systems,
            )
        }
    }

    fun setSystemDefault(
        context: Context? = null,
        platformId: String,
        routeId: String?,
        onDone: (Boolean) -> Unit = {},
    ) {
        val repository = repo(context)
        _state.value = _state.value.copy(savingPlatformId = platformId)
        workScope.launch {
            val ok = withContext(ioDispatcher) { repository.setSystemDefault(platformId, routeId) }
            val updated = if (ok) {
                _state.value.systems.map { row ->
                    if (row.platformId == platformId) row.copy(activeRouteId = routeId) else row
                }
            } else {
                _state.value.systems
            }
            _state.value = _state.value.copy(systems = updated, savingPlatformId = null)
            onDone(ok)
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
 * Full read-only IO scan of installed emulators, verified RetroArch cores, and per-system default routes.
 */
internal suspend fun scanEmulatorsHubSnapshot(context: Context): EmulatorsHubSnapshot {
    val routes = EmulatorRoutes.offered()
    val byPackage = LinkedHashMap<String, MutableList<EmulatorRoute>>()
    val bySystem = LinkedHashMap<String, MutableList<EmulatorRoute>>()
    for (route in routes) {
        if (!BorrowedEmulatorPackages.allows(context, route)) continue
        byPackage.getOrPut(route.packageName) { ArrayList() }.add(route)
        for (sys in route.systems) {
            bySystem.getOrPut(sys) { ArrayList() }.add(route)
        }
    }
    val pm = context.packageManager
    val coreInventory = RetroArchCoreInventory(context)
    val installedLabels = LinkedHashMap<String, String>()
    val verifiedCores = HashMap<String, Boolean>()
    val found = ArrayList<InstalledEmulatorSummary>()

    for ((pkg, pkgRoutes) in byPackage) {
        val label = try {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().take(48)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } ?: continue
        installedLabels[pkg] = label
        val systems = pkgRoutes.flatMap { it.systems }.distinct().map(SearchLibrary::systemName).sorted()
        val coreStatus = if (pkg in EmulatorRoutes.retroArchPackages) {
            val distinctCoreRoutes = pkgRoutes
                .filter { it.handoff is Handoff.RetroArchCore }
                .distinctBy { (it.handoff as Handoff.RetroArchCore).core }
            var verifiedCount = 0
            for (route in distinctCoreRoutes) {
                val ok = coreInventory.inspect(route) is CorePresence.Verified
                verifiedCores[route.id] = ok
                if (ok) verifiedCount++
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

    val savedDefaults = runCatching { GameLaunches.open(context).preferences().allSystemDefaults() }
        .getOrDefault(emptyMap())
    val systemRows = bySystem.entries.map { (platformId, sysRoutes) ->
        val options = ArrayList<SystemPlayerOption>()
        val seenRouteIds = HashSet<String>()
        for (route in sysRoutes) {
            if (!seenRouteIds.add(route.id)) continue
            val pkgLabel = installedLabels[route.packageName] ?: continue
            val handoff = route.handoff
            if (handoff is Handoff.RetroArchCore) {
                val ok = verifiedCores[route.id] ?: (coreInventory.inspect(route) is CorePresence.Verified)
                if (!ok) continue
                val coreLabel = handoff.core.removeSuffix("_libretro_android.so").removeSuffix("_libretro.so")
                options += SystemPlayerOption(
                    routeId = route.id,
                    label = "$pkgLabel · $coreLabel",
                    isRetroArch = true,
                )
            } else {
                options += SystemPlayerOption(
                    routeId = route.id,
                    label = pkgLabel,
                    isRetroArch = false,
                )
            }
        }
        val saved = savedDefaults[SearchLibrary.canonicalSystem(platformId)]?.routeId
        SystemDefaultSummary(
            platformId = platformId,
            displayName = SearchLibrary.systemName(platformId),
            activeRouteId = saved,
            availablePlayers = options,
        )
    }.sortedWith(
        compareByDescending<SystemDefaultSummary> { it.availablePlayers.isNotEmpty() }
            .thenBy { it.displayName.lowercase() },
    )

    val sortedInstalled = found.sortedWith(
        compareByDescending<InstalledEmulatorSummary> { it.coreStatus !is RetroArchCoreStatus.NotRetroArch }
            .thenBy { it.label.lowercase() },
    )
    return EmulatorsHubSnapshot(installed = sortedInstalled, systems = systemRows)
}

/** Computes the exact verified route fingerprint via [GameLauncher] and writes the system default durably. */
internal suspend fun saveSystemDefaultRoute(context: Context, platformId: String, routeId: String?): Boolean {
    val launches = GameLaunches.open(context)
    if (routeId == null) {
        return launches.preferences().setSystemDefault(platformId, null, null)
    }
    val route = (EmulatorRoutes.installedSystem(context, platformId) + CustomRoutes.forSystem(context, platformId))
        .firstOrNull { it.id == routeId && platformId in it.systems } ?: return false
    val fingerprint = GameLauncher(context, launches).routeFingerprint(route) ?: return false
    return launches.preferences().setSystemDefault(platformId, route.id, fingerprint)
}
