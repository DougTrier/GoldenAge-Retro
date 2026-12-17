/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.goldenageretro.persistence.LibraryClear
import com.goldenageretro.persistence.LibraryClearResult
import com.goldenageretro.persistence.LibraryUndoResult
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/** What the Clear panel needs from the store; the app passes [LibraryClear], tests a fake. */
internal interface ClearChoices {
    suspend fun clear(forgetChoices: Boolean): LibraryClearResult
    suspend fun undoAvailable(): Boolean
    suspend fun undo(): Boolean
    suspend fun undoDetailed(): LibraryUndoResult =
        if (undo()) LibraryUndoResult.Restored else LibraryUndoResult.NothingToUndo
}

internal fun LibraryClear.choices(): ClearChoices = object : ClearChoices {
    override suspend fun clear(forgetChoices: Boolean) = this@choices.clear(forgetChoices)
    override suspend fun undoAvailable() = this@choices.undoAvailable()
    override suspend fun undo() = this@choices.undo()
    override suspend fun undoDetailed() = this@choices.undoDetailed()
}

/**
 * Serializes Clear and Undo operations and freezes the confirmed [forgetChoices] snapshot before suspending on
 * [stopScan] so toggling the checkbox mid-stop cannot widen or narrow the executed clear scope (INV-FA-04).
 */
internal class ClearActionCoordinator(
    private val clear: ClearChoices,
    private val stopScan: suspend () -> Unit,
) {
    private val gate = Mutex()

    suspend fun runClear(forgetChoicesSnapshot: Boolean): LibraryClearResult? {
        if (!gate.tryLock()) return null
        return try {
            stopScan()
            clear.clear(forgetChoicesSnapshot)
        } finally {
            gate.unlock()
        }
    }

    suspend fun runUndo(): Boolean? = when (runUndoDetailed()) {
        LibraryUndoResult.Restored, is LibraryUndoResult.PartialRestored -> true
        LibraryUndoResult.NothingToUndo, LibraryUndoResult.Failed -> false
        null -> null
    }

    suspend fun runUndoDetailed(): LibraryUndoResult? {
        if (!gate.tryLock()) return null
        return try {
            clear.undoDetailed()
        } finally {
            gate.unlock()
        }
    }
}

/** Single latest-operation status for [ClearDatabasePanel] so a failed/expired Undo never stays masked by prior Clear success (X04). */
internal sealed interface ClearPanelBanner {
    data class Clear(val result: LibraryClearResult) : ClearPanelBanner
    data class Undo(val result: LibraryUndoResult) : ClearPanelBanner

    companion object {
        fun messageRes(banner: ClearPanelBanner): Int = when (banner) {
            is Clear -> when (banner.result) {
                LibraryClearResult.Cleared -> R.string.clear_done
                LibraryClearResult.Partial -> R.string.clear_partial
                LibraryClearResult.ScanActive -> R.string.clear_scan_active
                LibraryClearResult.Failed -> R.string.clear_failed
            }
            is Undo -> when (banner.result) {
                LibraryUndoResult.Restored -> R.string.clear_undone
                is LibraryUndoResult.PartialRestored -> R.string.clear_undone_partial
                LibraryUndoResult.NothingToUndo -> R.string.clear_undo_expired
                LibraryUndoResult.Failed -> R.string.clear_undo_failed
            }
        }
    }
}

/**
 * Settings › Advanced › Clear games database (IMPLEMENTATION-BASELINE-37, INV-FA-04, INV-FA-23, X04). States exactly
 * what is removed and kept; only a 2-second hold (or explicit two-step accessibility confirmation) clears, and Undo
 * stays until the next scan starts. [stopScan] ends an unfinished scan first.
 */
@Composable
internal fun ClearDatabasePanel(theme: Theme, clear: ClearChoices, stopScan: suspend () -> Unit) {
    var forget by remember { mutableStateOf(false) }
    var banner by remember { mutableStateOf<ClearPanelBanner?>(null) }
    var undoable by remember { mutableStateOf(false) }
    var revision by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var awaitingAccessibleConfirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val coordinator = remember(clear, stopScan) { ClearActionCoordinator(clear, stopScan) }
    LaunchedEffect(revision) { undoable = clear.undoAvailable() }

    fun submitClear(snapshotForget: Boolean) {
        if (busy) return
        busy = true
        banner = null
        awaitingAccessibleConfirm = false
        scope.launch {
            try {
                val result = coordinator.runClear(snapshotForget)
                if (result != null) banner = ClearPanelBanner.Clear(result)
                revision++
            } finally {
                busy = false
            }
        }
    }

    com.goldenageretro.launcher.storage.StorageColumns873(theme, information = {
        Copy(stringResource(R.string.clear_title), theme, MetricRole.TITLE)
        ManualContextHelpSlot()
        Copy(stringResource(R.string.clear_removes), theme)
        Copy(stringResource(if (forget) R.string.clear_keeps_forget else R.string.clear_keeps), theme, color = ColorRole.MUTED)
    }) {
        CheckLabel877(stringResource(R.string.clear_forget), null, forget, theme,
            labelLines = Int.MAX_VALUE) {
            if (!busy) {
                forget = it
                awaitingAccessibleConfirm = false
            }
        }
        WrapRow(theme.tight(), theme.tight()) {
            HoldToConfirm(
                label = stringResource(R.string.clear_hold),
                theme = theme,
                accessibilityActionLabel = stringResource(R.string.clear_accessible_review),
                onAccessibilityActivate = { if (!busy) awaitingAccessibleConfirm = true },
            ) {
                // Capture immutable checkbox snapshot BEFORE suspending on stopScan (INV-FA-04).
                submitClear(forget)
            }
            if (undoable && !busy) Action(stringResource(R.string.clear_undo), theme) {
                if (busy) return@Action
                busy = true
                banner = null
                awaitingAccessibleConfirm = false
                scope.launch {
                    try {
                        val undone = coordinator.runUndoDetailed()
                        if (undone != null) {
                            banner = ClearPanelBanner.Undo(undone)
                        }
                        revision++
                    } finally {
                        busy = false
                    }
                }
            }
        }
        if (awaitingAccessibleConfirm && !busy) {
            Copy(stringResource(R.string.clear_confirm_prompt), theme, color = ColorRole.ACCENT)
            WrapRow(theme.tight(), theme.tight()) {
                Action(stringResource(R.string.clear_confirm_cancel), theme) { awaitingAccessibleConfirm = false }
                Action(stringResource(R.string.clear_confirm_now), theme) { submitClear(forget) }
            }
        }
        banner?.let { latest ->
            Copy(stringResource(ClearPanelBanner.messageRes(latest)), theme, color = ColorRole.ACCENT)
        }
    }
}

/**
 * An action that only a sustained hold confirms: touch, or A / Enter / center held for [holdMillis]. Releasing early
 * cancels, and taps or button mashing never add up (Doug's attack-vector rule, AV-02). When [onAccessibilityActivate]
 * is provided, semantic accessibility clients receive an explicit click action that opens a two-step confirmation
 * rather than clearing immediately (INV-FA-23).
 */
@Composable
internal fun HoldToConfirm(
    label: String,
    theme: Theme,
    holdMillis: Long = HOLD_MILLIS,
    clock: () -> Long = SystemClock::uptimeMillis,
    accessibilityActionLabel: String? = null,
    onAccessibilityActivate: (() -> Unit)? = null,
    confirmed: () -> Unit,
) {
    var progress by remember { mutableFloatStateOf(0f) }
    var focused by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var hold by remember { mutableStateOf<Job?>(null) }
    // After a confirmation the control must be let go before it can confirm again: a held key never repeats it.
    var armed by remember { mutableStateOf(true) }
    fun start() {
        if (!armed || hold?.isActive == true) return
        hold = scope.launch {
            val began = clock()
            while (true) {
                val held = clock() - began
                progress = (held.toFloat() / holdMillis).coerceIn(0f, 1f)
                if (held >= holdMillis) { progress = 0f; armed = false; confirmed(); break }
                delay(16)
            }
        }
    }
    fun release() { hold?.cancel(); hold = null; progress = 0f; armed = true }
    EndsOnWithheldRelease { release() }
    val shape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
    val holdState = stringResource(R.string.clear_hold_state)
    Box(
        Modifier.defaultMinSize(minWidth = theme.metric(MetricRole.ACTION).dp, minHeight = theme.metric(MetricRole.ACTION).dp)
            .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(if (focused) ColorRole.FOCUS else ColorRole.ACCENT), shape)
            .onFocusChanged { focused = it.isFocused; if (!it.isFocused) release() }
            .focusable()
            .onKeyEvent { event ->
                val confirmKey = event.key == Key.Enter || event.key == Key.DirectionCenter || event.key == Key.ButtonA || event.key == Key.NumPadEnter
                if (!confirmKey) return@onKeyEvent false
                if (event.type == KeyEventType.KeyDown) start() else if (event.type == KeyEventType.KeyUp) release()
                true
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    start()
                    waitForUpOrCancellation()
                    release()
                }
            }
            // One announced button: its label merges in, and accessibility services get a two-step review action (INV-FA-23).
            .semantics(mergeDescendants = true) {
                role = Role.Button
                stateDescription = holdState
                if (onAccessibilityActivate != null) {
                    onClick(label = accessibilityActionLabel) {
                        onAccessibilityActivate()
                        true
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // A theme-accent bar along the bottom shows how far the hold has gone; it empties the moment the hold ends.
        Box(Modifier.matchParentSize(), contentAlignment = Alignment.BottomStart) {
            Box(Modifier.height((theme.metric(MetricRole.OUTLINE) * 2).dp).fillMaxWidth(progress).background(theme.ink(ColorRole.ACCENT)))
        }
        Box(Modifier.padding(horizontal = theme.metric(MetricRole.GAP).dp, vertical = theme.metric(MetricRole.GAP).dp)) {
            Copy(label, theme, color = if (focused) ColorRole.FOCUS else ColorRole.TEXT)
        }
    }
}

internal const val HOLD_MILLIS = 2_000L
