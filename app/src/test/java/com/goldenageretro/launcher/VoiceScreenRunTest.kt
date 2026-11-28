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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, baseline 248 C2: the voice screen's runs and the game read under way. */
class VoiceScreenRunTest {
    private val run = VoiceScreenRun(visible = true)

    @Test
    fun aReadPublishesOnlyInTheRunItBeganIn() {
        val read = checkNotNull(run.readBegins())
        assertTrue(run.owns(read))
        run.stopped()
        assertFalse("hidden: nothing publishes", run.owns(read))
        run.started()
        assertFalse("a stop between: never after it", run.owns(read))
    }

    @Test
    fun aFinishedReadCheckedAfterAStopAndAStartDoesNotPublish() {
        // The screen checks again after the read has ended: a stop and start between, with nothing redone, still count.
        val read = checkNotNull(run.readBegins())
        run.readEnds(read)
        run.stopped()
        run.started()
        assertEquals("nothing was owed", 0, run.rereads)
        assertFalse(run.owns(read))
    }

    @Test
    fun aReadDoesNotPublishOnceTheScreenHasGoneEvenWithoutAStop() {
        val read = checkNotNull(run.readBegins())
        run.disposed()
        assertFalse(run.owns(read))
    }

    @Test
    fun aReadInterruptedByAStopIsMadeAgainOnTheNextStart() {
        val read = checkNotNull(run.readBegins())
        run.stopped()
        assertTrue("owed", run.interrupted)
        run.started()
        assertFalse(run.interrupted)
        assertEquals("made once more", 1, run.rereads)
        run.readEnds(read)
    }

    @Test
    fun aStopWithNoReadUnderWayOwesNothing() {
        val read = checkNotNull(run.readBegins())
        run.readEnds(read)
        run.stopped()
        assertFalse(run.interrupted)
        run.started()
        assertEquals("nothing redone", 0, run.rereads)
        assertEquals(1, run.stops)
    }

    @Test
    fun aReadThatCannotBeginWhileHiddenIsOwed() {
        run.stopped()
        assertNull(run.readBegins())
        assertTrue(run.interrupted)
        run.started()
        assertEquals(1, run.rereads)
    }

    @Test
    fun anOlderReadEndingNeverClearsTheOneUnderWay() {
        val older = checkNotNull(run.readBegins())
        val newer = checkNotNull(run.readBegins())
        run.readEnds(older)
        run.stopped()
        assertTrue("the newer read was still under way", run.interrupted)
        run.readEnds(newer)
    }

    @Test
    fun aNewHostSetsOnlyVisibilityAndTheCountsStay() {
        run.stopped()
        run.rehosted(started = true)
        assertTrue(run.visible)
        assertEquals("the counts stay", 1, run.stops)
        run.disposed()
        assertFalse(run.visible)
    }
}
