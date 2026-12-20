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
import com.goldenageretro.persistence.combinedRepairPending
import com.goldenageretro.launcher.apps.AndroidGameList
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
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.text.NumberFormat
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest

/** The optional notification dialog must never discard, duplicate or change a scan request. */
@Composable
internal fun rememberScanStart(shouldAsk: (String) -> Boolean, start: (Boolean) -> Unit): (Boolean) -> Unit {
    var pendingFresh by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var asked by rememberSaveable { mutableStateOf(false) }
    fun finishRequest() {
        val requested = pendingFresh
        pendingFresh = null
        requested?.let(start)
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        finishRequest()
    }
    return { fresh ->
        if (pendingFresh == null) {
            if (android.os.Build.VERSION.SDK_INT >= 33 && !asked &&
                shouldAsk(android.Manifest.permission.POST_NOTIFICATIONS)) {
                asked = true
                pendingFresh = fresh
                try {
                    notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                } catch (_: android.content.ActivityNotFoundException) {
                    finishRequest()
                } catch (_: SecurityException) {
                    finishRequest()
                }
            } else start(fresh)
        }
    }
}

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
    // Readiness may stay equal after a folder pick or a tick change (INV-267).
    var folderChanges by remember { mutableStateOf(0) }
    // Consume one snapshot in composition. Copying the finish in a later effect exposed the previous
    // heading and its actions between the last scanning frame and the actual result.
    val panel by ScanSession.folders.collectAsState()
    val owner = panel.owner
    val scanning = owner != null
    var dismissedToken by rememberSaveable { mutableStateOf<String?>(null) }
    val scanResult = panel.visibleResult(dismissedToken)
    var recovery by remember(scans, panel) { mutableStateOf<LibraryScanStatus?>(null) }
    val sessionStatus = scanResult?.status ?: recovery
    val keptNothing = scanResult?.stoppedWorkKept == false
    val context = LocalContext.current
    val progressReader = remember { ScanProgressReader.open(context) }
    val activity = androidx.activity.compose.LocalActivity.current
    val requestScan = rememberScanStart(shouldAsk = { permission ->
        // Respect a prior refusal even after leaving the page or restarting the app.
        context.checkSelfPermission(permission) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            activity?.shouldShowRequestPermissionRationale(permission) == false
    }) { fresh -> ScanSession.start(context, fresh) }
    fun startScan(fresh: Boolean) {
        // The picker's "Scanning has not started" line is over once a scan starts (Flip 2 defect D1, baseline 46).
        result = null
        requestScan(fresh)
    }
    val scope = rememberCoroutineScope()
    val browser = remember { AndroidStorageFolderBrowser(context) }
    // One admission for a picked folder and a share's folder alike (IMP-31.05).
    suspend fun admitFolder(picked: android.content.Intent): Boolean = if (ScanSession.running.value) false else {
        val previousToken = ScanSession.folders.value.result?.token
        val outcome = folders?.accept(picked) ?: LibraryFolderSelectionResult.NotRetained
        result = outcome
        readiness = folders?.readiness()
        dismissedToken = previousToken
        recovery = null
        folderChanges++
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
    val publications by AndroidGameList.unifiedPublished.collectAsState()
    var savedView by remember(panel, publications) { mutableStateOf<StoredLibrary?>(null) }
    val shelf = remember(context) { LibraryShelf.open(context) }
    LaunchedEffect(shelf, readiness, panel, folderChanges, publications) {
        if (!scanning) shelf.changeHints().collectLatest { savedView = storedLibrary(context) }
    }
    LaunchedEffect(scans, panel) {
        // A running scan owns the controller; recovery is read only when none is running.
        val before = ScanSession.finished.value?.sequence
        val beforeFolders = folderChanges
        if (scanning || ScanSession.running.value || sessionStatus != null) return@LaunchedEffect
        val recovered = scans?.recover()?.takeIf {
            it == LibraryScanStatus.RecoveryAvailable || it == LibraryScanStatus.StoreChanged
        }
            // A stopped scan whose prepared work the next scan carries is shown as stopped again after a restart, with
            // Continue, as its stopped state promised (INV-176).
            ?: LibraryScanStatus.Stopped.takeIf { scans?.stoppedWorkKept() == true }
        if (!ScanSession.running.value && before == ScanSession.finished.value?.sequence &&
            beforeFolders == folderChanges) {
            recovery = recovered
        }
    }
    // The store's own readiness says when no folder is selected; a first pick moves straight to the folder list.
    val firstRun = readiness == LibraryFolderReadiness.NoFolders
    val canScan = ((readiness as? LibraryFolderReadiness.Ready)?.availableRoots ?: 0) > 0 ||
        ((readiness as? LibraryFolderReadiness.PartiallyUnavailable)?.availableRoots ?: 0) > 0
    val stored = savedView?.summary
    val scanStatus = sessionStatus ?: LibraryScanStatus.UpdatedViewPending.takeIf {
        !scanning && scans != null && canScan && savedView?.needsRepair == true
    }
    // Like Remove and Choose, adding waits for the running scan: a folder added mid-scan would change the set the scan
    // froze, and the whole scan would apply nothing (IMPLEMENTATION-BASELINE-43).
    val stopped = canContinueScan(scanResult, recovery)
    val openFinishedLibrary = openLibrary?.takeIf {
        !scanning && canOpenScannedLibrary(scanStatus, stored, savedView?.needsRepair, result)
    }
    // INV-ONB-04: Automatically drop into the Library right after the first scan publishes games.
    var sawFirstRunScan by rememberSaveable { mutableStateOf(false) }
    var autoOpenedFirstScan by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(firstRun, scanning, stored?.visibleCount) {
        if (firstRun || (scanning && (stored == null || stored.visibleCount == 0L))) sawFirstRunScan = true
    }
    LaunchedEffect(sawFirstRunScan, autoOpenedFirstScan, scanning, scanStatus, openFinishedLibrary != null) {
        if (shouldAutoOpenFirstScanLibrary(
                sawFirstRunScan = sawFirstRunScan,
                alreadyAutoOpened = autoOpenedFirstScan,
                scanning = scanning,
                scanStatus = scanStatus,
                canOpen = openFinishedLibrary != null,
            )
        ) {
            autoOpenedFirstScan = true
            openFinishedLibrary?.invoke()
        }
    }
    val actions: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = when {
            scans == null -> null
            owner != null -> ({
                Action(stringResource(R.string.stop_scan), theme) { ScanSession.stop(context, owner) }
            })
            scanStatus == LibraryScanStatus.WaitingForProvider || scanStatus is LibraryScanStatus.EntryUnavailable -> ({
                Action(stringResource(R.string.try_again), theme, primary = true) { startScan(false) }
            })
            // After Stop, Continue reuses what the stopped scan finished; Start fresh re-checks everything (baseline 35).
            // An unfinished scan found at launch is continued the same way as one the user stopped (Doug, 2026-09-25).
            canScan -> ({
                val showFresh = stopped || scanStatus is LibraryScanStatus.Published ||
                    scanStatus is LibraryScanStatus.UpToDate
                // Compact labels give three actions more room. Action retains the full touch target.
                val compact = showFresh && openFinishedLibrary != null
                openFinishedLibrary?.let { open ->
                    Action(stringResource(R.string.first_run_open_library), theme, primary = true,
                        compact = compact, action = open)
                }
                Action(stringResource(if (stopped) R.string.continue_scan else R.string.scan_games), theme,
                    primary = openFinishedLibrary == null, compact = compact) { startScan(false) }
                if (showFresh) {
                    Action(stringResource(R.string.start_fresh_scan), theme, compact = compact) { startScan(true) }
                }
            })
            else -> null
        }
    LibraryPageLayout(theme, firstRun, if (folders != null && !scanning) ({ addFolder() }) else null,
        addShare = if (folders != null && !scanning) ({ sharesOpen = true }) else null,
        actions = actions, folders = {
            if (firstRun) {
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
            LibraryState(theme, scanning, firstRun, stopped, scanStatus, scanResult?.files, progressReader,
                openReview, keptNothing, stored, scanResult?.platformId)
        })
}

/** Recovery reports Stopped only after a positive carry check. A live stop can also be unknown. */
internal fun canContinueScan(result: ScanSession.Finished?, recovery: LibraryScanStatus?): Boolean =
    when (result?.status ?: recovery) {
        LibraryScanStatus.Stopped -> result == null || result.stoppedWorkKept == true
        LibraryScanStatus.RecoveryAvailable -> true
        else -> false
    }

/** A partial publication is still a confirmed view. A restored view must also pass its repair check. */
internal fun canOpenScannedLibrary(
    status: LibraryScanStatus?,
    stored: LibraryBrowseSummary?,
    needsRepair: Boolean?,
    result: LibraryFolderSelectionResult?,
): Boolean = when (status) {
    is LibraryScanStatus.Published, is LibraryScanStatus.UpToDate -> true
    null -> needsRepair == false && stored?.updatePending == false &&
        (result == null || result == LibraryFolderSelectionResult.Cancelled)
    else -> false
}

/** INV-ONB-04: First-run scan transitions straight to Library once published, removing an extra dead-stop tap. */
internal fun shouldAutoOpenFirstScanLibrary(
    sawFirstRunScan: Boolean,
    alreadyAutoOpened: Boolean,
    scanning: Boolean,
    scanStatus: LibraryScanStatus?,
    canOpen: Boolean,
): Boolean = sawFirstRunScan && !alreadyAutoOpened && !scanning && canOpen &&
    scanStatus is LibraryScanStatus.Published

/**
 * The library panel's heading and lines for the current state. A finished scan's result stays hidden while a new scan
 * runs, so an old line never sits under Stop (baseline 33).
 */
@Composable
internal fun LibraryState(theme: Theme, scanning: Boolean, firstRun: Boolean, stopped: Boolean,
    status: LibraryScanStatus?, files: Long?, progress: ScanProgressReader, openReview: () -> Unit,
    keptNothing: Boolean = false,
    stored: LibraryBrowseSummary? = null, platformId: String? = null) {
    val numbers = NumberFormat.getIntegerInstance()
    when {
        scanning -> {
            Copy(stringResource(R.string.library_head_scanning), theme, size = MetricRole.HEAD)
            ScanProgressPanel(theme, progress::read)
        }
        !stopped && status == LibraryScanStatus.Stopped -> {
            Copy(stringResource(R.string.library_head_stopped), theme, size = MetricRole.HEAD)
            Copy(stringResource(if (keptNothing) R.string.library_line_stopped_nothing
                else R.string.library_line_stopped_unverified), theme)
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
            val games = libraryCount(stored?.visibleCount ?: status.gameCount)
            if (platformId != null) {
                PlatformScanHeading(theme,
                    stringResource(R.string.library_head_platform_unchanged, SearchLibrary.systemName(platformId)))
                Copy(stringResource(R.string.library_line_all_games, games,
                    numbers.format(stored?.unavailableCount ?: status.unavailableCount)), theme)
            } else {
                Copy(stringResource(R.string.library_head_up_to_date), theme, size = MetricRole.HEAD)
                Copy(stringResource(R.string.library_line_current_count, games), theme)
            }
            ReviewLink(theme, status.reviewCount, openReview)
        }
        status is LibraryScanStatus.Published -> {
            val summary = stored?.takeIf { status.completeScope }
            val games = libraryCount(summary?.visibleCount ?: status.gameCount)
            val unavailable = numbers.format(summary?.unavailableCount ?: status.unavailableCount)
            val heading = when {
                platformId != null -> stringResource(
                    if (status.completeScope) R.string.library_head_platform_updated
                    else R.string.library_head_platform_partial, SearchLibrary.systemName(platformId))
                !status.completeScope -> stringResource(R.string.library_head_partial)
                else -> stringResource(R.string.library_head_updated)
            }
            if (platformId != null) PlatformScanHeading(theme, heading)
            else Copy(heading, theme, size = MetricRole.HEAD)
            // A targeted scan still returns library-wide totals. Never pair them with a platform file count.
            val line = when {
                platformId != null -> stringResource(R.string.library_line_all_games, games, unavailable)
                status.completeScope && files != null -> stringResource(R.string.library_line_updated_counts,
                    games, libraryCount(files, files = true), unavailable)
                else -> stringResource(R.string.library_line_updated_game_count, games, unavailable)
            }
            Copy(line, theme)
            ReviewLink(theme, status.reviewCount, openReview)
        }
        // No scan yet this session: the games the last scan found, said as that, never as up to date (INV-174).
        status == null && stored != null && (stored.visibleCount > 0 || !stored.completeScope) -> {
            val quantity = stored.visibleCount.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
            Copy(pluralStringResource(R.plurals.library_head_stored, quantity,
                numbers.format(stored.visibleCount)), theme, size = MetricRole.HEAD)
            val line = when {
                !stored.completeScope -> stringResource(R.string.library_line_stored_partial,
                    numbers.format(stored.unavailableCount))
                stored.unavailableCount > 0 -> stringResource(R.string.library_line_stored_unavailable,
                    numbers.format(stored.unavailableCount))
                else -> stringResource(R.string.library_line_stored)
            }
            Copy(line, theme)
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

/** Leave room for the review link and all three scan actions. Longer names can still wrap at large text sizes. */
@Composable
private fun PlatformScanHeading(theme: Theme, heading: String) {
    Copy(heading, theme, size = MetricRole.BODY, weight = 700)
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
    LibraryFolderSelectionResult.EmulatorData -> R.string.folder_result_emulator_data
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
        LibraryScanStatus.FolderScopeChanged -> R.string.scan_status_folder_scope_changed
    })
}

/** The published library's summary, or null when there is none or it cannot be read now (the page then offers a scan). */
private data class StoredLibrary(val summary: LibraryBrowseSummary, val needsRepair: Boolean?)

private suspend fun storedLibrary(context: android.content.Context): StoredLibrary? = withContext(Dispatchers.IO) {
    try {
        val catalog = LibraryBrowseCatalog.open(context)
        val summary = try {
            // One current scope supplies both logical games and effective unavailable counts; never subtract a
            // separately read raw folder total or count the intentionally hidden copies as extra releases.
            (catalog.firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE) as? LibraryBrowseView.Page)?.summary
        } finally { catalog.close() } ?: return@withContext null
        val pending = try {
            summary.combinedRepairPending(context)
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { null }
        StoredLibrary(summary, pending)
    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { null }
}

/** Quantity selection is bounded only for Android's plural API; the displayed number keeps its full value. */
@Composable
private fun libraryCount(count: Long, files: Boolean = false): String = pluralStringResource(
    if (files) R.plurals.library_count_files else R.plurals.library_count_games,
    count.coerceIn(0, Int.MAX_VALUE.toLong()).toInt(), NumberFormat.getIntegerInstance().format(count))
