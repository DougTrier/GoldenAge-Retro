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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/** Fixture-specific heading admission; a matching panel border cannot stand in for text. */
internal object EditorHeadingPixels1185 {
    fun requireHeading(bitmap: Bitmap, roi: Rect, color: Int, density: Float) {
        controls()
        val marks = EditorSelectionPixels1185.components(bitmap, roi, color, density)
        assertTrue("precondition: distinct painted heading glyphs required: $marks in $roi",
            hasGlyphs(marks, roi))
    }

    private fun hasGlyphs(marks: List<Rect>, roi: Rect): Boolean = marks.size >= 2 &&
        marks.none { it.width() * 10 >= roi.width() * 9 } &&
        marks.any { it.height() * 2 >= roi.height() }

    private fun controls() {
        val roi = Rect(83, 68, 296, 118)
        val border = Rect(83, 98, 296, 101)
        assertFalse("observed full-width three-row border must fail", hasGlyphs(listOf(border), roi))
        assertFalse("missing heading must fail", hasGlyphs(emptyList(), roi))
        assertFalse("tiny fragments must fail", hasGlyphs(listOf(Rect(90, 80, 94, 84),
            Rect(100, 80, 104, 84)), roi))
        assertFalse("two full-width strokes must fail", hasGlyphs(listOf(border,
            Rect(83, 108, 296, 111)), roi))
    }
}
