/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseSummary
import com.goldenageretro.persistence.LibraryShelf
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.goldenageretro.persistence.LibraryFolderReadiness
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryFolderSelectionResult
import com.goldenageretro.persistence.AndroidStorageFolderBrowser
import com.goldenageretro.persistence.LibraryScanController
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.ScanProgressReader
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.text.NumberFormat
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest

/**
 * The Library as two panels (concept R001, IMPLEMENTATION-BASELINE-50): your game folders, and your library's state with
 * its actions. Behaviour is unchanged from the single-page Library (baselines 33–46): the same scan session, picker,
 * recovery, Continue and Start fresh, folder changes hidden while scanning, and status copy that describes only the
 * current state (INV-167, INV-168).
 */
@Composable
internal fun LibraryScreen(theme: Theme, folders: LibraryFolderSelection?, scans: LibraryScanController?,
    openLibrary: (() -> Unit)? = null, openReview: () -> Unit) {
    var readiness by remember { mutableStateOf<LibraryFolderReadiness?>(null) }
    var result by remember { mutableStateOf<LibraryFolderSelectionResult?>(null) }
    var scanStatus by remember { mutableStateOf<LibraryScanStatus?>(null) }
    // The scan belongs to the app's scan session, so returning to this page shows one still running (baseline 38).
    val scanning by ScanSession.running.collectAsState()
    val finished by ScanSession.finished.collectAsState()
    var scanFiles by remember { mutableStateOf<Long?>(null) }
    var seenFinish by rememberSaveable { mutableLongStateOf(0L) }
    // A scan stopped before it prepared anything has nothing to continue; Continue is not offered (INV-176).
    var keptNothing by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val progressReader = remember { ScanProgressReader.open(context) }
    LaunchedEffect(finished) {
        val done = finished ?: return@LaunchedEffect
        if (done.sequence == seenFinish) return@LaunchedEffect
        seenFinish = done.sequence
        scanFiles = done.files
        // What the next scan would really carry decides what the stopped state may promise (INV-176).
        keptNothing = done.status == LibraryScanStatus.Stopped && scans?.stoppedWorkKept() == false
        scanStatus = done.status
    }
    var pendingFresh by remember { mutableStateOf<Boolean?>(null) }
    // Android 13+ asks once, when a scan first starts; a refusal never blocks scanning (baseline 38).
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        pendingFresh?.let { fresh -> ScanSession.start(context, fresh) }
        pendingFresh = null
    }
    fun startScan(fresh: Boolean) {
        // The picker's "Scanning has not started" line is over once a scan starts (Flip 2 defect D1, baseline 46).
        result = null
        val ask = android.os.Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(
            android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        if (ask) { pendingFresh = fresh; notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
        else ScanSession.start(context, fresh)
    }
    val scope = rememberCoroutineScope()
    val browser = remember { AndroidStorageFolderBrowser(context) }
    // One admission for a picked folder and a share's folder alike (IMP-31.05).
    suspend fun admitFolder(picked: android.content.Intent): Boolean = if (ScanSession.running.value) false else {
        val outcome = folders?.accept(picked) ?: LibraryFolderSelectionResult.NotRetained
        result = outcome; readiness = folders?.readiness(); scanStatus = null
        outcome is LibraryFolderSelectionResult.Ready || outcome is LibraryFolderSelectionResult.AlreadyAdded ||
            outcome is LibraryFolderSelectionResult.AlreadyIncluded
    }
    val addFolder = rememberFolderSelection(theme, browser,
        cancel = { result = LibraryFolderSelectionResult.Cancelled }) { picked -> admitFolder(picked) }
    var sharesOpen by remember { mutableStateOf(false) }
    if (sharesOpen) com.goldenageretro.launcher.smb.NetworkShareDialog(theme, browser, choose = { admitFolder(it) },
        close = { sharesOpen = false })
    LaunchedEffect(folders) { readiness = folders?.readiness() }
    // The library the last scan published, read when the page opens and after a folder change, so the page never says
    // "Ready to scan" over a library that is there (found on the Odin 2026-09-27: it looked as if every game was gone).
    var stored by remember { mutableStateOf<LibraryBrowseSummary?>(null) }
    // A tick change leaves readiness equal, yet its games leave the count at once (INV-267), so each change re-reads it.
    var folderChanges by remember { mutableStateOf(0) }
    val shelf = remember(context) { LibraryShelf.open(context) }
    LaunchedEffect(shelf, readiness, scanning, folderChanges) {
        if (!scanning) shelf.changeHints().collectLatest { stored = storedLibrary(context) }
    }
    LaunchedEffect(scans) {
        // A running scan owns the controller; recovery is read only when none is running.
        if (ScanSession.running.value) return@LaunchedEffect
        scanStatus = scans?.recover()?.takeIf { it == LibraryScanStatus.RecoveryAvailable || it == LibraryScanStatus.StoreChanged }
            // A stopped scan whose prepared work the next scan carries is shown as stopped again after a restart, with
            // Continue, as its stopped state promised (INV-176).
            ?: LibraryScanStatus.Stopped.takeIf { scans?.stoppedWorkKept() == true }
    }
    // The store's own readiness says when no folder is selected; a first pick moves straight to the folder list.
    val firstRun = readiness == LibraryFolderReadiness.NoFolders
    val canScan = ((readiness as? LibraryFolderReadiness.Ready)?.availableRoots ?: 0) > 0 ||
        ((readiness as? LibraryFolderReadiness.PartiallyUnavailable)?.availableRoots ?: 0) > 0
    // Like Remove and Choose, adding waits for the running scan: a folder added mid-scan would change the set the scan
    // froze, and the whole scan would apply nothing (IMPLEMENTATION-BASELINE-43).
    val stopped = (scanStatus == LibraryScanStatus.Stopped && !keptNothing) || scanStatus == LibraryScanStatus.RecoveryAvailable
    val storedComplete = stored?.let { it.completeScope && !it.updatePending } == true
    val openFinishedLibrary = openLibrary?.takeIf { !scanning &&
        (scanStatus is LibraryScanStatus.UpToDate || (scanStatus as? LibraryScanStatus.Published)?.completeScope == true ||
            (scanStatus == null && storedComplete && (result == null || result == LibraryFolderSelectionResult.Cancelled))) }
    val actions: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = when {
            scans == null -> null
            scanning -> ({ Action(stringResource(R.string.stop_scan), theme) { ScanSession.stop(context) } })
            scanStatus == LibraryScanStatus.WaitingForProvider || scanStatus is LibraryScanStatus.EntryUnavailable -> ({
                Action(stringResource(R.string.try_again), theme, primary = true) { startScan(false) }
            })
            // After Stop, Continue reuses what the stopped scan finished; Start fresh re-checks everything (baseline 35).
            // An unfinished scan found at launch is continued the same way as one the user stopped (Doug, 2026-09-25).
            canScan -> ({
                openFinishedLibrary?.let { open ->
                    Action(stringResource(R.string.first_run_open_library), theme, primary = true, action = open)
                }
                Action(stringResource(if (stopped) R.string.continue_scan else R.string.scan_games), theme,
                    primary = openFinishedLibrary == null) { startScan(false) }
                if (stopped || scanStatus is LibraryScanStatus.Published || scanStatus is LibraryScanStatus.UpToDate) {
                    Action(stringResource(R.string.start_fresh_scan), theme) { startScan(true) }
                }
            })
            else -> null
        }
    LibraryPageLayout(theme, firstRun, if (folders != null && !scanning) ({ addFolder() }) else null,
        addShare = if (folders != null && !scanning) ({ sharesOpen = true }) else null,
        actions = actions, folders = {
            if (firstRun) {
                Copy(stringResource(R.string.first_run_head), theme, size = MetricRole.HEAD)
                Copy(stringResource(R.string.first_run_line), theme)
            } else {
                when (readiness) {
                    null -> Copy(stringResource(R.string.folder_status_loading), theme, size = MetricRole.CAPTION, color = ColorRole.MUTED)
                    LibraryFolderReadiness.Unavailable -> Copy(stringResource(R.string.folder_status_failed), theme, size = MetricRole.CAPTION, color = ColorRole.ACCENT)
                    is LibraryFolderReadiness.PartiallyUnavailable -> Copy(stringResource(R.string.folder_status_unavailable), theme, size = MetricRole.CAPTION, color = ColorRole.ACCENT)
                    else -> {}
                }
                if (folders != null) {
                    val choices = remember(folders) { folders.choices() }
                    LibraryFoldersPanel(theme, choices, scanning, reload = result to readiness) {
                        scope.launch { readiness = folders.readiness(); folderChanges++ }
                    }
                }
            }
            result?.let { Copy(folderResultCopy(it), theme, size = MetricRole.CAPTION, color = ColorRole.ACCENT) }
        }, library = {
            LibraryState(theme, scanning, firstRun, stopped, scanStatus, scanFiles, progressReader,
                openReview, keptNothing, stored)
        })
}

/**
 * The library panel's heading and lines for the current state. A finished scan's result stays hidden while a new scan
 * runs, so an old line never sits under Stop (baseline 33).
 */
@Composable
internal fun LibraryState(theme: Theme, scanning: Boolean, firstRun: Boolean, stopped: Boolean, status: LibraryScanStatus?,
    files: Long?, progress: ScanProgressReader, openReview: () -> Unit, keptNothing: Boolean = false, stored: LibraryBrowseSummary? = null) {
    val numbers = NumberFormat.getIntegerInstance()
    when {
        scanning -> {
            Copy(stringResource(R.string.library_head_scanning), theme, size = MetricRole.HEAD)
            ScanProgressPanel(theme, progress::read)
        }
        keptNothing && status == LibraryScanStatus.Stopped -> {
            Copy(stringResource(R.string.library_head_stopped), theme, size = MetricRole.HEAD)
            Copy(stringResource(R.string.library_line_stopped_nothing), theme)
        }
        firstRun -> {
            Copy(stringResource(R.string.library_head_empty), theme, size = MetricRole.HEAD, color = ColorRole.MUTED)
            Copy(stringResource(R.string.library_line_empty), theme, color = ColorRole.MUTED)
        }
        stopped -> {
            Copy(stringResource(R.string.library_head_stopped), theme, size = MetricRole.HEAD)
            // The heading already says the scan stopped; the line says what that means, once (INV-167).
            Copy(if (status == null || status == LibraryScanStatus.Stopped) stringResource(R.string.library_line_stopped)
                else scanStatusCopy(status, files), theme)
        }
        status is LibraryScanStatus.UpToDate -> {
            Copy(stringResource(R.string.library_head_up_to_date), theme, size = MetricRole.HEAD)
            Copy(stringResource(R.string.library_line_current_count, libraryCount(stored?.visibleCount ?: status.gameCount)), theme)
            ReviewLink(theme, status.reviewCount, openReview)
        }
        status is LibraryScanStatus.Published -> {
            Copy(stringResource(R.string.library_head_updated), theme, size = MetricRole.HEAD)
            Copy(if (!status.completeScope) scanStatusCopy(status, files)
                else if (files != null) stringResource(R.string.library_line_updated_counts, libraryCount(stored?.visibleCount ?: status.gameCount), libraryCount(files, files = true),
                    numbers.format(stored?.unavailableCount ?: status.unavailableCount))
                else stringResource(R.string.library_line_updated_game_count, libraryCount(stored?.visibleCount ?: status.gameCount),
                    numbers.format(stored?.unavailableCount ?: status.unavailableCount)), theme)
            ReviewLink(theme, status.reviewCount, openReview)
        }
        // No scan yet this session: the games the last scan found, said as that, never as up to date (INV-174).
        status == null && stored != null && stored.visibleCount > 0 -> {
            Copy(pluralStringResource(R.plurals.library_head_stored, stored.visibleCount.toInt().coerceAtMost(Int.MAX_VALUE),
                numbers.format(stored.visibleCount)), theme, size = MetricRole.HEAD)
            Copy(stringResource(R.string.library_line_stored), theme)
        }
        status == null && stored?.let { it.completeScope && !it.updatePending && it.visibleCount == 0L } == true -> {
            Copy(stringResource(R.string.library), theme, size = MetricRole.HEAD)
            Copy(stringResource(R.string.browser_empty_published), theme)
        }
        else -> {
            Copy(stringResource(R.string.library_head_ready), theme, size = MetricRole.HEAD)
            Copy(if (status != null) scanStatusCopy(status, files) else stringResource(R.string.library_line_ready), theme,
                color = if (status != null) ColorRole.ACCENT else ColorRole.TEXT)
        }
    }
}

/** "N files need a system ›", opening Needs review; shown only when Needs review lists something (INV-168). */
@Composable
private fun ReviewLink(theme: Theme, count: Long, open: () -> Unit) {
    if (count <= 0) return
    var focused by remember { mutableStateOf(false) }
    val shown = count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    Box(
        Modifier.defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp)
            .border(theme.metric(MetricRole.OUTLINE).dp, if (focused) theme.ink(ColorRole.FOCUS) else theme.ink(ColorRole.SURFACE),
                RoundedCornerShape(theme.tight()))
            .onFocusChanged { focused = it.isFocused }
            .clickable(role = Role.Button, onClick = open)
            .padding(horizontal = theme.tight()),
        contentAlignment = Alignment.CenterStart,
    ) {
        Copy(pluralStringResource(R.plurals.library_need_system, shown, shown), theme, color = if (focused) ColorRole.FOCUS else ColorRole.ACCENT)
    }
}

@Composable
internal fun folderResultCopy(result: LibraryFolderSelectionResult): String = if (result is LibraryFolderSelectionResult.AlreadyIncluded) {
    result.parentName?.let { stringResource(R.string.folder_result_already_included, it) } ?: stringResource(R.string.folder_result_already_included_unknown)
} else if (result is LibraryFolderSelectionResult.AlreadyAdded) {
    result.name?.let { stringResource(R.string.folder_result_already_added, it) } ?: stringResource(R.string.folder_result_already_added_unknown)
} else stringResource(when (result) {
    is LibraryFolderSelectionResult.AlreadyIncluded, is LibraryFolderSelectionResult.AlreadyAdded -> error("Handled above")
    LibraryFolderSelectionResult.Cancelled -> R.string.folder_result_cancelled
    LibraryFolderSelectionResult.GrantRejected -> R.string.folder_result_rejected
    LibraryFolderSelectionResult.NotRetained -> R.string.folder_result_not_retained
    is LibraryFolderSelectionResult.Ready -> if (result.reconnected) R.string.folder_result_reconnected else R.string.folder_result_ready
})

@Composable
internal fun scanStatusCopy(status: LibraryScanStatus, files: Long?): String {
    if (status is LibraryScanStatus.EntryUnavailable) return stringResource(
        R.string.scan_status_entry_unavailable, status.entryLabel)
    val numbers = NumberFormat.getIntegerInstance()
    // Doug's approved closing wording names the files the scan saw; without that count the older wording is shown.
    if (status is LibraryScanStatus.Published && status.completeScope && files != null) return stringResource(
        R.string.scan_status_published_counts, libraryCount(status.gameCount), numbers.format(status.unavailableCount),
        numbers.format(status.reviewCount), libraryCount(files, files = true))
    if (status is LibraryScanStatus.UpToDate && files != null) return stringResource(R.string.scan_status_current_counts,
        libraryCount(status.gameCount), libraryCount(files, files = true))
    if (status is LibraryScanStatus.Published) return stringResource(
        if (status.completeScope) R.string.scan_status_published else R.string.scan_status_published_partial,
        status.gameCount, status.unavailableCount, status.reviewCount)
    if (status is LibraryScanStatus.UpToDate) return stringResource(R.string.scan_status_up_to_date,
        status.gameCount, status.unavailableCount, status.reviewCount)
    return stringResource(when (status) {
        LibraryScanStatus.Idle -> R.string.scan_status_idle
        LibraryScanStatus.Busy -> R.string.scan_status_busy
        LibraryScanStatus.BackgroundBusy -> R.string.scan_status_background_busy
        LibraryScanStatus.NotStarted -> R.string.scan_status_not_started
        LibraryScanStatus.Failed -> R.string.scan_status_failed
        LibraryScanStatus.NoAvailableFolders -> R.string.scan_status_no_folders
        LibraryScanStatus.WaitingForProvider -> R.string.scan_status_waiting
        LibraryScanStatus.Stopped -> R.string.scan_status_stopped
        LibraryScanStatus.AccessUnavailable -> R.string.scan_status_access_unavailable
        LibraryScanStatus.Staged -> R.string.scan_status_staged
        LibraryScanStatus.DescriptorChecksFinished -> R.string.scan_status_descriptors_checked
        LibraryScanStatus.PreparationFinished -> R.string.scan_status_prepared
        LibraryScanStatus.StagedPartial -> R.string.scan_status_staged_partial
        LibraryScanStatus.UpdatedViewPending -> R.string.scan_status_view_pending
        LibraryScanStatus.PublicationUncertain -> R.string.scan_status_publication_uncertain
        is LibraryScanStatus.Published, is LibraryScanStatus.UpToDate,
        is LibraryScanStatus.EntryUnavailable -> error("Handled above")
        LibraryScanStatus.RecoveryAvailable -> R.string.scan_status_recovery
        LibraryScanStatus.StoreChanged -> R.string.scan_status_store_changed
    })
}

/** The published library's summary, or null when there is none or it cannot be read now (the page then offers a scan). */
internal suspend fun storedLibrary(context: android.content.Context): LibraryBrowseSummary? = withContext(Dispatchers.IO) {
    try {
        val catalog = LibraryBrowseCatalog.open(context)
        try {
            // One current scope supplies both logical games and effective unavailable counts; never subtract a
            // separately read raw folder total or count the intentionally hidden copies as extra releases.
            (catalog.firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE) as? LibraryBrowseView.Page)?.summary
        } finally { catalog.close() }
    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { null }
}

/** Quantity selection is bounded only for Android's plural API; the displayed number keeps its full value. */
@Composable
private fun libraryCount(count: Long, files: Boolean = false): String = pluralStringResource(
    if (files) R.plurals.library_count_files else R.plurals.library_count_games,
    count.coerceIn(0, Int.MAX_VALUE.toLong()).toInt(), NumberFormat.getIntegerInstance().format(count))
