/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.launcher.apps.focusIfPossible
import com.goldenageretro.launcher.art.FreeArtBatch
import com.goldenageretro.launcher.setup.DetectedFolderCandidate
import com.goldenageretro.launcher.setup.DeviceStorageProbe
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun QuickScanActions(theme: Theme, quick: QuickScan, onOpenFolders: () -> Unit,
    compact: Boolean = false, wrapDrives: Boolean = false, optional: @Composable () -> Unit = {}) {
    val context = LocalContext.current
    val plan = quick.plan
    val scan by ScanSession.folders.collectAsState()
    val hints by produceState<List<DetectedFolderCandidate>?>(null, quick) {
        if (quick.matches(context, emptySet())) {
            value = withContext(Dispatchers.IO) {
                try {
                    if (folderPickerComponent(context, quick.folders.requestIntent()) == null) emptyList()
                    else DeviceStorageProbe.gameHints(context)
                } catch (_: RuntimeException) { emptyList() }
            }
        } else value = emptyList()
    }
    val drives = hints.orEmpty()
    val retry = plan.retry
    val owner = scan.owner
    val primaryScanFocus = remember { FocusRequester() }
    val freeArt by FreeArtBatch.progress.collectAsState()
    val scope = rememberCoroutineScope()
    var artOfferDismissed by rememberSaveable { mutableStateOf(false) }
    val showPostScanFreeArt = shouldOfferQuickScanFreeArt(
        scanToken = plan.token,
        scanOwner = owner,
        freeArtRunning = freeArt?.running == true,
        freeArtStarted = freeArt != null,
        dismissed = artOfferDismissed,
    )
    // Keep permission actions out of the focus order until their drive and screen positions are known.
    if (hints == null && owner == null && retry == null && plan.pick == null) return
    val autoFocusScanCta = shouldAutoFocusQuickScanCta(
        drivesAvailable = drives.isNotEmpty(),
        scanOwner = owner,
        scanToken = plan.token,
        retryPending = retry != null,
        pickActive = plan.pick != null,
    )
    // INV-ONB-08 / INV-ONB-12: Wait for layout and re-assert focus when entering gamepad input mode so
    // pressing A on fresh launch reliably starts Scan "ROMs" instead of activating a background card.
    val inputMode = LocalInputModeManager.current.inputMode
    LaunchedEffect(autoFocusScanCta, drives.size, inputMode) {
        if (autoFocusScanCta) {
            withFrameNanos { }
            withFrameNanos { }
            focusIfPossible(primaryScanFocus)
        }
    }
    // Leave room for the entire first row under the pinned search header at large text sizes.
    val largeText = with(LocalDensity.current) { theme.metric(MetricRole.CAPTION).sp.toDp() >= 20.dp }
    val padding = if (largeText) 5.dp else 12.dp
    val spacing = if (largeText) 4.dp else 8.dp
    ManualGlassCard(theme, Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = padding),
            verticalArrangement = Arrangement.spacedBy(spacing)) {
            val label = when {
                owner != null -> R.string.library_head_scanning
                plan.pick != null -> R.string.quick_scan_wait
                retry != null -> R.string.quick_scan_partial
                plan.failed -> R.string.quick_scan_failed
                plan.token != null || drives.isEmpty() -> R.string.browser_check_folders
                else -> R.string.quick_scan_title
            }
            if (!compact || label != R.string.quick_scan_title) {
                Copy(stringResource(label), theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700)
            }
            // A horizontal scroller gives each label unbounded width. Let phone buttons wrap instead.
            val scroll = if (compact && !wrapDrives) Modifier.horizontalScroll(rememberScrollState()) else Modifier
            FlowRow(Modifier.fillMaxWidth().then(scroll),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when {
                    owner != null -> if (plan.token == owner) {
                        Action(stringResource(R.string.stop_scan), theme) { ScanSession.stop(context, owner) }
                    }
                    plan.pick != null -> Unit
                    else -> {
                        if (retry != null) {
                            Action(stringResource(R.string.quick_scan_continue), theme, primary = true) {
                                plan.resume()
                            }
                        } else if (plan.token == null) {
                            if (drives.size == 2) {
                                Action(stringResource(R.string.quick_scan_both), theme, primary = true,
                                    modifier = Modifier.focusRequester(primaryScanFocus)) {
                                    plan.begin(drives)
                                }
                            }
                            for (drive in drives) {
                                val name = when {
                                    drive.isPrimaryDrive -> stringResource(R.string.quick_scan_internal)
                                    drives.size == 2 -> stringResource(R.string.quick_scan_external)
                                    else -> drive.driveLabel
                                }
                                // INV-ONB-04: Show the real detected folder name so users trust the 2-tap QuickScan.
                                val target = quickScanDriveTargetLabel(drive, name)
                                val focusMod = if (drives.size == 1) {
                                    Modifier.focusRequester(primaryScanFocus)
                                } else Modifier
                                Action(stringResource(R.string.quick_scan_drive, target), theme,
                                    primary = drives.size == 1, modifier = focusMod) {
                                    plan.begin(listOf(drive))
                                }
                            }
                        }
                        if (showPostScanFreeArt) {
                            val allLabel = stringResource(R.string.browser_all_platforms)
                            // INV-ONB-05: 1-tap non-blocking background Free Box Art (Libretro) after first scan.
                            Action(stringResource(R.string.quick_scan_fetch_free_art), theme, primary = true) {
                                artOfferDismissed = true
                                scope.launch(Dispatchers.IO) {
                                    val games = try {
                                        LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null)
                                    } catch (_: RuntimeException) { emptyList() }
                                    if (games.isNotEmpty()) FreeArtBatch.start(context, games, allLabel)
                                }
                            }
                        }
                        val checkFolders = retry != null || plan.token != null || drives.isEmpty()
                        val button = if (checkFolders) R.string.browser_check_folders else R.string.quick_scan_manual
                        Action(stringResource(button), theme, action = onOpenFolders)
                        if (compact && plan.token == null) {
                            LocalOpenDeviceSetup.current?.let { openSetup ->
                                Action(stringResource(R.string.device_setup_title), theme,
                                    compact = true, action = openSetup)
                            }
                        }
                    }
                }
            }
            if (!compact && owner == null && plan.pick == null) {
                if (retry == null && drives.isNotEmpty() && plan.token == null) {
                    Copy(stringResource(R.string.quick_scan_description), theme, MetricRole.CAPTION, ColorRole.MUTED)
                }
                optional()
            }
        }
    }
}

/** Formats the 1-tap QuickScan target with the detected folder name, e.g. `"ROMs" (internal storage)` (INV-ONB-04). */
internal fun quickScanDriveTargetLabel(drive: DetectedFolderCandidate, driveDisplayName: String): String {
    val folder = drive.relativePath.trim().trim('/')
    return if (folder.isEmpty()) driveDisplayName else "\"$folder\" ($driveDisplayName)"
}

/** Pure policy for offering 1-tap background Free Box Art right after a QuickScan finishes (INV-ONB-05). */
internal fun shouldOfferQuickScanFreeArt(
    scanToken: String?,
    scanOwner: String?,
    freeArtRunning: Boolean,
    freeArtStarted: Boolean,
    dismissed: Boolean,
): Boolean = scanToken != null && scanOwner == null && !freeArtRunning && !freeArtStarted && !dismissed

/** Pure policy for pre-focusing the primary QuickScan button on fresh launch (INV-ONB-08). */
internal fun shouldAutoFocusQuickScanCta(
    drivesAvailable: Boolean,
    scanOwner: String?,
    scanToken: String?,
    retryPending: Boolean,
    pickActive: Boolean,
): Boolean = drivesAvailable && scanOwner == null && scanToken == null && !retryPending && !pickActive
