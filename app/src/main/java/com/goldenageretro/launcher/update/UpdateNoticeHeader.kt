/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher.update

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.elementShape
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.rememberHeaderUnit
import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.RegisterLocalCompanionInput
import com.goldenageretro.launcher.themedSurface
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Actual lifecycle and native focus decide visibility. A still-running emulator is irrelevant. */
@Composable
internal fun rememberUpdateNoticeForeground(): Pair<Boolean, Boolean> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val top = (LocalActivity.current as? MainActivity)?.topResumedForUpdateNotices == true
    val active = resumed && top && LocalWindowInfo.current.isWindowFocused && LocalView.current.hasWindowFocus()
    return active to (resumed && top)
}

/** No sleeping background worker: leaving the focused main surface cancels the hourly wait. */
@Composable
internal fun UpdateNoticeObserver(foreground: Boolean) {
    val context = LocalContext.current.applicationContext
    val activity = LocalActivity.current as? MainActivity
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = LocalView.current
    val window = LocalWindowInfo.current
    val state by UpdateNotices.state.collectAsState()
    LaunchedEffect(foreground, state.enabled) {
        if (foreground && state.enabled && UpdateFeed.available) while (true) {
            UpdateNotices.foreground(context) {
                activity?.topResumedForUpdateNotices == true && !activity.isFinishing && !activity.isDestroyed &&
                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                    view.hasWindowFocus() && window.isWindowFocused
            }?.join()
            delay(UpdateNotices.nextDelay())
        }
    }
}

/** The label never opens itself or steals focus. Only an explicit press opens its choices. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UpdateNoticeHeader(theme: Theme, foreground: Boolean, resumed: Boolean,
    state: UpdateNoticeState, onUpdate: (ReleaseFeed.Release) -> Unit,
    onDismiss: suspend (ReleaseFeed.Release, Boolean) -> Boolean,
    settings: @Composable () -> Unit) {
    var open by remember { mutableStateOf<ReleaseFeed.Release?>(null) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var labelFocused by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val unit = rememberHeaderUnit("settings-update-notice")
    LaunchedEffect(resumed) { if (!resumed) open = null }
    Column(Modifier.onSizeChanged { unit(it.height) }, horizontalAlignment = Alignment.CenterHorizontally) {
        settings()
        val release = state.release
        if ((foreground || (open != null && resumed)) && state.enabled && release != null) {
            val pillShape = RoundedCornerShape(999.dp)
            Box(
                Modifier.heightIn(min = theme.metric(MetricRole.COMPACT).dp)
                    .onFocusChanged { labelFocused = it.isFocused }
                    .clickable(role = Role.Button) { open = release; failed = false },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.clip(pillShape)
                        .background(Color(NOTICE_BG), pillShape)
                        .border(
                            1.dp,
                            if (labelFocused) theme.ink(ColorRole.FOCUS) else Color(NOTICE_RED).copy(alpha = 0.55f),
                            pillShape,
                        )
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Copy(stringResource(R.string.update_notice_available), theme, MetricRole.CAPTION,
                        ink = NOTICE_RED, scale = 0.88f, weight = 600, maxLines = 1)
                }
            }
        }
    }
    val release = open
    if (resumed && release != null) Dialog(onDismissRequest = { if (!saving) open = null }) {
        LibraryDialogInput()
        RegisterLocalCompanionInput()
        val first = remember { FocusRequester() }
        val dialogShape = elementShape(theme, theme.element(ThemeElement.PANEL).round)
        LaunchedEffect(Unit) { first.requestFocus() }
        Column(Modifier.fillMaxWidth().themedSurface(theme)
            .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.45f), dialogShape)
            .padding(theme.metric(MetricRole.PADDING).dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
            val identity = stringResource(R.string.update_notice_version, release.version.name, release.version.code)
            Box(Modifier.focusRequester(first).semantics { contentDescription = identity }.focusable()) {
                Column {
                    Copy(stringResource(R.string.update_notice_available), theme, MetricRole.HEAD)
                    Copy(identity, theme)
                }
            }
            if (failed) Copy(stringResource(R.string.update_notice_save_failed), theme)
            if (saving) Copy(stringResource(R.string.update_notice_saving), theme)
            else FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
                Action(stringResource(R.string.update_notice_update), theme) {
                    if (saving) return@Action
                    open = null; onUpdate(release)
                }
                Action(stringResource(R.string.update_notice_dismiss), theme) {
                    if (saving) return@Action
                    saving = true
                    scope.launch {
                        val saved = onDismiss(release, false)
                        saving = false
                        failed = !saved
                        if (saved) open = null
                    }
                }
                Action(stringResource(R.string.update_notice_never), theme) {
                    if (saving) return@Action
                    saving = true
                    scope.launch {
                        val saved = onDismiss(release, true)
                        saving = false
                        failed = !saved
                        if (saved) open = null
                    }
                }
            }
        }
    }
}

// A deep midnight-crimson pill with light red text remains legible over any arcade backdrop.
private const val NOTICE_RED = 0xffff8585L
private const val NOTICE_BG = 0xe61a0910L

/** Manual checking remains available with notices off; this switch only changes automatic metadata checks. */
@Composable
internal fun UpdateNoticePreference(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val state by UpdateNotices.state.collectAsState()
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { UpdateNotices.settingsOpened(context) }
    Copy(stringResource(if (state.enabled) R.string.update_notice_enabled else R.string.update_notice_disabled),
        theme, MetricRole.CAPTION)
    if (failed) Copy(stringResource(R.string.update_notice_save_failed), theme)
    if (saving) Copy(stringResource(R.string.update_notice_saving), theme)
    else Action(stringResource(if (state.enabled) R.string.update_notice_disable else R.string
        .update_notice_enable), theme) {
        val requested = !state.enabled
        saving = true
        scope.launch { failed = !UpdateNotices.setEnabled(context, requested); saving = false }
    }
}
