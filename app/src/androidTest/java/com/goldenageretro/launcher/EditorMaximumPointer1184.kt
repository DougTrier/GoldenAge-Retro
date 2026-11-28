/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import org.json.JSONArray
import org.json.JSONObject

/** Bounded real touch navigation; only the original downstream oracles establish acceptance. */
internal class EditorMaximumPointer1184(private val ui: ComposeContentTestRule) {
    val events = JSONArray()

    fun finish(target: SemanticsNodeInteraction) {
        repeat(6) { attempt ->
            ui.waitForIdle()
            val node = target.fetchSemanticsNode()
            val full = maximumBounds1184(node, false)
            val clipped = maximumBounds1184(node, true)
            if (full.width > 0 && full.height > 0 && full == clipped) return
            val scroll = generateSequence(node.parent) { it.parent }.firstOrNull {
                it.config.getOrNull(SemanticsActions.ScrollBy) != null
            } ?: return
            val viewport = scroll.boundsInRoot
            check(viewport.width > 0 && viewport.height > 0)
            val up = full.bottom > viewport.bottom
            val missing = if (up) full.bottom - viewport.bottom else viewport.top - full.top
            val distance = (missing + 16f).coerceAtLeast(48f).coerceAtMost(viewport.height * 0.6f)
            val start = Offset(viewport.width * 0.1f, viewport.height * if (up) 0.8f else 0.2f)
            val end = start.copy(y = start.y + if (up) -distance else distance)
            events.put(JSONObject().put("target", node.id).put("attempt", attempt)
                .put("full", full.toString()).put("clipped", clipped.toString())
                .put("viewport", viewport.toString()).put("start", start.toString()).put("end", end.toString()))
            ui.onNode(SemanticsMatcher("actual scroll ancestor") { it.id == scroll.id }, useUnmergedTree = true)
                .performTouchInput { swipe(start, end, durationMillis = 600) }
        }
        ui.waitForIdle()
    }
}

/** Complete transformed layout bounds, matching the coordinate boundary of the existing strict oracle. */
internal fun maximumBounds1184(node: SemanticsNode, clip: Boolean): Rect {
    var coordinates = node.layoutInfo.coordinates
    val parent = coordinates.parentLayoutCoordinates
    var depth = 0
    while (coordinates.parentCoordinates != null && coordinates.parentCoordinates !== parent) {
        check(++depth <= 64)
        coordinates = checkNotNull(coordinates.parentCoordinates)
    }
    check(coordinates.isAttached)
    return coordinates.findRootCoordinates().localBoundingBoxOf(coordinates, clipBounds = clip)
}
