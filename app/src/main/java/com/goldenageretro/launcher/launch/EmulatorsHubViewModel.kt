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
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.SearchLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
) {
    val unverifiedRetroArchPackages: List<InstalledEmulatorSummary>
        get() = installed.filter { it.coreStatus is RetroArchCoreStatus.Unverified }
}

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
 * Injected via [factory] so no Android Context leaks into public ViewModel methods; serializes scans against writes.
 */
internal class EmulatorsHubViewModel(
    private val repository: EmulatorsHubRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val testScope: CoroutineScope? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(EmulatorsHubUiState())
    val state: StateFlow<EmulatorsHubUiState> = _state.asStateFlow()
    private var loaded = false
    private var refreshJob: Job? = null
    private val opMutex = Mutex()
    private var mutationSeq = 0L
    private var pendingSaves = 0

    /** Rotation-safe pending RetroArch SAF core access request owned by the ViewModel across picker trips. */
    var pendingCoreRequest: RetroArchCoreAccessRequest? = null

    private val workScope: CoroutineScope get() = testScope ?: viewModelScope

    /** Cancels [viewModelScope] when instantiated outside a [ViewModelStoreOwner] fallback path. */
    fun closeFallback() {
        refreshJob?.cancel()
        if (testScope == null) viewModelScope.cancel()
    }

    fun ensureLoaded() {
        if (loaded) return
        loaded = true
        refresh()
    }

    fun selectTab(tab: EmulatorsHubTab) {
        _state.update { current -> if (current.tab == tab) current else current.copy(tab = tab) }
    }

    fun toggleTab() {
        _state.update { current ->
            val next = if (current.tab == EmulatorsHubTab.INSTALLED) {
                EmulatorsHubTab.BY_SYSTEM
            } else {
                EmulatorsHubTab.INSTALLED
            }
            current.copy(tab = next)
        }
    }

    fun refresh() {
        refreshJob?.cancel()
        val seq = ++mutationSeq
        _state.update { it.copy(loading = true) }
        refreshJob = workScope.launch {
            val snap = try {
                opMutex.withLock {
                    if (mutationSeq != seq) return@launch
                    withContext(ioDispatcher) { repository.scan() }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (mutationSeq == seq) _state.update { it.copy(loading = false) }
                return@launch
            }
            if (mutationSeq != seq) return@launch
            _state.update {
                it.copy(
                    loading = false,
                    installed = snap.installed,
                    systems = snap.systems,
                )
            }
        }
    }

    fun setSystemDefault(
        platformId: String,
        routeId: String?,
        onDone: (Boolean) -> Unit = {},
    ) {
        // Cancel any in-flight scan and serialize writes via opMutex so overlapping saves never race.
        refreshJob?.cancel()
        mutationSeq++
        pendingSaves++
        _state.update { it.copy(loading = false, savingPlatformId = platformId) }
        workScope.launch {
            var ok = false
            try {
                ok = opMutex.withLock {
                    withContext(ioDispatcher) { repository.setSystemDefault(platformId, routeId) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ok = false
            } finally {
                pendingSaves = (pendingSaves - 1).coerceAtLeast(0)
                if (pendingSaves == 0 && !ok) {
                    _state.update { if (it.savingPlatformId != null) it.copy(savingPlatformId = null) else it }
                }
            }
            _state.update { current ->
                val updated = if (ok) {
                    current.systems.map { row ->
                        if (row.platformId == platformId) row.copy(activeRouteId = routeId) else row
                    }
                } else {
                    current.systems
                }
                current.copy(
                    systems = updated,
                    savingPlatformId = if (pendingSaves == 0) null else current.savingPlatformId,
                )
            }
            onDone(ok)
        }
    }

    companion object {
        fun factory(context: Context): ViewModelProvider.Factory {
            val app = context.applicationContext
            return object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    requireNotNull(modelClass.cast(EmulatorsHubViewModel(AndroidEmulatorsHubRepository(app)))) {
                        "Unsupported ViewModel class: ${modelClass.name}"
                    }
            }
        }
    }
}

/**
 * When multiple installed packages share an identical app label (e.g., two Citra builds), append a concise variant
 * suffix derived from each package's distinguishing segment so neither cards nor pickers show duplicate names.
 */
internal fun disambiguateEmulatorLabels(raw: Map<String, String>): Map<String, String> {
    val grouped = raw.entries.groupBy { it.value.trim().lowercase() }
    val out = LinkedHashMap<String, String>(raw.size)
    for ((pkg, label) in raw) {
        val siblings = grouped[label.trim().lowercase()].orEmpty()
        if (siblings.size <= 1) {
            out[pkg] = label
        } else {
            val generic = setOf("com", "org", "net", "io", "app", "android")
            val segs = pkg.split('.').filter { it.isNotBlank() && it.lowercase() !in generic }
            val lastSeg = segs.lastOrNull() ?: pkg
            val sameLast = siblings.count { (otherPkg, _) ->
                val otherLast = otherPkg.split('.').lastOrNull { it.isNotBlank() && it.lowercase() !in generic }
                    ?: otherPkg
                otherLast.equals(lastSeg, ignoreCase = true)
            }
            val twoSeg = if (segs.size >= 2) segs.takeLast(2).joinToString(".") else lastSeg
            val sameTwo = siblings.count { (otherPkg, _) ->
                val otherSegs = otherPkg.split('.').filter { it.isNotBlank() && it.lowercase() !in generic }
                val otherTwo = if (otherSegs.size >= 2) otherSegs.takeLast(2).joinToString(".")
                else otherSegs.lastOrNull() ?: otherPkg
                otherTwo.equals(twoSeg, ignoreCase = true)
            }
            val suffix = when {
                sameLast <= 1 -> lastSeg
                sameTwo <= 1 -> twoSeg
                else -> pkg
            }
            out[pkg] = "$label ($suffix)"
        }
    }
    return out
}

/** Fast, read-only count of installed emulator packages (including CustomRoutes) for onboarding checklists. */
internal fun countInstalledEmulators(context: Context): Int {
    val routes = EmulatorRoutes.offered()
    val packages = LinkedHashSet<String>()
    for (route in routes) {
        if (BorrowedEmulatorPackages.allows(context, route)) {
            packages += route.packageName
        }
    }
    for (custom in CustomRoutes.allRoutes(context)) {
        packages += custom.packageName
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

/** Fast, read-only list of all installed emulator display labels matching the Emulators Hub count exactly. */
internal fun listInstalledEmulatorLabels(context: Context): List<String> {
    val packages = LinkedHashSet<String>()
    for (route in EmulatorRoutes.offered()) {
        if (BorrowedEmulatorPackages.allows(context, route)) {
            packages += route.packageName
        }
    }
    for (custom in CustomRoutes.allRoutes(context)) {
        packages += custom.packageName
    }
    val pm = context.packageManager
    val rawLabels = LinkedHashMap<String, String>()
    for (pkg in packages) {
        val label = try {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().take(48)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } ?: continue
        rawLabels[pkg] = label
    }
    val disambiguated = disambiguateEmulatorLabels(rawLabels)
    return disambiguated.entries
        .sortedWith(
            compareByDescending<Map.Entry<String, String>> { it.key in EmulatorRoutes.retroArchPackages }
                .thenBy { it.value.lowercase() },
        )
        .map { it.value }
}

/**
 * Full read-only IO scan of installed emulators (including CustomRoutes), verified RetroArch cores, and durable
 * per-system default routes.
 */
internal suspend fun scanEmulatorsHubSnapshot(context: Context): EmulatorsHubSnapshot {
    val builtIn = EmulatorRoutes.offered()
    val byPackage = LinkedHashMap<String, MutableList<EmulatorRoute>>()
    val bySystem = LinkedHashMap<String, MutableList<EmulatorRoute>>()
    for (route in builtIn) {
        if (!BorrowedEmulatorPackages.allows(context, route)) continue
        byPackage.getOrPut(route.packageName) { ArrayList() }.add(route)
        for (sys in route.systems) {
            bySystem.getOrPut(sys) { ArrayList() }.add(route)
        }
    }
    // Single parse of user-added CustomRoutes including custom-only systems not in builtIn.
    for (custom in CustomRoutes.allRoutes(context)) {
        byPackage.getOrPut(custom.packageName) { ArrayList() }.add(custom)
        for (sys in custom.systems) {
            bySystem.getOrPut(sys) { ArrayList() }.add(custom)
        }
    }

    val pm = context.packageManager
    val rawLabels = LinkedHashMap<String, String>()
    for (pkg in byPackage.keys) {
        currentCoroutineContext().ensureActive()
        val label = try {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().take(48)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } ?: continue
        rawLabels[pkg] = label
    }
    val installedLabels = disambiguateEmulatorLabels(rawLabels)

    val coreInventory = RetroArchCoreInventory(context)
    val verifiedCores = HashMap<Pair<String, String>, Boolean>()
    val found = ArrayList<InstalledEmulatorSummary>()
    for ((pkg, pkgRoutes) in byPackage) {
        currentCoroutineContext().ensureActive()
        val label = installedLabels[pkg] ?: continue
        val systems = pkgRoutes.flatMap { it.systems }.distinct().map(SearchLibrary::systemName).sorted()
        val coreStatus = if (pkg in EmulatorRoutes.retroArchPackages) {
            val distinctCoreRoutes = pkgRoutes
                .filter { it.handoff is Handoff.RetroArchCore }
                .distinctBy { (it.handoff as Handoff.RetroArchCore).core }
            var verifiedCount = 0
            for (route in distinctCoreRoutes) {
                currentCoroutineContext().ensureActive()
                val coreName = (route.handoff as Handoff.RetroArchCore).core
                val ok = coreInventory.inspect(route) is CorePresence.Verified
                verifiedCores[pkg to coreName] = ok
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

    val savedDefaults = try {
        GameLaunches.open(context).preferences().allSystemDefaults()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        emptyMap()
    }
    val systemRows = bySystem.entries.map { (platformId, sysRoutes) ->
        val options = ArrayList<SystemPlayerOption>()
        val seenRouteIds = HashSet<String>()
        for (route in sysRoutes) {
            if (!seenRouteIds.add(route.id)) continue
            val pkgLabel = installedLabels[route.packageName] ?: continue
            val handoff = route.handoff
            if (handoff is Handoff.RetroArchCore) {
                val coreKey = route.packageName to handoff.core
                val ok = verifiedCores.getOrPut(coreKey) {
                    coreInventory.inspect(route) is CorePresence.Verified
                }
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
    val fingerprint = GameLauncher(context, launches).use { it.routeFingerprint(route) } ?: return false
    return launches.preferences().setSystemDefault(platformId, route.id, fingerprint)
}
