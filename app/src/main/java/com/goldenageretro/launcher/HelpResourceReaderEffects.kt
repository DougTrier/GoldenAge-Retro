/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import com.goldenageretro.launcher.apps.focusIfPossible
import com.goldenageretro.persistence.ManualAnchor
import com.goldenageretro.persistence.ManualPlaces
import kotlinx.coroutines.flow.first

/** One rendered occurrence; reader anchors deliberately use [viewKey] instead of this action lifetime. */
internal class HelpResourceFrame(val viewKey: Any, val active: Boolean) {
    var live = true
    fun retire() { live = false }

    fun owns(token: Any, current: HelpResourceFrame, host: View, lifecycle: Lifecycle): Boolean {
        val occurrence = token === current && live
        val sourcePresent = host.isAttachedToWindow && host.hasWindowFocus()
        return occurrence && sourcePresent && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }

    fun mayFocus(current: HelpResourceFrame, host: View, unchangedIntent: Boolean): Boolean {
        val occurrence = live && current === this
        return unchangedIntent && occurrence && host.hasWindowFocus()
    }
}

internal class HelpResourceRows(val anchors: ManualAnchors, val focusers: Map<String, FocusRequester>) {
    var articleLayoutReady by mutableStateOf(false)
    var articlePlaced by mutableStateOf(false)
}

/** Keeps a Help list's lead-in distinct from the first guide at fraction zero. */
internal fun captureHelpResultsPrefix(id: String, reading: ManualReading, viewport: LayoutCoordinates,
    first: LayoutCoordinates?): ManualAnchor? {
    val position = reading.above.positionWithoutCaption(reading.scroll.value)
    val extent = helpResultsPrefixExtent(viewport, reading, first)
    return if (extent != null && position > 0 && position < extent) {
        ManualAnchor(id, (position.toFloat() / extent * ManualPlaces.WHOLE).toInt())
    } else null
}

internal fun helpResultsPrefixExtent(viewport: LayoutCoordinates, reading: ManualReading,
    first: LayoutCoordinates?): Int? = first?.let {
    val rowStart = (reading.scroll.value + viewport.localPositionOf(it, Offset.Zero).y).toInt()
    reading.above.positionWithoutCaption(rowStart)
}

@Composable
internal fun rememberHelpResourceRows(model: HelpResourcePlace, view: HelpResourceView, reading: ManualReading,
    frame: HelpResourceFrame, current: State<HelpResourceFrame>): HelpResourceRows {
    val anchors = remember(frame.viewKey, reading) {
        ManualAnchors(view.catalog.facts.topics, reading::measured, resultsPrefixId = HELP_RESULTS_PREFIX)
    }
    val focusers = remember(view.listed) { view.listed.associateWith { FocusRequester() } }
    val rows = remember(anchors, focusers) { HelpResourceRows(anchors, focusers) }
    SideEffect { anchors.listed = view.listed }
    DisposableEffect(frame) { onDispose { frame.retire() } }
    DisposableEffect(model, reading) {
        val listener = model::userActed
        reading.onReader = listener
        onDispose { if (reading.onReader === listener) reading.onReader = null }
    }
    LaunchedEffect(model) { model.restore() }
    HelpResourceAnchorEffect(model, view, reading, anchors, frame.viewKey)
    HelpResourceMoveEffect(model, view, reading, rows, frame.viewKey)
    HelpResourceBackFocus(model, view, reading, rows, frame, current)
    return rows
}

@Composable
private fun HelpResourceAnchorEffect(model: HelpResourcePlace, view: HelpResourceView, reading: ManualReading,
    anchors: ManualAnchors, viewKey: Any) {
    LaunchedEffect(model, viewKey, anchors, model.restored) {
        if (!model.restored) return@LaunchedEffect
        if (view.resource != null && view.place.article != null) anchors.request(reading, view.place)
        else if (view.resource != null) reading.requestAnchor { 0 }
        else anchors.requestResults(reading, view.place.results)
    }
}

@Composable
private fun HelpResourceMoveEffect(model: HelpResourcePlace, view: HelpResourceView, reading: ManualReading,
    rows: HelpResourceRows, viewKey: Any) {
    var seenMoves by remember(model, reading) { mutableIntStateOf(reading.moves) }
    val article = view.resource != null
    LaunchedEffect(model, viewKey, rows) {
        snapshotFlow {
            reading.moves.takeIf { model.restored && reading.settled && (!article || rows.articlePlaced) }
        }.collect { moves ->
            if (moves != null && moves != seenMoves) {
                seenMoves = moves
                rows.anchors.capture(reading, if (article) ManualView.Article else ManualView.Results, view.place.open)
                    ?.let { model.moved(it, article) }
            }
        }
    }
}

@Composable
private fun HelpResourceBackFocus(model: HelpResourcePlace, view: HelpResourceView, reading: ManualReading,
    rows: HelpResourceRows, frame: HelpResourceFrame, current: State<HelpResourceFrame>) {
    val host = LocalView.current
    LaunchedEffect(model.backs, frame.viewKey) {
        val target = view.place.selected?.let(rows.focusers::get) ?: return@LaunchedEffect
        if (model.backs == 0 || view.resource != null || !frame.active) return@LaunchedEffect
        val intent = reading.intents
        snapshotFlow { reading.settled }.first { it }
        withFrameNanos { }
        if (frame.mayFocus(current.value, host, reading.intents == intent)) focusIfPossible(target)
    }
}
