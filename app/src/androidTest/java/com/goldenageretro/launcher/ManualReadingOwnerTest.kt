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
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Manual's reading-position owner (baseline 171; INV-19/20/21/22/52/90/96): the position wanted is saved while it
 * waits, even when the scroll has been clamped to a passing, shorter range; it is applied once, at the first pre-draw
 * after a real measurement, clamped to that range; nothing is applied before; the reader's own scrolling wins; a later
 * resize never replays it; and a disposed owner's listener never acts. Pixel values are the emulator's own (a 672 px
 * viewport with range 93 passing, then 624 px with range 141; baseline 166 diagnostics), written out here. The
 * Compose cases host the real owner and pre-draw listener in the activity's view with exact pixel heights.
 */
@RunWith(AndroidJUnit4::class)
class ManualReadingOwnerTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val viewport = mutableIntStateOf(0)
    private val content = mutableIntStateOf(0)
    private val settling = mutableStateOf(true)

    private fun Modifier.heightPx(px: Int) = layout { measurable, constraints ->
        val placeable = measurable.measure(constraints.copy(minHeight = px, maxHeight = px))
        layout(placeable.width, px) { placeable.place(0, 0) }
    }

    @Composable
    private fun Host(reading: ManualReading) {
        if (settling.value) SettleManualReading(reading)
        BasicText(DRAWN)
        Column(Modifier.fillMaxWidth().heightPx(viewport.intValue).verticalScroll(reading.scroll)) {
            Box(Modifier.fillMaxWidth().heightPx(content.intValue))
        }
    }

    private fun host(reading: ManualReading, viewportPx: Int, contentPx: Int, settle: Boolean) {
        viewport.intValue = viewportPx
        content.intValue = contentPx
        settling.value = settle
        ui.runOnUiThread { ui.activity.setContent { Host(reading) } }
        ui.waitForIdle()
    }

    private fun resize(viewportPx: Int, contentPx: Int) {
        ui.runOnIdle { viewport.intValue = viewportPx; content.intValue = contentPx }
        ui.waitForIdle()
    }

    // The saver keeps the place and, since October 14, the captions' height it was taken with; the place comes first.
    private fun saved(reading: ManualReading): Int? =
        with(ManualReading.Saver) { SaverScope { true }.save(reading) }?.first()

    // 01
    @Test fun thePositionWantedIsSavedEvenWhileTheScrollIsClamped() {
        val reading = ManualReading(141)
        host(reading, 672, 765, settle = false)
        assertEquals("prerequisite: the passing 672 px viewport clamps the scroll to 93", 93, reading.scroll.value)
        assertEquals("the position still wanted, 141, is what is saved", 141, saved(reading))
    }

    // 02
    @Test fun repeatedRecreationBeforeSettlingKeepsThePositionWanted() {
        val first = ManualReadingRestore(141)
        val second = ManualReadingRestore(first.saved(93))
        assertEquals("a second save before settling still keeps 141", 141, second.saved(50))
        assertEquals("the saver round trip restores the scroll at 141", 141,
            ManualReading.Saver.restore(intArrayOf(141, 0))?.scroll?.value)
    }

    // 03
    @Test fun aSettledReadingSavesWhereTheReaderIs() {
        val restore = ManualReadingRestore(141)
        restore.settle(624, 141, 93)
        assertEquals("once settled, where the reader is is saved", 120, restore.saved(120))
    }

    // 04
    @Test fun nothingIsAppliedBeforeTheViewportIsMeasured() {
        val restore = ManualReadingRestore(141)
        assertNull("nothing is applied before the viewport is measured", restore.settle(0, 141, 0))
        assertFalse("the position is still wanted", restore.settled)
    }

    // 05
    @Test fun nothingIsAppliedBeforeTheRangeIsKnown() {
        val restore = ManualReadingRestore(141)
        assertNull("nothing is applied before the range is known", restore.settle(624, Int.MAX_VALUE, 141))
        assertFalse("the position is still wanted", restore.settled)
    }

    // 06
    @Test fun theFirstMeasuredPreDrawRestoresOnce() {
        val restore = ManualReadingRestore(141)
        assertEquals("from 93 the change is 48", 48f, restore.settle(624, 141, 93))
        assertTrue("then it is settled", restore.settled)
        assertNull("and applied only once", restore.settle(624, 141, 93))
    }

    // 07
    @Test fun aPositionBeyondTheRangeIsClampedToIt() {
        val restore = ManualReadingRestore(300)
        assertEquals("a position beyond the range is clamped to it: 93 to 141 is 48", 48f, restore.settle(624, 141, 93))
    }

    // 08
    @Test fun theTopAndAPageThatFitsAreValid() {
        assertEquals("the top needs no change", 0f, ManualReadingRestore(0).settle(624, 141, 0))
        assertEquals("a page that fits stays at the top", 0f, ManualReadingRestore(141).settle(624, 0, 0))
        assertEquals("a negative position is kept as the top", 0, ManualReadingRestore(-5).saved(0))
    }

    // 09
    @Test fun theReadersOwnScrollingWins() {
        val restore = ManualReadingRestore(141)
        restore.readerMoved()
        assertNull("the reader scrolling first wins", restore.settle(624, 141, 37))
        assertEquals("and where they are is saved", 37, restore.saved(37))
    }

    // 10
    @Test fun thePositionIsAppliedAtTheFirstMeasuredPreDraw() {
        val reading = ManualReading(141)
        host(reading, 0, 0, settle = true)
        assertTrue("prerequisite: the page draws while unmeasured", ui.onNodeWithText(DRAWN).isDisplayed())
        assertFalse("an unmeasured page waits", reading.restore.settled)
        resize(624, 765)
        assertEquals("the wanted position is applied at the first measured pre-draw", 141, reading.scroll.value)
        assertTrue("and then it is settled", reading.restore.settled)
    }

    // 11
    @Test fun aLaterResizeNeverReplaysTheOldPosition() {
        val reading = ManualReading(141)
        host(reading, 0, 0, settle = true)
        resize(624, 765)
        assertEquals("prerequisite: restored to 141", 141, reading.scroll.value)
        resize(624, 674)
        assertEquals("prerequisite: a shorter page clamps to 50", 50, reading.scroll.value)
        resize(624, 765)
        assertEquals("a later resize never replays the old position", 50, reading.scroll.value)
    }

    // 12
    @Test fun aDisposedOwnersListenerNeverActs() {
        val reading = ManualReading(141)
        host(reading, 0, 0, settle = true)
        ui.runOnIdle { settling.value = false }
        ui.waitForIdle()
        resize(624, 765)
        assertTrue("prerequisite: the page draws measured", ui.onNodeWithText(DRAWN).isDisplayed())
        assertFalse("a disposed owner's listener never settles", reading.restore.settled)
        assertEquals("and never moves the page", 0, reading.scroll.value)
    }

    private companion object {
        const val DRAWN = "manual reading host"
    }
}
