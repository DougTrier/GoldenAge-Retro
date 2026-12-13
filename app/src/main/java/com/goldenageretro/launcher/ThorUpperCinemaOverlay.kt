/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement

/**
 * Upper-display full-bleed cinema overlay when a dual-screen user expands game artwork, screenshot, or video from the
 * lower Game Dossier (promotes all full-screen media to the larger upper display inside a dedicated non-overlapping
 * stage between the header and asset selector bar while blocking pass-through input to the library beneath).
 */
@Composable
internal fun ThorUpperCinemaOverlay(theme: Theme, bus: ThorDeckBus) {
    val cinema = bus.cinemaMedia ?: return
    val cardShape = elementShape(theme, theme.element(ThemeElement.PANEL).round)
    val cinemaOccurrence = remember(cinema.uri) { Any() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val hostView = LocalView.current
    val mainActivity = LocalActivity.current as? MainActivity
    DisposableEffect(mainActivity) {
        mainActivity?.cinemaOverlayOpen = true
        onDispose { mainActivity?.cinemaOverlayOpen = false }
    }
    val prevDescription = stringResource(R.string.view401_prev_asset)
    val nextDescription = stringResource(R.string.view401_next_asset)
    val barState = rememberLazyListState()
    val overlayFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (!screenReaderNavigating(hostView.context)) runCatching { overlayFocus.requestFocus() }
    }
    LaunchedEffect(cinema.kind, cinema.tabs) {
        val selectedIndex = cinema.tabs.indexOfFirst { it.first == cinema.kind }
        if (selectedIndex >= 0) barState.animateScrollToItem(selectedIndex)
    }
    Column(
        Modifier.fillMaxSize()
            .testTag("thor-upper-cinema-overlay")
            .background(theme.ink(ColorRole.BACKGROUND).copy(alpha = 0.96f))
            .focusRequester(overlayFocus)
            .focusable()
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                when (native.keyCode) {
                    KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1 -> {
                        if (cinema.tabs.size > 1 && event.type == KeyEventType.KeyDown && native.repeatCount == 0) {
                            val delta = if (native.keyCode == KeyEvent.KEYCODE_BUTTON_L1) -1 else 1
                            bus.cinemaSlot.act { it.onStep(delta) }
                        }
                        true
                    }
                    KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BUTTON_Y -> true
                    else -> false
                }
            }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Main).changes.forEach { it.consume() }
                    }
                }
            }
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            Modifier.fillMaxWidth().testTag("thor-upper-cinema-header"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                Modifier.weight(1f, fill = false)
                    .background(theme.ink(ColorRole.SURFACE).copy(alpha = 0.85f), cardShape)
                    .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.6f), cardShape)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Copy(cinema.title, theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700, maxLines = 1)
                Copy(cinema.kindLabel, theme, MetricRole.CAPTION, ColorRole.FOCUS, maxLines = 1, scale = 0.85f)
            }
            Spacer(Modifier.padding(horizontal = 6.dp))
            Action(stringResource(R.string.view_close), theme, compact = true, primary = true) {
                bus.cinemaSlot.act { it.onClose() }
            }
        }
        Box(
            Modifier.weight(1f).fillMaxWidth().clipToBounds().testTag("thor-upper-cinema-stage"),
            contentAlignment = Alignment.Center,
        ) {
            if (cinema.kind == MediaKind.VIDEO) {
                val foregroundActive = CompanionEntries.foreground(hostView)
                key(cinema.uri) {
                    VideoPreview(
                        theme = theme,
                        uri = cinema.uri,
                        occurrence = cinemaOccurrence,
                        admitted = {
                            it === cinemaOccurrence && liveStarted(lifecycle) && CompanionEntries.foreground(hostView)
                        },
                        requireWindowFocus = false,
                        playbackAllowed = foregroundActive,
                        soundOverride = cinema.soundOn,
                        onSoundChange = { bus.cinemaSlot.act { c -> c.onToggleSound?.invoke() } },
                    )
                }
            } else {
                BigPicture(
                    theme = theme,
                    art = cinema.art,
                    uri = cinema.uri,
                    revision = cinema.pictureRevision,
                    turns = cinema.kind == MediaKind.PHYSICAL && GameFormat.isDisc(cinema.gameFileName ?: ""),
                )
            }
        }
        if (cinema.tabs.size > 1) {
            Row(
                Modifier.testTag("thor-upper-cinema-bar")
                    .background(theme.ink(ColorRole.SURFACE).copy(alpha = 0.88f), cardShape)
                    .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.35f), cardShape)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                Action(if (rtl) "▶" else "◀", theme, compact = true, description = prevDescription) {
                    bus.cinemaSlot.act { it.onStep(-1) }
                }
                LazyRow(
                    state = barState,
                    modifier = Modifier.weight(1f, fill = false),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    items(cinema.tabs, key = { it.first.name }) { (kind, label) ->
                        DeckChip(theme, label, selected = kind == cinema.kind) {
                            bus.cinemaSlot.act { it.onSelectKind(kind) }
                        }
                    }
                }
                Action(if (rtl) "◀" else "▶", theme, compact = true, description = nextDescription) {
                    bus.cinemaSlot.act { it.onStep(1) }
                }
            }
        }
    }
}
