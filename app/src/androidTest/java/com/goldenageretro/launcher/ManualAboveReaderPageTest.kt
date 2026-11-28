/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Manual page's own scroll keeps the text being read still when what it shows above the reader's place changes
 * height (baseline 546; scroll anchoring): the real page modifiers ([manualReading] and [manualAboveReader]) in the
 * activity's view, with exact pixel heights written out here. A marker in the text records every position it is
 * placed at, so a correction even one frame late would be seen; the page moves by exactly the caption's line in the
 * same placement, its end stays its end, at the page's head the caption still pushes the text down as before, and
 * none of it is the reader's movement.
 */
@RunWith(AndroidJUnit4::class)
class ManualAboveReaderPageTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val caption = mutableIntStateOf(0)

    /** The marker's own coordinates, and every position it was placed at in the root (main thread). */
    private var marker: LayoutCoordinates? = null
    private val placed = mutableListOf<Float>()

    private fun Modifier.heightPx(px: Int) = layout { measurable, constraints ->
        val placeable = measurable.measure(constraints.copy(minHeight = px, maxHeight = px))
        layout(placeable.width, px) { placeable.place(0, 0) }
    }

    @Composable
    private fun Page(reading: ManualReading) {
        Column(Modifier.fillMaxWidth().heightPx(VIEWPORT).manualReading(reading)) {
            Box(Modifier.fillMaxWidth().heightPx(HEAD))
            Box(Modifier.manualAboveReader(reading).fillMaxWidth().heightPx(caption.intValue))
            Box(Modifier.fillMaxWidth().heightPx(BEFORE))
            Box(Modifier.fillMaxWidth().heightPx(MARKER).onGloballyPositioned {
                marker = it
                placed += it.positionInRoot().y
            })
            Box(Modifier.fillMaxWidth().heightPx(AFTER))
        }
    }

    /** A new page at [scroll] px (moved programmatically), with no caption; returns where the marker rests. */
    private fun page(scroll: Int): ManualReading {
        val reading = ManualReading(0)
        ui.runOnUiThread {
            caption.intValue = 0
            ui.activity.setContent { Page(reading) }
        }
        ui.waitForIdle()
        ui.runOnIdle { reading.scroll.dispatchRawDelta(scroll.toFloat()) }
        ui.waitForIdle()
        ui.runOnIdle { placed.clear() }
        return reading
    }

    private fun markerY(): Float = ui.runOnIdle { checkNotNull(marker) { "the marker is placed" }.positionInRoot().y }

    private fun showCaption(tall: Int) {
        ui.runOnIdle { caption.intValue = tall }
        ui.waitForIdle()
    }

    private fun scroll(reading: ManualReading) = ui.runOnIdle { reading.scroll.value }
    private fun max(reading: ManualReading) = ui.runOnIdle { reading.scroll.maxValue }
    private fun held(reading: ManualReading) = ui.runOnIdle { reading.heldStill }

    /** The marker rests within a pixel of [resting], and was never placed anywhere else since the page was shown. */
    private fun assertNeverMoved(resting: Float, moment: String) {
        assertEquals("the text is where it was $moment", resting, markerY(), EDGE_PX)
        val moved = ui.runOnIdle { placed.filter { abs(it - resting) > EDGE_PX } }
        assertTrue("the text never moved in any frame $moment (placed at $moved, resting $resting)", moved.isEmpty())
    }

    /** Neither the reader's intent nor the reader's movement: nothing to remember as reading. */
    private fun assertNotTheReaders(reading: ManualReading) = ui.runOnIdle {
        assertEquals("no reader intent", 0, reading.intents)
        assertEquals("no reader movement", 0, reading.moves)
        assertEquals("nothing the reader scrolled", 0f, reading.readerScrolled)
    }

    // 01
    @Test fun aCaptionAppearingAndLeavingAboveTheReaderNeverMovesTheTextInAnyFrame() {
        val reading = page(READING)
        assertEquals("prerequisite: the reader is past the band", READING, scroll(reading))
        val resting = markerY()
        val range = max(reading)
        showCaption(LINE)
        assertEquals("prerequisite: the caption took its line in the page", range + LINE, max(reading))
        assertNeverMoved(resting, "while the caption appeared")
        assertEquals("the page moved by exactly the caption's line", READING + LINE, scroll(reading))
        assertEquals("as the app's own movement", LINE.toFloat(), held(reading))
        showCaption(0)
        assertNeverMoved(resting, "once the caption left")
        assertEquals("the page is back exactly where it was, with no drift", READING, scroll(reading))
        assertEquals(0f, held(reading))
        assertNotTheReaders(reading)
    }

    // 02
    @Test fun theEndOfThePageStaysItsEnd() {
        val reading = page(Int.MAX_VALUE / 2)
        assertEquals("prerequisite: the reader is at the end", max(reading), scroll(reading))
        val resting = markerY()
        showCaption(LINE)
        assertNeverMoved(resting, "at the end while the caption appeared")
        assertEquals("still the end", max(reading), scroll(reading))
        showCaption(0)
        assertNeverMoved(resting, "at the end once the caption left")
        assertEquals("still the end", max(reading), scroll(reading))
        assertNotTheReaders(reading)
    }

    // 03
    @Test fun atThePagesHeadTheCaptionPushesTheTextDownAsBefore() {
        val reading = page(0)
        val resting = markerY()
        showCaption(LINE)
        assertEquals("the page stays at its head", 0, scroll(reading))
        assertEquals("the text moved down by the caption's line, as before", resting + LINE, markerY(), EDGE_PX)
        assertEquals("nothing was held", 0f, held(reading))
        showCaption(0)
        assertEquals("and back up once it left", resting, markerY(), EDGE_PX)
        assertNotTheReaders(reading)
    }

    // 04
    @Test fun theBandIsTheHeadUntilItsLastPixelLeavesTheView() {
        val head = page(HEAD - 1)
        val shown = markerY()
        showCaption(LINE)
        assertEquals("one pixel of the band in view: the page does not move", HEAD - 1, scroll(head))
        assertEquals("and the caption pushes the text down", shown + LINE, markerY(), EDGE_PX)
        val past = page(HEAD)
        val resting = markerY()
        showCaption(LINE)
        assertEquals("the band wholly out of view: the page moves with the caption", HEAD + LINE, scroll(past))
        assertNeverMoved(resting, "with the band wholly out of view")
    }

    private companion object {
        const val VIEWPORT = 600
        const val HEAD = 300
        const val BEFORE = 2_000
        const val MARKER = 50
        const val AFTER = 3_000

        /** One 15 sp caption line (47 px) and its 16 dp gap (42 px) on the 411 dp API 37 emulator (baseline 536). */
        const val LINE = 89

        /** Past the band, with the marker in view: 2,300 px into the content, so 300 px into the page. */
        const val READING = 2_000
        const val EDGE_PX = 1f
    }
}
