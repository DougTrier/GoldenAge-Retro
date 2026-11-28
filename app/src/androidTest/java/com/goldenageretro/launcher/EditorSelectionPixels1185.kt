/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.ceil
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Independent compositor components; never derives the painted handle from the logical caret offset. */
internal object EditorSelectionPixels1185 {
    data class SelectionMarks1185(val caret: List<Rect>, val handle: List<Rect>) {
        fun json(): JSONObject = JSONObject().put("carets", boxes(caret)).put("handles", boxes(handle))
        private fun boxes(values: List<Rect>): JSONArray = JSONArray().apply {
            values.forEach { put(JSONArray(listOf(it.left, it.top, it.right, it.bottom))) }
        }
    }

    fun measure(bitmap: Bitmap, field: Rect, viewport: Rect, focus: Int, handle: Int,
        density: Float): SelectionMarks1185 {
        require(bitmap.width * bitmap.height <= 4_500_000)
        return SelectionMarks1185(components(bitmap, field, focus, density),
            components(bitmap, viewport, handle, density))
    }

    fun aligned(marks: SelectionMarks1185, density: Float) {
        assertEquals("INCOMPLETE: unique painted caret required", 1, marks.caret.size)
        assertEquals("INCOMPLETE: unique painted handle required", 1, marks.handle.size)
        val caret = marks.caret.single()
        val handle = marks.handle.single()
        assertTrue("INCOMPLETE: thin tall caret required", caret.width() <= ceil(3 * density + 2) &&
            caret.height() >= 10 * density)
        assertTrue("INCOMPLETE: whole native handle shape required", handle.width() in
            (10 * density).toInt()..ceil(40 * density).toInt() && handle.height() >= 10 * density)
        val tolerance = ceil(4 * density)
        assertTrue("painted handle tip must attach to caret: $caret / $handle, tolerance=$tolerance",
            abs(caret.exactCenterX() - handle.exactCenterX()) <= tolerance &&
                abs(caret.bottom - handle.top) <= tolerance)
    }

    fun handles(bitmap: Bitmap, popup: Rect, color: Int, density: Float): List<Rect> {
        require(bitmap.width * bitmap.height <= 4_500_000)
        return components(bitmap, popup, color, density)
    }

    fun components(bitmap: Bitmap, region: Rect, color: Int, density: Float): List<Rect> {
        require(region.left >= 0 && region.top >= 0 && region.right <= bitmap.width &&
            region.bottom <= bitmap.height && region.width() > 0 && region.height() > 0)
        val width = region.width()
        val pixels = IntArray(width * region.height())
        bitmap.getPixels(pixels, 0, width, region.left, region.top, width, region.height())
        val selected = BooleanArray(pixels.size) { close(pixels[it], color) }
        val queue = IntArray(pixels.size)
        val result = mutableListOf<Rect>()
        for (start in selected.indices) if (selected[start]) {
            val (used, bounds) = flood(start, selected, queue, width, region)
            if (used >= maxOf(4, (4 * density * density).toInt())) result.add(bounds)
        }
        return result
    }

    private fun flood(start: Int, selected: BooleanArray, queue: IntArray, width: Int,
        region: Rect): Pair<Int, Rect> {
        var used = 1
        var cursor = 0
        queue[0] = start
        selected[start] = false
        val bounds = Rect()
        while (cursor < used) {
            val point = queue[cursor++]
            val x = point % width
            val y = point / width
            bounds.union(region.left + x, region.top + y, region.left + x + 1, region.top + y + 1)
            for (next in intArrayOf(point - 1, point + 1, point - width, point + width)) {
                if (next in selected.indices && selected[next] &&
                    abs(next % width - x) + abs(next / width - y) == 1) {
                    selected[next] = false
                    queue[used++] = next
                }
            }
        }
        return used to bounds
    }

    private fun close(pixel: Int, target: Int): Boolean = (0..2).all { channel ->
        abs((pixel shr (channel * 8) and 255) - (target shr (channel * 8) and 255)) <= 3
    }
}
