/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

/**
 * What the Manual shows above the reader's place, kept from moving the text being read (baseline 546; scroll
 * anchoring as browsers do it): the place's captions under the search band ("Keeping your place…", a restore notice),
 * which appear and leave by themselves. The page's scroll keeps a pixel offset, so without this each of them moved
 * everything below it by its height while the scroll stayed: the text under the reader jumped, the end stopped being
 * the end, and a place taken while one showed was off by its height once it left (baseline 536 D2).
 *
 * Its height as last measured and its top in the page as last placed are kept here. A change of height measured while
 * that top lies at or above the viewport's top (the reader is past the search band) moves everything being read by the
 * same amount, so it is taken once by the page's own measurement and the page moves by it in the same frame
 * ([ManualReading.holdTextStill]). With the band in view, at the page's head, nothing is taken: the captions push the
 * topics down as they always have, as a browser does at scroll offset zero. A change the page's measurement did not
 * take before the captions were placed again is dropped, never applied later; once they leave, nothing they measured
 * counts again. Main thread only.
 */
internal class ManualAboveReader {
    private var height: Int? = null
    private var top: Int? = null
    private var change = 0

    // The height the captions already had when first measured, which no frame saw grow: a restore notice showing as the
    // Manual is composed again, over a place remembered without it. It stays owed, never dropped at placement, until a
    // page measurement with the captions placed above the reader takes it with whatever changed since; so a notice that
    // shows and then leaves over a restored place nets to nothing and the place comes back exactly (root's device
    // finding, baseline 546: the middle of the Manual came back 89 px short).
    private var owed = 0

    // The captions' height when a restored place was saved (October 14), until a pre-draw with the captions placed takes
    // the difference at once ([takeRestored]); null when nothing was restored or it was taken or given up.
    private var restoredHeight: Int? = null

    /** A place restored from a recreation was saved while the captions were [saved] tall; null if unknown. */
    fun restoredFrom(saved: Int?) { restoredHeight = saved?.coerceAtLeast(0) }

    /** The captions' height to save with the place: the restored one still owed, else as measured now. */
    fun heightToSave(): Int = restoredHeight ?: height ?: 0

    /**
     * Taken once, at a pre-draw after a restore with the captions placed: how far the page must move so the text is
     * where it was when the place was saved, the captions' height now less their height then (INV-526: a restore notice
     * showing over a remembered place never moves the text being read). With the captions in view at the page's head,
     * nothing is taken, as for any change there. Once taken, the first height is no longer owed, so the notice
     * leaving later is taken like any change and the text stays where it is. 0 while the captions are not yet placed.
     */
    fun takeRestored(scroll: Int): Int {
        val saved = restoredHeight ?: return 0
        val placedTop = top ?: return 0
        restoredHeight = null
        if (placedTop > scroll) return 0
        owed = 0
        return (height ?: 0) - saved
    }

    /** A stable content position with the transient status region omitted. */
    fun positionWithoutCaption(scroll: Int): Int {
        val start = top ?: return scroll
        return scroll - (scroll - start).coerceIn(0, height ?: 0)
    }

    /** Reapply the current status region when it would be above that content. */
    fun positionWithCaption(position: Int): Int =
        if (position > 0 && top?.let { position >= it } == true) position + (height ?: 0) else position

    /** The reader moved before the restore was taken: their position wins, and nothing old is applied over it. */
    fun forgetRestored() { restoredHeight = null }

    /** The captions' height, measured now: a change from the last measured height waits for the page to take it. */
    fun measured(tall: Int) {
        val last = height
        if (last == null) owed += tall else change += tall - last
        height = tall
    }

    /**
     * The captions' top in the page (scroll-independent), placed now; a change not taken by now is dropped (an owed
     * first height is kept).
     */
    fun placed(at: Int) {
        top = at
        change = 0
    }

    /** The captions left the page: nothing they measured or where they were counts again. */
    fun left() {
        height = null
        top = null
        change = 0
        owed = 0
    }

    /**
     * Taken once: how far the page must move for a change measured since it was last taken, when the reader's view
     * starts at [scroll] at or below the captions' top; 0 with the captions in view or never placed. An owed first
     * height is taken only together with a later change, so it never moves the page by itself.
     */
    fun shift(scroll: Int): Int {
        val placedTop = top
        val taken = when {
            // Not placed yet: nothing is known about where they are, so an owed first height stays owed.
            placedTop == null -> 0
            // In view at the page's head: they push the topics down, as they always have, and owe nothing.
            placedTop > scroll -> { owed = 0; 0 }
            change != 0 -> change + owed.also { owed = 0 }
            else -> 0
        }
        change = 0
        return taken
    }
}

/**
 * Marks the Manual's captions above the reader's place (baseline 546): one such region per page. Its height is told
 * to [ManualReading.above] each time it is measured, its top in the page each time it is placed, and that it left
 * when it leaves; it changes no layout, focus or semantics.
 */
internal fun Modifier.manualAboveReader(reading: ManualReading): Modifier = this then ManualAboveReaderElement(reading)

private data class ManualAboveReaderElement(val reading: ManualReading) :
    ModifierNodeElement<ManualAboveReaderNode>() {
    override fun create() = ManualAboveReaderNode(reading)

    override fun update(node: ManualAboveReaderNode) = node.replace(reading)
}

private class ManualAboveReaderNode(private var reading: ManualReading) : Modifier.Node(), LayoutAwareModifierNode,
    GlobalPositionAwareModifierNode {
    /** Another page's reading takes over: the old page forgets these captions. */
    fun replace(next: ManualReading) {
        if (next === reading) return
        reading.above.left()
        reading = next
    }

    override fun onRemeasured(size: IntSize) = reading.above.measured(size.height)

    // In the page's own coordinates: where the viewport shows it, plus how far the page is scrolled as placed.
    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val page = reading.viewport?.takeIf { it.isAttached && coordinates.isAttached } ?: return
        val shown = page.localPositionOf(coordinates, Offset.Zero).y
        reading.above.placed(shown.roundToInt() + reading.scroll.value)
    }

    override fun onDetach() = reading.above.left()
}
