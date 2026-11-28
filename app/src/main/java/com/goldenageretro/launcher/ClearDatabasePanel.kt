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
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.goldenageretro.persistence.LibraryClear
import com.goldenageretro.persistence.LibraryClearResult
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the Clear panel needs from the store; the app passes [LibraryClear], tests a fake. */
internal interface ClearChoices {
    suspend fun clear(forgetChoices: Boolean): LibraryClearResult
    suspend fun undoAvailable(): Boolean
    suspend fun undo(): Boolean
}

internal fun LibraryClear.choices(): ClearChoices = object : ClearChoices {
    override suspend fun clear(forgetChoices: Boolean) = this@choices.clear(forgetChoices)
    override suspend fun undoAvailable() = this@choices.undoAvailable()
    override suspend fun undo() = this@choices.undo()
}

/**
 * Settings › Advanced › Clear games database (IMPLEMENTATION-BASELINE-37). States exactly what is removed and kept; only
 * a 2-second hold clears, and Undo stays until the next scan starts. [stopScan] ends an unfinished scan first.
 */
@Composable
internal fun ClearDatabasePanel(theme: Theme, clear: ClearChoices, stopScan: suspend () -> Unit) {
    var forget by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<LibraryClearResult?>(null) }
    var undoable by remember { mutableStateOf(false) }
    var revision by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(revision) { undoable = clear.undoAvailable() }

    com.goldenageretro.launcher.storage.StorageColumns873(theme, information = {
        Copy(stringResource(R.string.clear_title), theme, MetricRole.TITLE)
        ManualContextHelpSlot()
        Copy(stringResource(R.string.clear_removes), theme)
        Copy(stringResource(if (forget) R.string.clear_keeps_forget else R.string.clear_keeps), theme, color = ColorRole.MUTED)
    }) {
        CheckLabel877(stringResource(R.string.clear_forget), null, forget, theme,
            labelLines = Int.MAX_VALUE) { forget = it }
        WrapRow(theme.tight(), theme.tight()) {
            HoldToConfirm(stringResource(R.string.clear_hold), theme) {
                scope.launch {
                    stopScan()
                    outcome = clear.clear(forget)
                    revision++
                }
            }
            if (undoable) Action(stringResource(R.string.clear_undo), theme) {
                scope.launch { if (clear.undo()) outcome = null; revision++ }
            }
        }
        when (outcome) {
            LibraryClearResult.Cleared -> Copy(stringResource(R.string.clear_done), theme, color = ColorRole.ACCENT)
            LibraryClearResult.ScanActive -> Copy(stringResource(R.string.clear_scan_active), theme, color = ColorRole.ACCENT)
            LibraryClearResult.Failed -> Copy(stringResource(R.string.clear_failed), theme, color = ColorRole.ACCENT)
            null -> Unit
        }
    }
}

/**
 * An action that only a sustained hold confirms: touch, or A / Enter / center held for [holdMillis]. Releasing early
 * cancels, and taps or button mashing never add up (Doug's attack-vector rule, AV-02).
 */
@Composable
internal fun HoldToConfirm(label: String, theme: Theme, holdMillis: Long = HOLD_MILLIS, clock: () -> Long = SystemClock::uptimeMillis,
    confirmed: () -> Unit) {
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
            // One announced button: its label merges in, so a screen reader and focus treat it as a single control.
            .semantics(mergeDescendants = true) { role = Role.Button; stateDescription = holdState },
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
