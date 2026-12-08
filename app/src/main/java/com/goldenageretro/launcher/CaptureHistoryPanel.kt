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
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.persistence.LibraryBulkCapture
import com.goldenageretro.persistence.LibraryCaptureFailure
import com.goldenageretro.persistence.LibraryCaptureHistoryAuthority
import com.goldenageretro.persistence.LibraryCaptureHistoryCursor
import com.goldenageretro.persistence.LibraryCaptureHistoryRead
import com.goldenageretro.persistence.LibraryCaptureRetireResult
import com.goldenageretro.persistence.LibraryCaptureState
import com.goldenageretro.persistence.LibraryCapturedSnapshot
import com.goldenageretro.persistence.LibraryGameQuery
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.Theme as CompiledTheme
import com.goldenageretro.persistence.LibrarySelectionContext
import com.goldenageretro.theme.MetricRole
import java.nio.charset.StandardCharsets.UTF_8
import java.text.NumberFormat
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

internal data class CaptureConfirmation(
    val snapshot: LibraryCapturedSnapshot,
    val authority: LibraryCaptureHistoryAuthority
)

/**
 * Historical selection captures for the current deterministic query context.
 * Inspection only; restored captures never auto-execute or alter Favorites or selection drafts.
 */
@Composable
internal fun CaptureHistoryPanel(
    theme: CompiledTheme,
    shelf: LibraryShelf,
    query: LibraryGameQuery,
    inputOwner: Any,
    allowed: () -> Boolean,
    onClose: () -> Unit
) {
    val context = remember(query) { query.context(UUID.nameUUIDFromBytes(query.specification.toByteArray(UTF_8))) }
    CaptureHistoryScopePanel(theme, shelf, context, inputOwner, allowed, onClose)
}

/** The same guarded renderer for an explicitly chosen stored context; inspection restores no work. */
@Composable
internal fun CaptureHistoryScopePanel(theme: CompiledTheme, shelf: LibraryShelf, context: LibrarySelectionContext,
    inputOwner: Any, allowed: () -> Boolean, onClose: () -> Unit) {
    val parentAllowed by rememberUpdatedState(allowed)
    val bulkCapture = remember(shelf) { shelf.bulkCapture() }
    val hints = remember(shelf) { shelf.selections().hints() }

    var captures by remember(inputOwner) { mutableStateOf<List<LibraryCapturedSnapshot>>(emptyList()) }
    var authority by remember(inputOwner) { mutableStateOf<LibraryCaptureHistoryAuthority?>(null) }
    var selectedId by remember(inputOwner) { mutableStateOf<UUID?>(null) }
    var selected by remember(inputOwner) { mutableStateOf<LibraryCapturedSnapshot?>(null) }
    var confirming by remember(inputOwner) { mutableStateOf<CaptureConfirmation?>(null) }

    var cursor by remember(inputOwner) { mutableStateOf<LibraryCaptureHistoryCursor?>(null) }
    var nextCursor by remember(inputOwner) { mutableStateOf<LibraryCaptureHistoryCursor?>(null) }
    var cursorHistory by remember(inputOwner) { mutableStateOf<List<LibraryCaptureHistoryCursor?>>(emptyList()) }
    var refresh by remember(inputOwner) { mutableIntStateOf(0) }
    var readNote by remember(inputOwner) { mutableStateOf<Int?>(null) }
    var reading by remember(inputOwner) { mutableStateOf(true) }
    val readOwner = remember(inputOwner) { arrayOfNulls<Any>(1) }

    val dialogPress = remember(inputOwner) { DialogPress { inputOwner } }

    Dialog(
        onDismissRequest = {
            val token = dialogPress.token(inputOwner)
            if (token != null && parentAllowed()) {
                confirming = null
                LibraryCaptureHistoryWork.abandon(inputOwner)
                onClose()
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)
    ) {
        val host = LocalView.current
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        var alive by remember(inputOwner) { mutableStateOf(true) }
        var started by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
        var windowFocused by remember(host) { mutableStateOf(host.hasWindowFocus()) }
        val isAllowed = parentAllowed()

        fun live() = alive && started && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            windowFocused && host.hasWindowFocus() && parentAllowed()

        LaunchedEffect(isAllowed) {
            if (!isAllowed) {
                confirming = null
                LibraryCaptureHistoryWork.abandon(inputOwner)
            }
        }

        LibraryDialogInput(dialogPress, onInputLost = {
            confirming = null
            LibraryCaptureHistoryWork.abandon(inputOwner)
        })

        DisposableEffect(inputOwner, lifecycle, host) {
            val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
                windowFocused = hasFocus
                if (!hasFocus) {
                    confirming = null
                    LibraryCaptureHistoryWork.abandon(inputOwner)
                }
            }
            host.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)

            val observer = LifecycleEventObserver { _, event ->
                started = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                    confirming = null
                    LibraryCaptureHistoryWork.abandon(inputOwner)
                }
            }
            lifecycle.addObserver(observer)

            onDispose {
                alive = false
                confirming = null
                LibraryCaptureHistoryWork.abandon(inputOwner)
                if (host.viewTreeObserver.isAlive) {
                    host.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
                }
                lifecycle.removeObserver(observer)
            }
        }

        LaunchedEffect(inputOwner, started, alive, cursor, refresh, selectedId,
            LibraryCaptureHistoryWork.busy, LibraryCaptureHistoryWork.result) {
            if (!started || !alive) return@LaunchedEffect
            hints.conflate().catch { failure ->
                if (failure is CancellationException) throw failure
                authority = null
                confirming = null
                readNote = R.string.capture276_unavailable
                reading = false
            }.collect {
                val turn = Any(); readOwner[0] = turn
                reading = true
                confirming = null
                try {
                    val page = withContext(Dispatchers.IO) { bulkCapture.history(context, cursor) }
                    val retiredResult = LibraryCaptureHistoryWork.result as? LibraryCaptureRetireResult.Retired
                    val retiredId = retiredResult?.captureId
                    when (page) {
                        is LibraryCaptureHistoryRead.Ready -> {
                            authority = page.authority
                            captures = page.captures
                            nextCursor = page.next
                            readNote = null
                            if (selectedId == null && page.captures.isNotEmpty()) {
                                selectedId = page.captures.first().operationId
                            } else if (selectedId != null && selectedId == retiredId && retiredId != null) {
                                // On exact successful Retired, re-anchor only the affected current selection
                                selectedId = page.captures.firstOrNull()?.operationId
                                selected = null
                            }
                        }
                        LibraryCaptureHistoryRead.Changed -> {
                            // Stale cursor explicit Changed
                            authority = null
                            confirming = null
                            readNote = R.string.capture276_page_changed
                            nextCursor = null
                        }
                        LibraryCaptureHistoryRead.Unknown -> {
                            authority = null
                            confirming = null
                            readNote = R.string.capture276_unavailable
                            nextCursor = null
                        }
                    }
                    val id = selectedId
                    if (id != null) {
                        val current = captures.firstOrNull { it.operationId == id }
                        if (current != null) {
                            val conf = confirming
                            if (conf != null && (conf.snapshot != current || conf.authority != authority)) {
                                confirming = null
                            }
                            selected = current
                        } else {
                            confirming = null
                            selected = null
                            readNote = R.string.capture276_unavailable
                        }
                    } else {
                        confirming = null
                        selected = null
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    authority = null
                    confirming = null
                    readNote = R.string.capture276_unavailable
                } finally {
                    if (readOwner[0] === turn) reading = false
                }
            }
        }

        CaptureHistoryDialogBody(
            theme = theme, inputOwner = inputOwner, bulkCapture = bulkCapture, captures = captures,
            authority = authority, selectedId = selectedId, selected = selected, confirming = confirming,
            reading = reading, readNote = readNote, hasPrevious = cursorHistory.isNotEmpty(), nextCursor = nextCursor,
            live = ::live,
            onSelectCapture = { capture ->
                if (selectedId != capture.operationId) {
                    confirming = null; selectedId = capture.operationId; selected = null
                }
            },
            onRefresh = { confirming = null; cursor = null; cursorHistory = emptyList(); refresh++ },
            onPrevious = {
                confirming = null; selectedId = null; selected = null
                val prev = cursorHistory.last()
                cursorHistory = cursorHistory.dropLast(1)
                cursor = prev
            },
            onNext = { next ->
                if (nextCursor === next) {
                    confirming = null; selectedId = null; selected = null
                    cursorHistory = cursorHistory + cursor; cursor = next
                }
            },
            onStartConfirm = { snap, auth -> confirming = CaptureConfirmation(snap, auth) },
            onCancelConfirm = { confirming = null },
            onClose = { confirming = null; LibraryCaptureHistoryWork.abandon(inputOwner); onClose() },
        )
    }
}

@Composable
private fun CaptureHistoryDialogBody(
    theme: CompiledTheme,
    inputOwner: Any,
    bulkCapture: LibraryBulkCapture,
    captures: List<LibraryCapturedSnapshot>,
    authority: LibraryCaptureHistoryAuthority?,
    selectedId: UUID?,
    selected: LibraryCapturedSnapshot?,
    confirming: CaptureConfirmation?,
    reading: Boolean,
    readNote: Int?,
    hasPrevious: Boolean,
    nextCursor: LibraryCaptureHistoryCursor?,
    live: () -> Boolean,
    onSelectCapture: (LibraryCapturedSnapshot) -> Unit,
    onRefresh: () -> Unit,
    onPrevious: () -> Unit,
    onNext: (LibraryCaptureHistoryCursor) -> Unit,
    onStartConfirm: (LibraryCapturedSnapshot, LibraryCaptureHistoryAuthority) -> Unit,
    onCancelConfirm: () -> Unit,
    onClose: () -> Unit,
) {
    val numbers = remember { NumberFormat.getIntegerInstance() }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = theme.metric(MetricRole.PADDING).dp)) {
        val pinTitle = maxHeight >= PINNED_TITLE_ROOM * LocalDensity.current.fontScale
        val heading: @Composable () -> Unit = {
            Copy(stringResource(R.string.capture276_history), theme, color = ColorRole.ACCENT, weight = 700)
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
                    Copy(stringResource(R.string.capture276_inspection), theme, MetricRole.CAPTION, ColorRole.MUTED)
                    if (reading) Copy(stringResource(R.string.capture276_loading), theme, MetricRole.CAPTION)
                    readNote?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.MUTED) }
                    if (captures.isEmpty() && !reading && readNote == null) {
                        Copy(stringResource(R.string.capture276_empty), theme)
                    }
                }
                items(captures, key = { it.operationId }) { capture ->
                    OwnedRow(
                        theme, capture,
                        onPress = { at ->
                            if (at === capture && live() && captures.any { it == capture }) onSelectCapture(capture)
                        },
                        primary = capture.operationId == selectedId,
                    ) {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                            Copy(
                                stringResource(R.string.capture276_capture, capture.operationId.toString()),
                                theme, maxLines = 2,
                            )
                            Copy(
                                stringResource(
                                    R.string.capture276_counts, numbers.format(capture.capturedCount),
                                    numbers.format(capture.expectedCount), numbers.format(capture.visitedCount),
                                ),
                                theme, MetricRole.CAPTION, ColorRole.MUTED,
                            )
                        }
                    }
                }
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OwnedAction(
                            stringResource(R.string.capture276_refresh), theme, inputOwner, compact = true,
                        ) { at ->
                            if (at === inputOwner && live()) onRefresh()
                        }
                        if (hasPrevious) {
                            OwnedAction(
                                stringResource(R.string.capture276_previous), theme, inputOwner, compact = true,
                            ) { at -> if (at === inputOwner && live()) onPrevious() }
                        }
                        nextCursor?.let { next ->
                            OwnedAction(stringResource(R.string.capture276_next), theme, next, compact = true) { at ->
                                if (at === next && live()) onNext(next)
                            }
                        }
                    }
                }
                selected?.let { snapshot ->
                    item {
                        CaptureDetails(
                            theme = theme, snapshot = snapshot, authority = authority, inputOwner = inputOwner,
                            live = live, numbers = numbers, bulkCapture = bulkCapture, confirming = confirming,
                            reading = reading, readNote = readNote, onStartConfirm = onStartConfirm,
                            onCancelConfirm = onCancelConfirm,
                        )
                    }
                }
                item {
                    if (LibraryCaptureHistoryWork.pending) {
                        Copy(stringResource(R.string.capture276_uncertain), theme, MetricRole.CAPTION, ColorRole.MUTED)
                        OwnedAction(
                            stringResource(R.string.capture276_resolve), theme, inputOwner, compact = true,
                        ) { at ->
                            if (at === inputOwner && live()) {
                                LibraryCaptureHistoryWork.resolve(bulkCapture, inputOwner, live)
                            }
                        }
                    }
                    val result = LibraryCaptureHistoryWork.result
                    val showResult = result != null && (LibraryCaptureHistoryWork.resultCaptureId == selectedId ||
                        (result is LibraryCaptureRetireResult.Retired &&
                            captures.none { it.operationId == result.captureId }))
                    if (showResult) {
                        captureResultText(result)?.let {
                            Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.MUTED)
                        }
                    }
                }
            }
            OwnedAction(stringResource(R.string.capture276_close), theme, inputOwner, compact = true) { at ->
                if (at === inputOwner && live()) onClose()
            }
        }
    }
}

private data class CaptureControlOwner(
    val snapshot: LibraryCapturedSnapshot,
    val authority: LibraryCaptureHistoryAuthority,
    val inputOwner: Any
)

@Composable
private fun CaptureDetails(
    theme: CompiledTheme,
    snapshot: LibraryCapturedSnapshot,
    authority: LibraryCaptureHistoryAuthority?,
    inputOwner: Any,
    live: () -> Boolean,
    numbers: NumberFormat,
    bulkCapture: LibraryBulkCapture,
    confirming: CaptureConfirmation?,
    reading: Boolean,
    readNote: Int?,
    onStartConfirm: (LibraryCapturedSnapshot, LibraryCaptureHistoryAuthority) -> Unit,
    onCancelConfirm: () -> Unit
) {
    val current by rememberUpdatedState(snapshot)
    val busy = LibraryCaptureHistoryWork.busy

    // Permanently expire inline confirmation when a different snapshot/authority arrives
    LaunchedEffect(
        snapshot.operationId,
        snapshot.snapshotId,
        snapshot.generation,
        snapshot.epoch,
        snapshot.state,
        snapshot.expectedCount,
        snapshot.capturedCount,
        snapshot.visitedCount,
        snapshot.failure,
        authority?.generation,
        authority?.epoch,
        authority?.storeRevision,
        authority?.context
    ) {
        if (confirming != null && (confirming.snapshot != snapshot || authority == null || confirming.authority != authority)) {
            onCancelConfirm()
        }
    }

    val control = remember(
        inputOwner,
        authority?.generation,
        authority?.epoch,
        authority?.storeRevision,
        authority?.context,
        snapshot.operationId,
        snapshot.snapshotId,
        snapshot.generation,
        snapshot.epoch,
        snapshot.state,
        snapshot.expectedCount,
        snapshot.capturedCount,
        snapshot.visitedCount,
        snapshot.failure
    ) { authority?.let { CaptureControlOwner(snapshot, it, inputOwner) } }

    Copy(stringResource(R.string.capture276_capture, snapshot.operationId.toString()), theme, color = ColorRole.ACCENT, maxLines = 2)
    Copy(stringResource(captureStatusText(snapshot)), theme)
    Copy(
        stringResource(
            R.string.capture276_counts,
            numbers.format(snapshot.capturedCount),
            numbers.format(snapshot.expectedCount),
            numbers.format(snapshot.visitedCount)
        ),
        theme,
        MetricRole.CAPTION
    )

    val eligibleForRetire = !busy && !reading && authority != null && readNote == null
    val isConfirming = confirming != null && confirming.snapshot == snapshot && authority != null &&
        confirming.authority == authority && eligibleForRetire

    val keepHistory = remember(control) { FocusRequester() }
    LaunchedEffect(isConfirming, confirming) {
        if (isConfirming) repeat(10) {
            withFrameNanos { }
            if (!live() || current != confirming.snapshot || authority != confirming.authority) return@LaunchedEffect
            if (keepHistory.requestFocus()) return@LaunchedEffect
        }
    }

    fun retireCapture(at: Any) {
        val now = current
        val conf = confirming
        val currentAuth = authority
        if (conf == null || currentAuth == null || control == null || at !== control || !live()) return
        // Confirm dispatch must compare the full exact current snapshot and authority with confirmed state
        if (now != conf.snapshot ||
            currentAuth != conf.authority ||
            control.snapshot != conf.snapshot ||
            control.authority != conf.authority) {
            onCancelConfirm()
            return
        }
        onCancelConfirm()
        LibraryCaptureHistoryWork.retire(bulkCapture, conf.snapshot, conf.authority, inputOwner, live)
    }

    if (isConfirming && control != null) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Copy(
                stringResource(R.string.capture276_confirm_prompt),
                theme,
                MetricRole.CAPTION,
                ColorRole.ACCENT
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // Keep history must be the safe default focus with FocusRequester
                OwnedAction(
                    stringResource(R.string.capture276_cancel_confirm),
                    theme,
                    control,
                    modifier = Modifier.focusRequester(keepHistory),
                    compact = true
                ) { at ->
                    if (at === control && live()) {
                        onCancelConfirm()
                    }
                }
                OwnedAction(stringResource(R.string.capture276_confirm_forget), theme, control, compact = true) { at ->
                    retireCapture(at)
                }
            }
        }
    } else {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (eligibleForRetire && control != null) {
                OwnedAction(stringResource(R.string.capture276_forget), theme, control, compact = true) { at ->
                    if (at === control && current === snapshot && live()) {
                        onStartConfirm(snapshot, authority)
                    }
                }
            }
        }
    }
}

private fun captureStatusText(snapshot: LibraryCapturedSnapshot): Int = when (snapshot.state) {
    LibraryCaptureState.Capturing -> R.string.capture276_capturing
    LibraryCaptureState.Ready -> R.string.capture276_ready
    LibraryCaptureState.Incomplete -> when (snapshot.failure) {
        LibraryCaptureFailure.Cancelled -> R.string.capture276_cancelled
        LibraryCaptureFailure.Deadline -> R.string.capture276_deadline
        LibraryCaptureFailure.Capacity -> R.string.capture276_capacity
        LibraryCaptureFailure.Changed -> R.string.capture276_scope_changed
        LibraryCaptureFailure.Invalid -> R.string.capture276_invalid
        LibraryCaptureFailure.Unavailable, null -> R.string.capture276_incomplete
    }
}

private fun captureResultText(result: LibraryCaptureRetireResult): Int? = when (result) {
    is LibraryCaptureRetireResult.Retired -> R.string.capture276_retired
    is LibraryCaptureRetireResult.Unknown -> R.string.capture276_uncertain
    LibraryCaptureRetireResult.NotRecorded -> R.string.capture276_no_receipt
    LibraryCaptureRetireResult.InvalidCommand, LibraryCaptureRetireResult.OperationIdReused -> R.string.capture276_refused
    LibraryCaptureRetireResult.Changed -> R.string.capture276_changed
    LibraryCaptureRetireResult.Referenced -> R.string.capture276_referenced
    LibraryCaptureRetireResult.Busy -> R.string.capture276_busy
    LibraryCaptureRetireResult.Capacity -> R.string.capture276_capacity
}
