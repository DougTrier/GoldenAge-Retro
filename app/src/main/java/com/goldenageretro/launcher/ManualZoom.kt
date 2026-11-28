/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize

/** A manual page's picture size, in pixels. */
internal data class PageSize(val width: Int, val height: Int)

/**
 * One manual page's zoom and position in the full-screen reader (Doug, 2026-09-27: "open up full so it is readable";
 * pinch to zoom, drag to move, a double tap in or back out, "a zoom in / zoom out", and "smaller too so we can fit in
 * the screen"). At zoom 1 the page fills the screen's width; the smallest zoom shows the whole page; a page larger than
 * the screen moves within its own edges, a smaller one is centred. Zoom is 0 until the page is measured, then the whole
 * page. One per page, in memory; the screen's measured [IntSize] and the page's [PageSize] are handed to each step.
 */
internal class ManualZoom {
    /** The zoom: 0 until fitted, then between the whole page and [MAX]. */
    var zoom by mutableFloatStateOf(0f)
        private set

    /** Where the page's top-left corner is drawn. */
    var offset by mutableStateOf(Offset.Zero)
        private set

    /** Moves the page's corner to [to], within its edges when larger than the screen, centred when smaller. */
    fun move(to: Offset, box: IntSize, page: PageSize?) {
        if (page == null) return
        val w = box.width * zoom
        val h = pageHeight(box, page) * zoom
        fun axis(v: Float, size: Float, screen: Int) =
            if (size <= screen) (screen - size) / 2 else v.coerceIn(screen - size, 0f)
        offset = Offset(axis(to.x, w, box.width), axis(to.y, h, box.height))
    }

    /** The page or the screen was measured: a page not yet fitted shows whole; the position stays within its edges. */
    fun fit(box: IntSize, page: PageSize?) {
        if (zoom == 0f && page != null && box.height > 0) zoom = smallest(box, page)
        move(offset, box, page)
    }

    /** Zoom by [factor] about the screen's centre: the buttons and L2/R2. */
    fun zoomBy(factor: Float, box: IntSize, page: PageSize?) {
        if (page == null || zoom == 0f) return
        val next = (zoom * factor).coerceIn(smallest(box, page), MAX)
        val centre = Offset(box.width / 2f, box.height / 2f)
        val at = (offset - centre) * (next / zoom) + centre
        zoom = next
        move(at, box, page)
    }

    /** A pinch by [factor] about [centroid], moved by [pan]: the point under the fingers stays under them. */
    fun pinch(centroid: Offset, pan: Offset, factor: Float, box: IntSize, page: PageSize?) {
        val next = (zoom * factor).coerceIn(smallest(box, page), MAX)
        val at = (offset - centroid) * (next / zoom) + centroid
        zoom = next
        move(at + pan, box, page)
    }

    /** A double tap at [tap]: in to read, or back out to the whole page. */
    fun doubleTap(tap: Offset, box: IntSize, page: PageSize?) {
        val whole = smallest(box, page)
        val next = if (zoom > whole * WHOLE_PAGE_MARGIN) whole else maxOf(1f, whole * DOUBLE_TAP)
        val at = (offset - tap) * (next / zoom) + tap
        zoom = next
        move(at, box, page)
    }

    /** The D-pad's up or down: the page moves a share of the screen's height. */
    fun scroll(up: Boolean, box: IntSize, page: PageSize?) {
        val step = box.height * PAN_STEP
        move(offset + Offset(0f, if (up) step else -step), box, page)
    }

    companion object {
        const val MAX = 4f
        const val DOUBLE_TAP = 2.5f

        /** One press of Zoom in or Zoom out. */
        const val STEP = 1.5f

        /** A D-pad press moves the page this share of the screen. */
        const val PAN_STEP = 0.35f

        /** A zoom this close to the whole page counts as the whole page. */
        private const val WHOLE_PAGE_MARGIN = 1.01f

        /** The page's height at zoom 1, fitted to the screen's width; 0 with no page. */
        fun pageHeight(box: IntSize, page: PageSize?): Float =
            page?.let { box.width.toFloat() * it.height / it.width.coerceAtLeast(1) } ?: 0f

        /** The smallest zoom: the whole page on the screen, never above 1. */
        fun smallest(box: IntSize, page: PageSize?): Float {
            val height = pageHeight(box, page)
            return if (height > 0f && box.height > 0) minOf(1f, box.height / height) else 1f
        }
    }
}
