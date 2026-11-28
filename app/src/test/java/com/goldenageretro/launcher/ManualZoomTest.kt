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
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

/** INV-869: one manual page's zoom and position in the full-screen reader. */
class ManualZoomTest {
    private val view = ManualZoom()

    /** A portrait screen, and a page three times as tall as it is wide. */
    private val box = IntSize(1000, 2000)
    private val tall = PageSize(1000, 3000)
    private val eps = 0.01f

    private fun assertAt(x: Float, y: Float) {
        assertEquals("x", x, view.offset.x, eps)
        assertEquals("y", y, view.offset.y, eps)
    }

    @Test
    fun aPageFitsTheScreensWidthAndItsSmallestZoomShowsItWhole() {
        assertEquals(3000f, ManualZoom.pageHeight(box, tall), eps)
        assertEquals(2000f / 3000f, ManualZoom.smallest(box, tall), eps)
        assertEquals("a short page is never zoomed above 1 to fit", 1f,
            ManualZoom.smallest(box, PageSize(1000, 500)), eps)
        assertEquals("no page, no height", 0f, ManualZoom.pageHeight(box, null), eps)
        assertEquals(1f, ManualZoom.smallest(box, null), eps)
    }

    @Test
    fun aMeasuredPageShowsWholeAndCentredAcross() {
        assertEquals("0 until measured", 0f, view.zoom, eps)
        view.fit(IntSize(1000, 0), tall)
        assertEquals("not fitted before the screen has a height", 0f, view.zoom, eps)
        view.fit(box, tall)
        assertEquals(2000f / 3000f, view.zoom, eps)
        // 666.7 wide on a 1000-wide screen: centred across; exactly the screen's height: at its top.
        assertAt((1000f - 1000f * 2 / 3) / 2, 0f)
    }

    @Test
    fun aPageLargerThanTheScreenMovesOnlyWithinItsEdges() {
        view.fit(box, tall)
        view.zoomBy(3f, box, tall)
        assertEquals(2f, view.zoom, eps)
        view.move(Offset(500f, 500f), box, tall)
        assertAt(0f, 0f)
        view.move(Offset(-5000f, -9000f), box, tall)
        // 2000 x 6000 on 1000 x 2000: the far edges stop at the screen's.
        assertAt(-1000f, -4000f)
    }

    @Test
    fun zoomStaysBetweenTheWholePageAndTheMostAndKeepsTheCentreStill() {
        view.fit(box, tall)
        view.zoomBy(100f, box, tall)
        assertEquals(ManualZoom.MAX, view.zoom, eps)
        view.zoomBy(0.001f, box, tall)
        assertEquals(2000f / 3000f, view.zoom, eps)
        view.zoomBy(1.5f, box, tall)
        // From the whole page, centred across at 166.7: the screen's centre (500, 1000) stays on the same point.
        assertAt(0f, -500f)
    }

    @Test
    fun noZoomStepBeforeThePageIsFittedOrWithoutAPage() {
        view.zoomBy(2f, box, tall)
        assertEquals("not fitted yet", 0f, view.zoom, eps)
        view.fit(box, tall)
        view.zoomBy(2f, box, null)
        assertEquals("no page", 2000f / 3000f, view.zoom, eps)
    }

    @Test
    fun aDoubleTapZoomsInToReadAndBackOutToTheWholePage() {
        view.fit(box, tall)
        view.doubleTap(Offset(500f, 1000f), box, tall)
        assertEquals("in: the whole page times 2.5, never below 1", maxOf(1f, 2f / 3f * ManualZoom.DOUBLE_TAP),
            view.zoom, eps)
        view.doubleTap(Offset(500f, 1000f), box, tall)
        assertEquals("out: the whole page", 2000f / 3000f, view.zoom, eps)
    }

    @Test
    fun aPinchKeepsThePointUnderTheFingersAndMovesWithThem() {
        view.fit(box, tall)
        view.zoomBy(3f, box, tall)
        view.move(Offset(-400f, -1000f), box, tall)
        view.pinch(centroid = Offset(500f, 500f), pan = Offset(0f, 0f), factor = 1.5f, box, tall)
        assertEquals(3f, view.zoom, eps)
        // (corner - fingers) scaled by 1.5 about the fingers: (-400-500)*1.5+500, (-1000-500)*1.5+500.
        assertAt(-850f, -1750f)
        view.pinch(centroid = Offset(500f, 500f), pan = Offset(100f, 0f), factor = 1f, box, tall)
        assertAt(-750f, -1750f)
    }

    @Test
    fun theDpadMovesAShareOfTheScreenUpOrDown() {
        view.fit(box, tall)
        view.zoomBy(3f, box, tall)
        view.move(Offset(0f, -2000f), box, tall)
        view.scroll(up = false, box, tall)
        assertAt(0f, -2000f - 2000f * ManualZoom.PAN_STEP)
        view.scroll(up = true, box, tall)
        assertAt(0f, -2000f)
    }
}
