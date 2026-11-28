/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the Manual shows above the reader's place (baseline 546): a change in the captions' height is taken, once, by
 * the page's own measurement only while the reader's view starts at or below the captions' top, so the text being read
 * never moves; with the captions in view it pushes the topics down as before; a change the measurement did not take is
 * dropped; captions that left count again only from their next measurement. Heights are the API 37 emulator's caption
 * line: 47 px of 15 sp text plus the 42 px gap (baseline 536), written out here.
 */
class ManualAboveReaderTest {
    private val captionTop = 336

    /** Captions measured empty and placed at [captionTop]: the page's resting state. */
    private fun resting() = ManualAboveReader().apply {
        measured(0)
        placed(captionTop)
    }

    // 01
    @Test fun aCaptionAppearingAboveTheReaderMovesThePageByItsHeight() {
        val above = resting()
        above.measured(LINE)
        assertEquals("the page moves by the caption's line", LINE, above.shift(READING))
        assertEquals("taken once", 0, above.shift(READING))
    }

    // 02
    @Test fun aCaptionLeavingAboveTheReaderMovesThePageBackByItsHeight() {
        val above = resting()
        above.measured(LINE)
        above.shift(READING)
        above.placed(captionTop)
        above.measured(0)
        assertEquals("the page moves back by the caption's line", -LINE, above.shift(READING + LINE))
    }

    /** October 14: a restore notice showing over a place saved without it is taken at once, and its leaving too. */
    @Test fun aRestoreNoticeOverAPlaceSavedWithoutItIsTakenAtOnceAndItsLeavingToo() {
        val above = ManualAboveReader().apply { restoredFrom(0) }
        above.measured(LINE)
        assertEquals("nothing before the captions are placed", 0, above.takeRestored(READING))
        assertEquals("the first measurement owes its height and moves nothing", 0, above.shift(READING))
        above.placed(captionTop)
        assertEquals("at the pre-draw the text returns: the notice's line", LINE, above.takeRestored(READING))
        assertEquals("taken once", 0, above.takeRestored(READING + LINE))
        above.measured(0)
        assertEquals("the notice leaving moves the page back by its line, not by nothing", -LINE,
            above.shift(READING + LINE))
    }

    @Test fun aPlaceSavedWithACaptionThatIsGoneReturnsByItsLine() {
        val above = ManualAboveReader().apply { restoredFrom(LINE) }
        above.measured(0)
        above.placed(captionTop)
        assertEquals("the caption the place was saved with is gone: back by its line", -LINE, above.takeRestored(READING))
        assertEquals("what is saved next is the height now", 0, above.heightToSave())
    }

    @Test fun aRestoreAtThePagesHeadOrGivenUpMovesNothing() {
        val head = ManualAboveReader().apply { restoredFrom(0) }
        head.measured(LINE)
        head.placed(captionTop)
        assertEquals("with the captions in view nothing is taken", 0, head.takeRestored(captionTop - 1))
        val given = ManualAboveReader().apply { restoredFrom(0) }
        given.measured(LINE)
        given.placed(captionTop)
        given.forgetRestored()
        assertEquals("the reader moved first: nothing old is applied", 0, given.takeRestored(READING))
        assertEquals("unknown saved height: as before", 0, ManualAboveReader().apply {
            restoredFrom(null); measured(LINE); placed(captionTop)
        }.takeRestored(READING))
    }

    // 03
    @Test fun withTheCaptionsInViewTheyPushTheTopicsDownAsBefore() {
        val above = resting()
        above.measured(LINE)
        assertEquals("at the page's head nothing is taken", 0, above.shift(0))
        above.placed(captionTop)
        above.measured(0)
        assertEquals("nor while the band is still in view", 0, above.shift(captionTop - 1))
    }

    // 04
    @Test fun aViewStartingExactlyAtTheCaptionsTopIsPastTheBand() {
        val above = resting()
        above.measured(LINE)
        assertEquals("the band is wholly out of view: the text below is held still", LINE, above.shift(captionTop))
    }

    // 05
    @Test fun nothingIsTakenBeforeTheCaptionsWerePlaced() {
        val above = ManualAboveReader()
        above.measured(0)
        above.measured(LINE)
        assertEquals("no known place in the page, no movement", 0, above.shift(READING))
    }

    // 06
    @Test fun theFirstMeasurementIsNotAChange() {
        val above = ManualAboveReader()
        above.placed(captionTop)
        above.measured(LINE)
        assertEquals("captions first measured with a line take nothing", 0, above.shift(READING))
    }

    // 07
    @Test fun aChangeTheMeasurementDidNotTakeIsDroppedAtTheNextPlacement() {
        val above = resting()
        above.measured(LINE)
        above.placed(captionTop)
        assertEquals("never applied later", 0, above.shift(READING))
    }

    // 08
    @Test fun changesWithinOneMeasurementAddUp() {
        val above = resting()
        above.measured(NOTICE)
        above.measured(NOTICE + LINE)
        assertEquals("a notice and a status in one pass", NOTICE + LINE, above.shift(READING))
    }

    // 09
    @Test fun captionsThatLeftCountOnlyFromTheirNextMeasurement() {
        val above = resting()
        above.measured(LINE)
        above.left()
        above.measured(0)
        assertEquals("nothing from before they left", 0, above.shift(READING))
        above.placed(captionTop)
        above.measured(LINE)
        assertEquals("their next change counts again", LINE, above.shift(READING))
    }

    // 10 (root, device finding): a restore notice already showing when the Manual is composed again over a restored
    // place, which then leaves: no frame saw it grow, so its leaving nets to nothing and the place comes back exactly.
    @Test fun aNoticeShowingWhenFirstMeasuredThatLeavesNetsToNothing() {
        val above = ManualAboveReader()
        above.measured(NOTICE)
        assertEquals("not placed yet: nothing moves", 0, above.shift(READING))
        above.placed(captionTop)
        above.measured(0)
        assertEquals("its leaving over the restored place moves nothing", 0, above.shift(READING))
    }

    // 11 (root): the first height stays owed only while above the reader; a caption first in view at the head owes
    // nothing, so its later leaving above the scrolled reader is held still as any leaving is.
    @Test fun aCaptionThatGrewInViewAndLeftAboveTheReaderIsStillHeld() {
        val above = resting()
        above.measured(LINE)
        assertEquals("growing in view at the page's head is not taken", 0, above.shift(0))
        above.placed(captionTop)
        above.measured(0)
        assertEquals("leaving once the reader is past it is held still", -LINE, above.shift(READING))
    }

    private companion object {
        /** One 15 sp caption line (47 px) and the panel's 16 dp gap (42 px) at 2.625 density. */
        const val LINE = 89

        /** A two-line restore notice with its gap. */
        const val NOTICE = 136

        /** A reading position well past the search band. */
        const val READING = 24_652
    }
}
