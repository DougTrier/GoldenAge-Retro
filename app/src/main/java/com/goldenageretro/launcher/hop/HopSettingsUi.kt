/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.appearance.AppearanceButtons872
import com.goldenageretro.launcher.appearance.AppearancePanel872
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** Launches The Hop turntable directly (optionally dropping a matched [HopTrack] onto the platter). */
internal val LocalOpenHopForTrack = compositionLocalOf<((HopTrack?) -> Unit)?> { null }

/** Launches The Hop directly on a specific physical deck (`VINYL`, `CD`, or `TAPE`) and plays the matched [HopTrack]. */
internal val LocalOpenHopWithDeck = compositionLocalOf<((HopTrack, HopDeckMode) -> Unit)?> { null }

/** Settings section for The Hop (GoldenAge Records turntable), hosted inside Motion & Sound settings. */
@Composable
internal fun HopSettingsPanel(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val openHop = LocalOpenHopForTrack.current
    val scope = rememberCoroutineScope()
    val settings by remember(context) { HopSettingsStore.flow(context) }.collectAsState()
    var folderLabel by remember { mutableStateOf(HopCrate.savedFolderLabel(context)) }
    var cacheBytes by remember { mutableLongStateOf(0L) }
    var networkDialogOpen by remember { mutableStateOf(false) }
    val netManager = remember(context) { HopNetworkLibraryManager.shared(context) }
    val netProfiles by netManager.profilesFlow.collectAsState()
    val netRoots by netManager.rootsFlow.collectAsState()
    val artRepo = remember(context) { HopArtworkRepository.shared(context) }
    val artVersion by artRepo.version.collectAsState()
    LaunchedEffect(artRepo, artVersion) {
        cacheBytes = withContext(Dispatchers.IO) { artRepo.store.providerCacheBytes() }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        if (folder != null) {
            scope.launch {
                if (HopCrate.rememberAsync(context, folder)) {
                    folderLabel = HopCrate.savedFolderLabel(context)
                }
            }
        }
    }
    fun update(next: HopSettings) {
        val disabledOnline = settings.onlineArtEnabled && !next.onlineArtEnabled
        HopSettingsStore.save(context, next)
        if (disabledOnline) artRepo.onOnlineArtDisabled()
    }

    AppearancePanel872(theme) {
        Copy(stringResource(R.string.hop_settings_title), theme, MetricRole.BODY, ColorRole.ACCENT)
        Copy(stringResource(R.string.hop_settings_subtitle), theme, MetricRole.CAPTION, ColorRole.MUTED)
        Copy(
            "${stringResource(R.string.hop_settings_folder)}: ${folderLabel ?: stringResource(R.string.hop_settings_folder_none)}",
            theme,
            MetricRole.CAPTION,
        )
        val totalNetTracks = netRoots.filter { it.enabled }.sumOf { it.trackCount }
        Copy(
            "Network Libraries: ${netProfiles.size} server(s) · ${netRoots.size} folder(s) · $totalNetTracks indexed track(s)",
            theme,
            MetricRole.CAPTION,
            ColorRole.MUTED,
        )
        AppearanceButtons872(theme) {
            if (openHop != null) {
                Action(stringResource(R.string.hop_settings_open), theme, compact = true) { openHop(null) }
            }
            Action(stringResource(R.string.hop_settings_change_folder), theme, compact = true) {
                picker.launch(HopCrate.pickerStart(context))
            }
            Action("Network Libraries", theme, compact = true) { networkDialogOpen = true }
            if (netRoots.any { it.enabled }) {
                Action("Rescan Network", theme, compact = true) {
                    netRoots.filter { it.enabled }.forEach { netManager.startRescanRoot(it.id) }
                }
            }
        }
        if (networkDialogOpen) {
            HopNetworkLibraryDialog(theme = theme, onClose = { networkDialogOpen = false })
        }
        AppearanceButtons872(theme) {
            Action(
                "${stringResource(R.string.hop_settings_crackle)}: ${if (settings.crackleEnabled) "On" else "Off"}",
                theme,
                compact = true,
            ) { update(settings.copy(crackleEnabled = !settings.crackleEnabled)) }
            if (settings.crackleEnabled) {
                val nextLevel = when {
                    settings.crackleIntensity < 0.25f -> 0.35f
                    settings.crackleIntensity < 0.55f -> 0.65f
                    settings.crackleIntensity < 0.85f -> 0.90f
                    else -> 0.15f
                }
                val pct = (settings.crackleIntensity * 100).toInt()
                Action("${stringResource(R.string.hop_settings_crackle_level)}: $pct%", theme, compact = true) {
                    update(settings.copy(crackleIntensity = nextLevel))
                }
            }
            Action(
                "${stringResource(R.string.hop_settings_sfx)}: ${if (settings.mechanicalSfxEnabled) "On" else "Off"}",
                theme,
                compact = true,
            ) { update(settings.copy(mechanicalSfxEnabled = !settings.mechanicalSfxEnabled)) }
        }
        AppearanceButtons872(theme) {
            Action(
                "${stringResource(R.string.hop_settings_authentic)}: ${if (settings.authenticVinylDefault) "On" else "Off"}",
                theme,
                compact = true,
            ) { update(settings.copy(authenticVinylDefault = !settings.authenticVinylDefault)) }
            Action(
                "${stringResource(R.string.hop_settings_auto_drop)}: ${if (settings.autoDropOnLoad) "On" else "Off"}",
                theme,
                compact = true,
            ) { update(settings.copy(autoDropOnLoad = !settings.autoDropOnLoad)) }
            Action(
                "${stringResource(R.string.hop_settings_auto_return)}: ${if (settings.autoReturnTonearm) "On" else "Off"}",
                theme,
                compact = true,
            ) { update(settings.copy(autoReturnTonearm = !settings.autoReturnTonearm)) }
        }
        Copy(stringResource(R.string.hop_settings_online_art_disclosure), theme, MetricRole.CAPTION, ColorRole.MUTED)
        AppearanceButtons872(theme) {
            Action(
                "${stringResource(R.string.hop_settings_online_art)}: ${if (settings.onlineArtEnabled) "On" else "Off"}",
                theme,
                compact = true,
            ) { update(settings.copy(onlineArtEnabled = !settings.onlineArtEnabled)) }
            val capMb = (settings.artCacheCapBytes / (1024L * 1024L)).toInt()
            val usedMb = "%.1f".format(cacheBytes / (1024.0 * 1024.0))
            Action("${stringResource(R.string.hop_settings_art_cache_cap)}: ${capMb} MB ($usedMb MB used)", theme, compact = true) {
                val choices = HopSettingsStore.ART_CACHE_CAP_CHOICES
                val nextIdx = (choices.indexOf(settings.artCacheCapBytes) + 1) % choices.size
                update(settings.copy(artCacheCapBytes = choices[nextIdx]))
            }
            Action(stringResource(R.string.hop_settings_art_cache_clear), theme, compact = true) {
                scope.launch {
                    cacheBytes = withContext(Dispatchers.IO) {
                        artRepo.clearProviderCache()
                        artRepo.store.providerCacheBytes()
                    }
                }
            }
        }
    }
}
