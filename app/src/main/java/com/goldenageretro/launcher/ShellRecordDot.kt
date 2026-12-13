/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.goldenageretro.launcher.capture.Capture
import com.goldenageretro.launcher.capture.CaptureConsentActivity
import com.goldenageretro.launcher.capture.CaptureState
import com.goldenageretro.launcher.capture.DotPress
import com.goldenageretro.launcher.capture.LiveChoice
import com.goldenageretro.launcher.capture.StreamDestinations
import com.goldenageretro.launcher.capture.dotPress
import com.goldenageretro.launcher.capture.liveChoice
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The record dot (baselines 656 and 658, INV-559): a red dot to the left of the BBS tab for one-press
 * Record or Go live. Opens Android's own screen-capture consent (never skipped); while recording or
 * streaming it becomes a red square that stops capture.
 */
@Composable
internal fun RecordDot(theme: Theme, openRecordings: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by Capture.now.collectAsState()
    val press = dotPress(state is CaptureState.Starting || state is CaptureState.Recording)
    val stopping = press == DotPress.STOP
    val label = stringResource(if (stopping) R.string.capture_stop else R.string.capture_dot)
    var focused by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    val mark = theme.metric(MetricRole.COMPACT).dp * 0.45f
    fun consent(live: Boolean) = context.startActivity(
        Intent(context, CaptureConsentActivity::class.java)
            .putExtra(CaptureConsentActivity.EXTRA_LIVE, live)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
    Box(
        Modifier.onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = label }
            .clickable(role = Role.Button) {
                if (stopping) Capture.stop(context) else choosing = true
            }
            .defaultMinSize(
                minWidth = maxOf(48.dp, theme.metric(MetricRole.COMPACT).dp),
                minHeight = maxOf(48.dp, theme.metric(MetricRole.COMPACT).dp),
            )
            .border(
                theme.metric(MetricRole.OUTLINE).dp,
                if (focused) theme.ink(ColorRole.FOCUS) else Color.Transparent,
                CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        val jewel = rememberPlatformButtonSprite(if (stopping) "stop-dot" else "rec-dot")
        if (jewel != null) {
            Image(
                bitmap = jewel,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(38.dp),
            )
        } else {
            Box(
                Modifier.size(mark).background(
                    theme.ink(ColorRole.RECORD),
                    if (stopping) RoundedCornerShape(mark / 6) else CircleShape,
                ),
            )
        }
        // The menu opens just below the dot, attached to it: it never joins the header row, so the tabs never move.
        val deckBus = LocalThorDeckBus.current
        fun startLive() {
            scope.launch {
                val ready = withContext(Dispatchers.IO) {
                    StreamDestinations(context).read().any { it.selected && it.usable }
                }
                when (liveChoice(ready)) {
                    LiveChoice.START -> consent(live = true)
                    LiveChoice.SET_UP -> openRecordings()
                }
            }
        }
        androidx.compose.runtime.LaunchedEffect(stopping) {
            if (stopping) choosing = false
        }
        DisposableEffect(choosing, stopping, deckBus) {
            if (choosing && deckBus != null) {
                deckBus.broadcast = ThorBroadcastDeckState(
                    recording = stopping,
                    onRecord = { choosing = false; consent(live = false) },
                    onGoLive = { choosing = false; startLive() },
                    onStop = { choosing = false; Capture.stop(context) },
                    onOpenRecordings = { choosing = false; openRecordings() },
                    onClose = { choosing = false },
                )
            } else {
                deckBus?.broadcast = null
            }
            onDispose { if (deckBus?.broadcast != null) deckBus.broadcast = null }
        }
        val below = with(LocalDensity.current) {
            (theme.metric(MetricRole.COMPACT).dp + 8.dp).roundToPx()
        }
        if (choosing && !stopping) {
            val first = remember { FocusRequester() }
            val popupShape = RoundedCornerShape(theme.tight())
            Popup(
                alignment = Alignment.TopStart,
                offset = IntOffset(0, below),
                onDismissRequest = { choosing = false },
                properties = PopupProperties(focusable = true),
            ) {
                Column(
                    Modifier.background(theme.ink(ColorRole.SURFACE).copy(alpha = 0.98f), popupShape)
                        .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.FOCUS), popupShape)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Copy(
                        stringResource(R.string.deck_broadcast_title), theme, MetricRole.CAPTION, ColorRole.FOCUS,
                        weight = 700, maxLines = 1,
                    )
                    WrapRow(theme.tight(), theme.tight()) {
                        Box(Modifier.focusRequester(first)) {
                            Action(stringResource(R.string.capture_record), theme, compact = true, primary = true) {
                                choosing = false; consent(live = false)
                            }
                        }
                        Action(stringResource(R.string.capture_go_live_short), theme, compact = true) {
                            choosing = false
                            startLive()
                        }
                    }
                }
            }
            LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        }
    }
}
