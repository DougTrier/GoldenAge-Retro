/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/**
 * Multi-touch pinch-to-zoom (`1.0×..3.0×`) & smooth 1-finger/2-finger pan stage shared across Vinyl, CD, and Tape.
 *
 * - At `1.0×`, single-finger taps/drags pass through cleanly to transport buttons, scratching, and tonearm drags.
 * - With 2+ fingers, pinch-to-zoom & pan take full control and consume all changes so children never misfire.
 * - While zoomed in (`zoom > 1.02×`), dragging with 1 finger (>10px slop) pans smoothly around the zoomed player
 *   without triggering lid taps or stopping playback, while stationary taps still press transport keys accurately.
 */
@Composable
internal fun HopZoomableStage(
    resetKey: Any?,
    modifier: Modifier = Modifier,
    minZoom: Float = 1f,
    maxZoom: Float = 3.0f,
    content: @Composable BoxScope.() -> Unit,
) {
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(resetKey) {
        zoom = 1f
        pan = Offset.Zero
    }

    Box(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { boxSize = it }
            .pointerInput(minZoom, maxZoom) {
                awaitEachGesture {
                    var gestureWasPinch = false
                    var gestureWasPan = false
                    var singleStart = Offset.Unspecified
                    var prevSingle = Offset.Unspecified
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) {
                            if (gestureWasPinch || gestureWasPan) {
                                for (change in event.changes) change.consume()
                            }
                            break
                        }
                        val w = boxSize.width.toFloat().coerceAtLeast(1f)
                        val h = boxSize.height.toFloat().coerceAtLeast(1f)
                        if (pressed.size >= 2) {
                            gestureWasPinch = true
                            val zoomFactor = event.calculateZoom()
                            val panDelta = event.calculatePan()
                            val centroid = event.calculateCentroid(useCurrent = true)
                            if (zoomFactor != 1f || panDelta != Offset.Zero) {
                                val oldZoom = zoom
                                val newZoom = (oldZoom * zoomFactor).coerceIn(minZoom, maxZoom)
                                val center = Offset(w * 0.5f, h * 0.5f)
                                val focusShift = if (centroid != Offset.Unspecified && oldZoom > 0f) {
                                    (centroid - center - pan) * (1f - newZoom / oldZoom)
                                } else {
                                    Offset.Zero
                                }
                                val rawPan = if (newZoom <= 1.01f) Offset.Zero else pan + panDelta + focusShift
                                val maxX = (w * (newZoom - 1f)) * 0.5f
                                val maxY = (h * (newZoom - 1f)) * 0.5f
                                zoom = if (newZoom <= 1.01f) 1f else newZoom
                                pan = Offset(rawPan.x.coerceIn(-maxX, maxX), rawPan.y.coerceIn(-maxY, maxY))
                            }
                            for (change in event.changes) change.consume()
                        } else if (gestureWasPinch) {
                            // Remaining finger lifting off after a 2-finger pinch: consume so child never sees a stray tap
                            for (change in event.changes) change.consume()
                        } else if (zoom > 1.02f) {
                            val pt = pressed[0].position
                            if (singleStart == Offset.Unspecified) {
                                singleStart = pt
                                prevSingle = pt
                            } else {
                                if (!gestureWasPan && (pt - singleStart).getDistance() > 10f) {
                                    gestureWasPan = true
                                }
                                if (gestureWasPan) {
                                    val delta = pt - prevSingle
                                    val maxX = (w * (zoom - 1f)) * 0.5f
                                    val maxY = (h * (zoom - 1f)) * 0.5f
                                    pan = Offset(
                                        (pan.x + delta.x).coerceIn(-maxX, maxX),
                                        (pan.y + delta.y).coerceIn(-maxY, maxY),
                                    )
                                    for (change in event.changes) change.consume()
                                }
                                prevSingle = pt
                            }
                        }
                    }
                }
            },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = zoom,
                    scaleY = zoom,
                    translationX = pan.x,
                    translationY = pan.y,
                ),
            content = content,
        )
        if (zoom > 1.04f) {
            Box(Modifier.align(Alignment.BottomEnd).padding(12.dp)) {
                CratePill("${"%.1f".format(zoom)}× · Reset", active = true) {
                    zoom = 1f
                    pan = Offset.Zero
                }
            }
        }
    }
}
