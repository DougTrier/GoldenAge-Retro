/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.ViewTreeObserver
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.persistence.LibraryFavoriteAction
import com.goldenageretro.persistence.LibraryFavorites
import com.goldenageretro.persistence.LibraryFavoriteJobsCursor
import com.goldenageretro.persistence.LibraryFavoriteJobsRead
import com.goldenageretro.persistence.LibraryFavoriteResult
import com.goldenageretro.persistence.LibraryFavoriteSnapshot
import com.goldenageretro.persistence.LibraryFavoriteState
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.text.NumberFormat
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

/**
 * Inspection follows bounded store reads. Only an owned explicit button can grant Favorite execution.
 * Restored records remain inspection-only; running is reported only when the actual current Job and execution UUID match.
 */
@Composable
internal fun FavoriteJobsPanel(
    theme: Theme,
    shelf: LibraryShelf,
    opening: Any,
    initialJobId: UUID? = null,
    allowed: () -> Boolean,
    onClose: () -> Unit
) {
    val parentAllowed by rememberUpdatedState(allowed)
    val favorites = remember(shelf) { shelf.bulkFavorites() }
    val hints = remember(shelf) { shelf.selections().hints() }

    var jobs by remember(opening) { mutableStateOf<List<LibraryFavoriteSnapshot>>(emptyList()) }
    var selectedId by remember(opening) { mutableStateOf(initialJobId) }
    var selected by remember(opening) { mutableStateOf<LibraryFavoriteSnapshot?>(null) }
    var confirmingSnapshot by remember(opening) { mutableStateOf<LibraryFavoriteSnapshot?>(null) }
    var pageStart by remember(opening) { mutableStateOf<LibraryFavoriteJobsCursor?>(null) }
    var next by remember(opening) { mutableStateOf<LibraryFavoriteJobsCursor?>(null) }
    var refresh by remember(opening) { mutableIntStateOf(0) }
    var readNote by remember(opening) { mutableStateOf<Int?>(null) }
    var reading by remember(opening) { mutableStateOf(true) }
    val readOwner = remember(opening) { arrayOfNulls<Any>(1) }

    val dialogPress = remember(opening) { DialogPress { opening } }

    Dialog(
        onDismissRequest = {
            val token = dialogPress.token(opening)
            if (token != null && parentAllowed()) {
                confirmingSnapshot = null
                LibraryFavoriteWork.abandon(opening)
                onClose()
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)
    ) {
        val host = LocalView.current
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        var alive by remember(opening) { mutableStateOf(true) }
        var started by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
        var windowFocused by remember(host) { mutableStateOf(host.hasWindowFocus()) }

        fun live() = alive && started && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            windowFocused && host.hasWindowFocus() && parentAllowed()

        LibraryDialogInput(dialogPress, onInputLost = {
            confirmingSnapshot = null
            LibraryFavoriteWork.abandon(opening)
        })

        DisposableEffect(opening, lifecycle, host) {
            val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
                windowFocused = hasFocus
                if (!hasFocus) {
                    confirmingSnapshot = null
                    LibraryFavoriteWork.abandon(opening)
                }
            }
            host.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)

            val observer = LifecycleEventObserver { _, event ->
                started = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                    confirmingSnapshot = null
                    LibraryFavoriteWork.abandon(opening)
                }
            }
            lifecycle.addObserver(observer)

            onDispose {
                alive = false
                confirmingSnapshot = null
                LibraryFavoriteWork.abandon(opening)
                if (host.viewTreeObserver.isAlive) {
                    host.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
                }
                lifecycle.removeObserver(observer)
            }
        }

        // Hints coalesce while one bounded read finishes; ongoing batches cannot continually cancel that read.
        LaunchedEffect(opening, started, alive, pageStart, refresh, selectedId,
            LibraryFavoriteWork.active, LibraryFavoriteWork.result) {
            if (!started || !alive) return@LaunchedEffect
            hints.conflate().catch { failure ->
                if (failure is CancellationException) throw failure
                readNote = R.string.favorite266_unavailable; reading = false
            }.collect {
                val turn = Any(); readOwner[0] = turn
                reading = true
                try {
                    val page = withContext(Dispatchers.IO) { favorites.jobs(pageStart) }
                    val retiredResult = LibraryFavoriteWork.result as? LibraryFavoriteResult.Retired
                    val retiredId = retiredResult?.jobId
                    when (page) {
                        is LibraryFavoriteJobsRead.Ready -> {
                            jobs = page.jobs
                            next = page.next
                            readNote = null
                            if (selectedId == null && page.jobs.isNotEmpty()) {
                                selectedId = page.jobs.first().jobId
                            } else if (selectedId != null && selectedId == retiredId && retiredId != null) {
                                // On exact successful Retired, re-anchor only the affected current selection
                                selectedId = page.jobs.firstOrNull()?.jobId
                                selected = null
                            }
                        }
                        LibraryFavoriteJobsRead.Changed -> {
                            // Stale jobs cursor must show page_changed and require explicit Refresh, not silently reset to page1
                            readNote = R.string.favorite266_page_changed
                            next = null
                        }
                        LibraryFavoriteJobsRead.Unknown -> {
                            readNote = R.string.favorite266_unavailable
                            next = null
                        }
                    }
                    val id = selectedId
                    if (id != null) {
                        val current = withContext(Dispatchers.IO) { favorites.inspect(id) }
                        when (current) {
                            is LibraryFavoriteResult.Recorded -> {
                                val newSnapshot = current.snapshot
                                val confirmed = confirmingSnapshot
                                if (confirmed != null && (
                                    confirmed.jobId != newSnapshot.jobId ||
                                    confirmed.snapshotId != newSnapshot.snapshotId ||
                                    confirmed.revision != newSnapshot.revision ||
                                    confirmed.state != newSnapshot.state ||
                                    confirmed.generation != newSnapshot.generation ||
                                    confirmed.epoch != newSnapshot.epoch ||
                                    newSnapshot.executionId != null
                                )) {
                                    confirmingSnapshot = null
                                }
                                selected = newSnapshot
                            }
                            else -> {
                                confirmingSnapshot = null
                                selected = null
                                readNote = R.string.favorite266_unavailable
                            }
                        }
                    } else {
                        confirmingSnapshot = null
                        selected = null
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    readNote = R.string.favorite266_unavailable
                } finally {
                    if (readOwner[0] === turn) reading = false
                }
            }
        }

        FavoriteJobsDialogBody(
            theme = theme, opening = opening, favorites = favorites, jobs = jobs, selectedId = selectedId,
            selected = selected, confirmingSnapshot = confirmingSnapshot, reading = reading, readNote = readNote,
            next = next, live = ::live,
            onSelectJob = { job ->
                if (selectedId != job.jobId) {
                    confirmingSnapshot = null; selectedId = job.jobId; selected = null
                }
            },
            onRefresh = { confirmingSnapshot = null; pageStart = null; refresh++ },
            onNext = { cursor -> if (next === cursor) { confirmingSnapshot = null; pageStart = cursor } },
            onStartConfirm = { snap -> confirmingSnapshot = snap },
            onCancelConfirm = { confirmingSnapshot = null },
            onClose = { confirmingSnapshot = null; LibraryFavoriteWork.abandon(opening); onClose() },
        )
    }
}

@Composable
private fun FavoriteJobsDialogBody(
    theme: Theme,
    opening: Any,
    favorites: LibraryFavorites,
    jobs: List<LibraryFavoriteSnapshot>,
    selectedId: UUID?,
    selected: LibraryFavoriteSnapshot?,
    confirmingSnapshot: LibraryFavoriteSnapshot?,
    reading: Boolean,
    readNote: Int?,
    next: LibraryFavoriteJobsCursor?,
    live: () -> Boolean,
    onSelectJob: (LibraryFavoriteSnapshot) -> Unit,
    onRefresh: () -> Unit,
    onNext: (LibraryFavoriteJobsCursor) -> Unit,
    onStartConfirm: (LibraryFavoriteSnapshot) -> Unit,
    onCancelConfirm: () -> Unit,
    onClose: () -> Unit,
) {
    val numbers = remember { NumberFormat.getIntegerInstance() }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = theme.metric(MetricRole.PADDING).dp)) {
        val pinTitle = maxHeight >= PINNED_TITLE_ROOM * LocalDensity.current.fontScale
        val heading: @Composable () -> Unit = {
            Copy(stringResource(R.string.favorite266_jobs), theme, color = ColorRole.ACCENT, weight = 700)
        }
        Column(
            Modifier.fillMaxWidth().heightIn(max = maxHeight)
                .themedSurface(theme).padding(theme.metric(MetricRole.GAP).dp),
            verticalArrangement = Arrangement.spacedBy(theme.tight()),
        ) {
            if (pinTitle) heading()
            LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                if (!pinTitle) item { heading() }
                item {
                    Copy(stringResource(R.string.favorite266_inspection), theme, MetricRole.CAPTION, ColorRole.MUTED)
                    if (reading) Copy(stringResource(R.string.favorite266_loading), theme, MetricRole.CAPTION)
                    readNote?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.MUTED) }
                    if (jobs.isEmpty() && !reading && readNote == null) {
                        Copy(stringResource(R.string.favorite266_empty), theme)
                    }
                }
                items(jobs, key = { it.jobId }) { job ->
                    OwnedRow(
                        theme, job,
                        onPress = { at -> if (at === job && live() && jobs.any { it == job }) onSelectJob(job) },
                        primary = job.jobId == selectedId,
                    ) {
                        Copy(stringResource(R.string.favorite266_job, job.jobId.toString()), theme, maxLines = 2)
                        Copy(
                            stringResource(
                                R.string.favorite266_processed,
                                numbers.format(job.counts.processed), numbers.format(job.expectedCount),
                            ),
                            theme, MetricRole.CAPTION, ColorRole.MUTED,
                        )
                    }
                }
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OwnedAction(
                            stringResource(R.string.favorite266_refresh), theme, opening, compact = true,
                        ) { at ->
                            if (at === opening && live()) onRefresh()
                        }
                        next?.let { cursor ->
                            OwnedAction(
                                stringResource(R.string.favorite266_next), theme, cursor, compact = true,
                            ) { at ->
                                if (at === cursor && live()) onNext(cursor)
                            }
                        }
                    }
                }
                selected?.let { snapshot ->
                    item {
                        FavoriteJobDetails(
                            theme = theme, snapshot = snapshot, opening = opening, live = live, numbers = numbers,
                            favorites = favorites, confirmedSnapshot = confirmingSnapshot,
                            onStartConfirm = onStartConfirm, onCancelConfirm = onCancelConfirm,
                        )
                    }
                }
                item {
                    if (LibraryFavoriteWork.pending) {
                        Copy(stringResource(R.string.favorite266_uncertain), theme, MetricRole.CAPTION, ColorRole.MUTED)
                        OwnedAction(
                            stringResource(R.string.favorite266_resolve), theme, opening, compact = true,
                        ) { at ->
                            if (at === opening && live()) LibraryFavoriteWork.resolve(favorites, opening, live)
                        }
                    }
                    val result = LibraryFavoriteWork.result
                    val showResult = result != null && (LibraryFavoriteWork.resultJobId == selectedId ||
                        (result is LibraryFavoriteResult.Retired && jobs.none { it.jobId == result.jobId }))
                    if (showResult) {
                        favoriteResultText(result)?.let {
                            Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.MUTED)
                        }
                    }
                }
            }
            OwnedAction(stringResource(R.string.favorite266_close), theme, opening, compact = true) { at ->
                if (at === opening && live()) onClose()
            }
        }
    }
}

private data class FavoriteControlOwner(val snapshot: LibraryFavoriteSnapshot, val opening: Any)

@Composable
private fun FavoriteJobDetails(
    theme: Theme,
    snapshot: LibraryFavoriteSnapshot,
    opening: Any,
    live: () -> Boolean,
    numbers: NumberFormat,
    favorites: LibraryFavorites,
    confirmedSnapshot: LibraryFavoriteSnapshot?,
    onStartConfirm: (LibraryFavoriteSnapshot) -> Unit,
    onCancelConfirm: () -> Unit
) {
    val current by rememberUpdatedState(snapshot)
    val running = LibraryFavoriteWork.isRunning(snapshot)
    val status = if (running) R.string.favorite266_running else when (snapshot.state) {
        LibraryFavoriteState.Paused -> R.string.favorite266_paused
        LibraryFavoriteState.Cancelled -> R.string.favorite266_cancelled
        LibraryFavoriteState.Complete -> R.string.favorite266_complete
        LibraryFavoriteState.UndoPaused -> R.string.favorite266_undo_paused
        LibraryFavoriteState.Undone -> R.string.favorite266_undone
        LibraryFavoriteState.UndoConflict -> R.string.favorite266_undo_conflict
    }
    Copy(stringResource(R.string.favorite266_job, snapshot.jobId.toString()), theme, color = ColorRole.ACCENT, maxLines = 2)
    Copy(stringResource(status), theme)
    val c = snapshot.counts
    Copy(
        stringResource(
            R.string.favorite266_counts,
            numbers.format(c.processed),
            numbers.format(snapshot.expectedCount),
            numbers.format(c.added),
            numbers.format(c.alreadyFavorite),
            numbers.format(c.missing),
            numbers.format(c.conflict),
            numbers.format(snapshot.expectedCount - c.processed)
        ),
        theme,
        MetricRole.CAPTION
    )
    Copy(
        stringResource(
            R.string.favorite266_undo_counts,
            numbers.format(c.undoProcessed),
            numbers.format(c.undone),
            numbers.format(c.undoMissing),
            numbers.format(c.undoConflict)
        ),
        theme,
        MetricRole.CAPTION
    )
    if (snapshot.state != LibraryFavoriteState.Undone && !snapshot.undoAvailable) {
        Copy(stringResource(R.string.favorite266_undo_unavailable), theme, MetricRole.CAPTION, ColorRole.MUTED)
    }

    // Permanently expire inline confirmation when a different snapshot/revision/state arrives
    LaunchedEffect(
        snapshot.jobId,
        snapshot.snapshotId,
        snapshot.revision,
        snapshot.state,
        snapshot.generation,
        snapshot.epoch,
        snapshot.executionId
    ) {
        if (confirmedSnapshot != null && (
            confirmedSnapshot != snapshot ||
            snapshot.executionId != null ||
            snapshot.state !in listOf(LibraryFavoriteState.Complete, LibraryFavoriteState.Cancelled, LibraryFavoriteState.Undone)
        )) {
            onCancelConfirm()
        }
    }

    // Progress changes the displayed counts, but never retires a Cancel/Undo press on that same actual run.
    val control = remember(
        opening,
        snapshot.jobId,
        snapshot.captureId,
        snapshot.snapshotId,
        snapshot.generation,
        snapshot.epoch,
        snapshot.originalGeneration,
        snapshot.state,
        snapshot.executionId,
        snapshot.undoOperationId,
        snapshot.undoOwnerId,
        if (running) null else snapshot.revision
    ) { FavoriteControlOwner(snapshot, opening) }

    fun stopOriginal(at: Any, action: LibraryFavoriteAction) {
        val now = current
        if (at !== control || !live() || now.jobId != control.snapshot.jobId || now.executionId != control.snapshot.executionId ||
            now.generation != control.snapshot.generation || now.epoch != control.snapshot.epoch || now.state != control.snapshot.state) return
        LibraryFavoriteWork.control(favorites, control.snapshot, action, opening, live)
    }

    val eligibleForRetire = !running && snapshot.executionId == null && snapshot.state in listOf(
        LibraryFavoriteState.Complete,
        LibraryFavoriteState.Cancelled,
        LibraryFavoriteState.Undone
    )
    val isConfirming = confirmedSnapshot != null && confirmedSnapshot == snapshot && eligibleForRetire
    val keepHistory = remember(control) { FocusRequester() }
    LaunchedEffect(isConfirming, confirmedSnapshot) {
        if (isConfirming) repeat(10) {
            withFrameNanos { }
            if (!live() || current != confirmedSnapshot) return@LaunchedEffect
            if (keepHistory.requestFocus()) return@LaunchedEffect
        }
    }

    fun retireJob(at: Any) {
        val now = current
        val confirmed = confirmedSnapshot
        if (confirmed == null || at !== control || !live()) return
        // Confirm dispatch must compare the full exact current snapshot/revision with the confirmed snapshot
        if (now != confirmed ||
            now.jobId != control.snapshot.jobId ||
            now.revision != control.snapshot.revision ||
            now.executionId != null ||
            confirmed.executionId != null ||
            now.state !in listOf(LibraryFavoriteState.Complete, LibraryFavoriteState.Cancelled, LibraryFavoriteState.Undone)) {
            onCancelConfirm()
            return
        }
        onCancelConfirm()
        LibraryFavoriteWork.control(favorites, confirmed, LibraryFavoriteAction.Retire, opening, live)
    }

    if (isConfirming) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Copy(
                stringResource(R.string.favorite274_confirm_prompt),
                theme,
                MetricRole.CAPTION,
                ColorRole.ACCENT
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // Keep history must be the safe default focus
                OwnedAction(stringResource(R.string.favorite274_cancel_confirm), theme, control,
                    modifier = Modifier.focusRequester(keepHistory), compact = true) { at ->
                    if (at === control && live()) {
                        onCancelConfirm()
                    }
                }
                OwnedAction(stringResource(R.string.favorite274_confirm_forget), theme, control, compact = true) { at ->
                    retireJob(at)
                }
            }
        }
    } else {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!running && snapshot.undoAvailable && snapshot.state in listOf(LibraryFavoriteState.Paused, LibraryFavoriteState.Cancelled)) {
                OwnedAction(stringResource(R.string.favorite266_resume), theme, snapshot, compact = true) { at ->
                    if (at === snapshot && current === snapshot && live()) {
                        LibraryFavoriteWork.control(favorites, snapshot, LibraryFavoriteAction.Resume, opening, live)
                    }
                }
            }
            if (running || snapshot.state in listOf(LibraryFavoriteState.Paused, LibraryFavoriteState.Cancelled, LibraryFavoriteState.UndoPaused)) {
                OwnedAction(stringResource(R.string.favorite266_cancel), theme, control, compact = true) { at ->
                    stopOriginal(at, LibraryFavoriteAction.Cancel)
                }
            }
            if (snapshot.undoAvailable && snapshot.state in listOf(LibraryFavoriteState.Paused, LibraryFavoriteState.Cancelled, LibraryFavoriteState.Complete)) {
                OwnedAction(stringResource(R.string.favorite266_undo), theme, control, compact = true) { at ->
                    stopOriginal(at, LibraryFavoriteAction.Undo)
                }
            }
            if (!running && snapshot.undoAvailable && snapshot.state == LibraryFavoriteState.UndoPaused) {
                OwnedAction(stringResource(R.string.favorite266_resume_undo), theme, snapshot, compact = true) { at ->
                    if (at === snapshot && current === snapshot && live()) {
                        LibraryFavoriteWork.control(favorites, snapshot, LibraryFavoriteAction.ResumeUndo, opening, live)
                    }
                }
            }
            if (eligibleForRetire) {
                OwnedAction(stringResource(R.string.favorite274_forget_history), theme, control, compact = true) { at ->
                    if (at === control && current === snapshot && live()) {
                        onStartConfirm(snapshot)
                    }
                }
            }
        }
    }
}

private fun favoriteResultText(result: LibraryFavoriteResult): Int? = when (result) {
    is LibraryFavoriteResult.Recorded -> if (result.superseded) R.string.favorite266_changed else null
    is LibraryFavoriteResult.Unknown -> R.string.favorite266_uncertain
    LibraryFavoriteResult.NotRecorded -> R.string.favorite266_no_receipt
    LibraryFavoriteResult.Changed -> R.string.favorite266_changed
    LibraryFavoriteResult.Capacity -> R.string.favorite266_capacity
    LibraryFavoriteResult.UndoUnavailable -> R.string.favorite266_undo_unavailable
    LibraryFavoriteResult.Busy -> R.string.favorite266_busy
    LibraryFavoriteResult.InvalidCommand, LibraryFavoriteResult.OperationIdReused -> R.string.favorite266_refused
    is LibraryFavoriteResult.Retired -> R.string.favorite274_retired
    LibraryFavoriteResult.RecoveryProtected -> R.string.favorite274_recovery_protected
}
