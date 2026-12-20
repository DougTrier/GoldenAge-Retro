/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import android.content.Context
import androidx.core.content.edit
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.art.FreeArtBatch
import com.goldenageretro.launcher.art.FreeBoxArt
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.storage.ArtLimit
import com.goldenageretro.launcher.storage.StorageCare
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.SearchLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** One scanned platform eligible for free box art download inside [PostScanArtOffer]. */
internal data class PostScanArtPlatform(
    val platformId: String,
    val displayName: String,
    val gameCount: Int,
)

/**
 * Snapshot presented to the user once after the first full ROM scan so they explicitly choose which
 * platforms (and optional storage cap) should download free box art (INV-ONB-10 / INV-ONB-15).
 */
internal data class PostScanArtOffer(
    val totalEligibleGames: Int,
    val platforms: List<PostScanArtPlatform>,
    val initialSelectedPlatformIds: Set<String>,
    val freeSpaceBytes: Long?,
    val currentArtLimitBytes: Long?,
) {
    val isLargeLibrary: Boolean get() = totalEligibleGames > FirstRunAutoSetup.SMALL_LIBRARY_PRESELECT_MAX
}

/**
 * INV-ONB-10 / INV-ONB-15: Explicit-consent first-run post-scan Free Box Art orchestrator
 * (Android 11-17+, zero new permissions).
 *
 * Immediately after the very first full ROM scan publishes games, never downloads artwork silently.
 * Instead publishes [pendingArtOffer] listing each scanned platform with its game count, available
 * device storage, and an optional [ArtLimit] storage cap. Small libraries (<= 150 eligible games)
 * pre-select platforms for 1-click confirmation; large libraries (> 150 eligible games, e.g. 7,500
 * titles) start unselected so storage is never consumed without deliberate platform selection.
 */
internal object FirstRunAutoSetup {
    private const val PREFS_NAME = "goldenage_first_run_auto_setup"
    private const val KEY_AUTO_ART_OFFERED = "auto_free_art_offered_v2"
    private const val MB = 1000L * 1000

    /** Libraries at or below this eligible-game count pre-select platforms for 1-click download. */
    const val SMALL_LIBRARY_PRESELECT_MAX = 150

    /** Storage cap choices offered directly inside the post-scan platform art picker (decimal MB/GB). */
    val ART_CAP_CHOICES: List<Long?> = listOf(null, 500 * MB, 1000 * MB, 2000 * MB)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val offerState = MutableStateFlow<PostScanArtOffer?>(null)
    val pendingArtOffer: StateFlow<PostScanArtOffer?> = offerState
    private val emulatorOfferState = MutableStateFlow<Set<String>?>(null)
    val pendingEmulatorOffer: StateFlow<Set<String>?> = emulatorOfferState
    private var deferredArtOffer: PostScanArtOffer? = null

    internal fun shouldOfferPostScanArtPicker(
        platformScopedScan: Boolean,
        status: LibraryScanStatus,
        alreadyOffered: Boolean,
        freeArtRunning: Boolean,
    ): Boolean = !platformScopedScan &&
        !alreadyOffered &&
        !freeArtRunning &&
        status is LibraryScanStatus.Published &&
        status.gameCount > 0L

    internal fun supportsFreeArt(platformId: String?): Boolean =
        platformId != null && (FreeBoxArt.system(platformId) != null || FreeBoxArt.usesSteam(platformId))

    internal fun buildPostScanArtOffer(
        games: List<LibraryGamePreview>,
        freeSpaceBytes: Long?,
        currentArtLimitBytes: Long?,
        nameForPlatform: (String) -> String = SearchLibrary::systemName,
    ): PostScanArtOffer? {
        val counts = LinkedHashMap<String, Int>()
        for (game in games) {
            val pid = game.platformId ?: continue
            if (!supportsFreeArt(pid)) continue
            counts[pid] = (counts[pid] ?: 0) + 1
        }
        if (counts.isEmpty()) return null
        val platforms = counts.entries
            .map { (pid, count) -> PostScanArtPlatform(pid, nameForPlatform(pid), count) }
            .sortedBy { it.displayName.lowercase(java.util.Locale.ROOT) }
        val totalEligible = platforms.sumOf { it.gameCount }
        val initialSelected = if (totalEligible <= SMALL_LIBRARY_PRESELECT_MAX) {
            platforms.mapTo(LinkedHashSet()) { it.platformId }
        } else {
            emptySet()
        }
        return PostScanArtOffer(
            totalEligibleGames = totalEligible,
            platforms = platforms,
            initialSelectedPlatformIds = initialSelected,
            freeSpaceBytes = freeSpaceBytes,
            currentArtLimitBytes = currentArtLimitBytes,
        )
    }

    internal fun filterGamesForSelectedPlatforms(
        games: List<LibraryGamePreview>,
        selectedPlatformIds: Set<String>,
    ): List<LibraryGamePreview> {
        if (selectedPlatformIds.isEmpty()) return emptyList()
        return games.filter { it.platformId != null && it.platformId in selectedPlatformIds }
    }

    internal fun scannedRomPlatforms(games: List<LibraryGamePreview>): Set<String> =
        games.mapNotNullTo(LinkedHashSet()) { it.platformId?.takeIf { pid -> pid != "android" } }

    /**
     * INV-ONB-17: True when [scannedPlatforms] has ROM systems yet zero installed packages cover any of them,
     * triggering the scanned-platforms-only Emulator Setup dialog right after first scan.
     */
    internal fun shouldOfferPostScanEmulatorCatalog(
        scannedPlatforms: Set<String>,
        installedCatalogPackages: Set<String>,
    ): Boolean {
        if (scannedPlatforms.isEmpty()) return false
        val anyCovered = installedCatalogPackages.any { pkg ->
            EmulatorRoutes.supportedPlatformsForPackage(pkg).any { it in scannedPlatforms }
        }
        return !anyCovered
    }

    fun openEmulatorCatalogForPlatforms(platforms: Set<String>) {
        if (platforms.isNotEmpty()) emulatorOfferState.value = platforms
    }

    fun dismissEmulatorOffer() {
        emulatorOfferState.value = null
        deferredArtOffer?.let { next ->
            deferredArtOffer = null
            offerState.value = next
        }
    }

    fun onScanFinished(context: Context, platformId: String?, status: LibraryScanStatus) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val already = prefs.getBoolean(KEY_AUTO_ART_OFFERED, false)
        val running = FreeArtBatch.progress.value?.running == true
        if (!shouldOfferPostScanArtPicker(platformId != null, status, already, running)) return
        prefs.edit { putBoolean(KEY_AUTO_ART_OFFERED, true) }
        loadPostScanOffersAsync(app)
    }

    /** Manually opens the platform-selectable Free Box Art picker (e.g. from QuickScanActions). */
    fun openArtPickerNow(context: Context) {
        val app = context.applicationContext
        if (FreeArtBatch.progress.value?.running == true) return
        scope.launch {
            try {
                val games = LibraryShelf.every(app, LibraryBrowseScope.LIBRARY_VISIBLE, null)
                val offer = buildPostScanArtOffer(
                    games = games,
                    freeSpaceBytes = StorageCare.free(app),
                    currentArtLimitBytes = ArtLimit(app).read(),
                )
                if (offer != null) offerState.value = offer
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                // Storage busy or unreadable: keep library untouched and never surface an error modal.
            }
        }
    }

    private fun loadPostScanOffersAsync(app: Context) {
        scope.launch {
            try {
                val games = LibraryShelf.every(app, LibraryBrowseScope.LIBRARY_VISIBLE, null)
                val platforms = scannedRomPlatforms(games)
                val installedCatalog = EmulatorUpdateCatalog.ENTRIES
                    .filter { isPackageInstalled(app, it.packageName) }
                    .mapTo(LinkedHashSet()) { it.packageName }
                val artOffer = buildPostScanArtOffer(
                    games = games,
                    freeSpaceBytes = StorageCare.free(app),
                    currentArtLimitBytes = ArtLimit(app).read(),
                )
                if (shouldOfferPostScanEmulatorCatalog(platforms, installedCatalog)) {
                    deferredArtOffer = artOffer
                    emulatorOfferState.value = platforms
                } else if (artOffer != null) {
                    offerState.value = artOffer
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                // Storage busy or unreadable: keep library untouched and never surface an error modal.
            }
        }
    }

    fun dismissArtOffer() {
        offerState.value = null
    }

    fun startSelectedArt(
        context: Context,
        selectedPlatformIds: Set<String>,
        chosenLimitBytes: Long?,
    ) {
        val offer = offerState.value
        offerState.value = null
        if (selectedPlatformIds.isEmpty()) return
        val app = context.applicationContext
        scope.launch {
            try {
                ArtLimit(app).save(chosenLimitBytes)
                val games = LibraryShelf.every(app, LibraryBrowseScope.LIBRARY_VISIBLE, null)
                val filtered = filterGamesForSelectedPlatforms(games, selectedPlatformIds)
                if (filtered.isEmpty()) return@launch
                val label = when {
                    offer != null && selectedPlatformIds.size == offer.platforms.size ->
                        app.getString(R.string.browser_all_platforms)
                    selectedPlatformIds.size == 1 ->
                        SearchLibrary.systemName(selectedPlatformIds.first())
                    else ->
                        app.resources.getQuantityString(
                            R.plurals.quick_scan_art_platforms_count,
                            selectedPlatformIds.size,
                            selectedPlatformIds.size,
                        )
                }
                FreeArtBatch.start(app, filtered, label)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                // Offline or storage busy: leave library untouched and never surface an error modal.
            }
        }
    }
}
