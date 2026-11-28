/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.semantics.SemanticsNode
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlin.math.abs

/** Authored expectations fixed before execution, matching baseline1180's tiny independent PNG manifest. */
internal data class LibraryVisualFixture(
    val source: String,
    val stem: String,
    val picture: String,
    val width: Int,
    val height: Int,
    val background: Int,
    val edition: String,
) {
    val title: String get() = PREFIX + edition + " Edition"

    companion object {
        private const val PREFIX = "GoldenAge QA - The Unreasonably Long Adventure Across Forgotten Arcade Worlds " +
            "and Hidden Mountain Kingdoms - "
        val markers = listOf(0xfff10b91.toInt(), 0xff11e76b.toInt(), 0xff19b7f3.toInt(), 0xfff3c117.toInt())
        val all = listOf(
            LibraryVisualFixture("Alpha QA.gbc", "Alpha QA", "portrait-qa.png", 240, 360,
                0xff6b274f.toInt(), "Portrait"),
            LibraryVisualFixture("Bravo QA.gbc", "Bravo QA", "landscape-qa.png", 360, 240,
                0xff315c49.toInt(), "Landscape"),
            LibraryVisualFixture("Zelda QA.gbc", "Zelda QA", "square-qa.png", 300, 300,
                0xff433875.toInt(), "Square"),
        )

        /** Compare complete transformed layout bounds with their clipped form, never with unscaled size. */
        fun wholeNode(node: SemanticsNode): JSONObject {
            val info = node.layoutInfo
            var outer = info.coordinates
            val parentLayout = outer.parentLayoutCoordinates
            var modifiers = 0
            while (outer.parentCoordinates != null && outer.parentCoordinates !== parentLayout) {
                assertTrue("bounded coordinate modifiers", ++modifiers <= 64)
                outer = checkNotNull(outer.parentCoordinates)
            }
            assertTrue("whole outer layout including modifiers", outer.isAttached &&
                outer.size.width == info.width && outer.size.height == info.height)
            val root = outer.findRootCoordinates()
            val viewport = Rect(0f, 0f, root.size.width.toFloat(), root.size.height.toFloat())
            val full = root.localBoundingBoxOf(outer, clipBounds = false)
            val clipped = root.localBoundingBoxOf(outer, clipBounds = true)
            val semantic = node.boundsInRoot
            geometryControls()
            assertTrue("whole transformed target: full=$full clipped=$clipped semantic=$semantic size=${node.size}",
                wholeGeometry(full, clipped, viewport) && semantic.width > 0 && semantic.height > 0 &&
                    semantic.left >= full.left - 1f && semantic.top >= full.top - 1f &&
                    semantic.right <= full.right + 1f && semantic.bottom <= full.bottom + 1f)
            return JSONObject().put("fullRoot", full.toString()).put("clippedRoot", clipped.toString())
                .put("semanticRoot", semantic.toString()).put("layoutSize", outer.size.toString())
        }

        private fun wholeGeometry(full: Rect, clipped: Rect, viewport: Rect): Boolean =
            full.width > 0 && full.height > 0 && full.left >= viewport.left && full.top >= viewport.top &&
                full.right <= viewport.right && full.bottom <= viewport.bottom &&
                abs(full.left - clipped.left) <= 1f && abs(full.top - clipped.top) <= 1f &&
                abs(full.right - clipped.right) <= 1f && abs(full.bottom - clipped.bottom) <= 1f

        private fun geometryControls() {
            val viewport = Rect(0f, 0f, 200f, 200f)
            val scaled = Rect(10.5f, 15.5f, 90.5f, 135.5f)
            assertTrue("scaled complete rectangle passes identical predicate", wholeGeometry(scaled, scaled, viewport))
            assertFalse("2px clipping fails identical predicate",
                wholeGeometry(scaled, scaled.copy(right = scaled.right - 2f), viewport))
            val outside = scaled.translate(-20f, 0f)
            assertFalse("off-viewport rectangle fails identical predicate", wholeGeometry(outside, outside, viewport))
        }
    }
}
