/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** One existing in-window question; shell state/drafts stay mounted, hidden semantics never grant input authority. */
@Composable
internal fun ControllerQuestionLayer(theme: Theme, question: Any?, onShown: (Any) -> Unit,
    onNotNow: (Any) -> Unit, foreground: () -> Boolean, feedback: ControllerFeedback1203? = null,
    onRetry: () -> Unit = {}, retryAvailable: Boolean = true, questionScroll: ScrollState? = null,
    content: @Composable () -> Unit) {
    val shellFocus = remember { FocusRequester() }
    val promptFocus = remember(question) { FocusRequester() }
    val ownership = remember { QuestionLayerOwnership() }
    Box {
        Box(Modifier.focusRequester(shellFocus).focusRestorer().focusGroup()
            .then(if (question != null) Modifier.clearAndSetSemantics { } else Modifier)) {
            Column(Modifier.fillMaxSize()) {
                if (question == null && feedback != null) {
                    ControllerPersistenceNotice1203(theme, feedback, retryAvailable) { if (foreground()) onRetry() }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) { content() }
            }
        }
        if (question != null) key(question) {
            ControllerPrompt(theme, scroll = questionScroll ?: rememberScrollState(), onNotNow = {
                if (foreground()) onNotNow(question)
            }, onShown = {
                if (foreground()) onShown(question)
            }, focusRequester = promptFocus, foreground = foreground)
        }
    }
    LaunchedEffect(question) {
        if (question != null) ownership.opened = true
        else if (ownership.opened) {
            ownership.opened = false
            // Restore only the saved child; an absent target is not authority to choose/activate another control.
            if (foreground()) shellFocus.restoreFocusedChild()
        }
    }
}

/** Not observable UI state: whether this stable layer previously held an explicit question. */
private class QuestionLayerOwnership { var opened = false }

/** Reserved space rather than an overlay; status never requests focus or owns the controller question's input. */
@Composable
private fun ControllerPersistenceNotice1203(theme: Theme, feedback: ControllerFeedback1203,
    retryAvailable: Boolean, retry: () -> Unit) {
    val message = when (feedback) {
        ControllerFeedback1203.Pending -> R.string.controller_buttons_pending1203
        ControllerFeedback1203.ReadFailed -> R.string.controller_buttons_read_failed1203
        ControllerFeedback1203.WriteFailed -> R.string.controller_buttons_write_failed1203
        ControllerFeedback1203.Unknown -> R.string.controller_buttons_unknown1203
        ControllerFeedback1203.RetentionFailed -> R.string.controller_buttons_retention_failed1203
    }
    // A persistent error can span many lines at 2×. Reserve most of the screen for the live page below it.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scroll = key(message) { rememberScrollState() }
        val retryWidth = maxWidth * 0.45f
        val focused = remember { mutableStateOf(false) }
        val outline = if (focused.value) {
            Modifier.border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.FOCUS))
        } else Modifier
        Row(
            Modifier.fillMaxWidth().heightIn(max = maxHeight * 0.4f).themedSurface(theme)
                .padding(horizontal = theme.tight(), vertical = theme.tight() / 2),
            horizontalArrangement = Arrangement.spacedBy(theme.tight()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.weight(1f).then(outline)
                    .onFocusChanged { focused.value = it.isFocused }
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown || event.nativeKeyEvent.isCanceled) {
                            return@onPreviewKeyEvent false
                        }
                        val direction = when (event.key) {
                            Key.DirectionDown -> 1
                            Key.DirectionUp -> -1
                            else -> return@onPreviewKeyEvent false
                        }
                        // At either end normal focus traversal can leave the notice.
                        scroll.dispatchRawDelta(direction * scroll.viewportSize / 2f) != 0f
                    }
                    .focusable(enabled = scroll.maxValue in 1 until Int.MAX_VALUE)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .fadeWhenMoreBelow(scroll, theme.tight()).verticalScroll(scroll),
            ) {
                Copy(stringResource(message), theme, MetricRole.CAPTION)
            }
            if (feedback != ControllerFeedback1203.Pending && retryAvailable) {
                Action(stringResource(R.string.controller_buttons_retry1203), theme,
                    modifier = Modifier.widthIn(max = retryWidth), compact = true, action = retry)
            }
        }
    }
}
