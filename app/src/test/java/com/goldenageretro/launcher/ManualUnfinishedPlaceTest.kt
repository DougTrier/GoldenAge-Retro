/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.ManualAnchor
import com.goldenageretro.persistence.ManualCatalogFacts
import com.goldenageretro.persistence.ManualPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The keeper's newest place still on its way (baseline 536; INV-91): while it has not ended, it is the process's
 * newest place and a restore answers it, never an older stored one; it ends only by its own revision or a newer one,
 * never by an older end; and it is never answered for another catalog. Every expected place is written out here.
 */
class ManualUnfinishedPlaceTest {
    private val facts = ManualCatalogFacts(1, listOf("manual.home", "manual.folders", "manual.artwork"))
    private val top = ManualPlace(reading = ManualAnchor("manual.home", 0))
    private val end = ManualPlace(reading = ManualAnchor("manual.artwork", 412))

    // 01
    @Test fun nothingAdmittedIsNothingOnItsWay() {
        val unfinished = ManualUnfinishedPlace()
        assertNull("no place is answered before any was admitted", unfinished.newest(facts))
        assertFalse("nothing is on its way", unfinished.onItsWay.value)
    }

    // 02
    @Test fun anAdmittedPlaceIsAnsweredUntilItsOwnRevisionEnds() {
        val unfinished = ManualUnfinishedPlace()
        unfinished.admitted(1, top, facts)
        assertEquals("the admitted place is the newest", top, unfinished.newest(facts))
        assertTrue("it is on its way", unfinished.onItsWay.value)
        unfinished.ended(1)
        assertNull("once it ended, the store decides again", unfinished.newest(facts))
        assertFalse("nothing is on its way", unfinished.onItsWay.value)
    }

    // 03
    @Test fun anOlderEndNeverEndsANewerPlace() {
        val unfinished = ManualUnfinishedPlace()
        unfinished.admitted(1, end, facts)
        unfinished.admitted(2, top, facts)
        unfinished.ended(1)
        assertEquals("the reader's newer place is still answered", top, unfinished.newest(facts))
        assertTrue("and still on its way", unfinished.onItsWay.value)
        unfinished.ended(2)
        assertNull(unfinished.newest(facts))
    }

    // 04
    @Test fun anOlderAdmissionNeverReplacesTheNewestPlace() {
        val unfinished = ManualUnfinishedPlace()
        unfinished.admitted(2, top, facts)
        unfinished.admitted(1, end, facts)
        assertEquals("the newest revision's place stands", top, unfinished.newest(facts))
    }

    // 05
    @Test fun aNewerPlaceAfterAnEndIsOnItsWayAgain() {
        val unfinished = ManualUnfinishedPlace()
        unfinished.admitted(1, end, facts)
        unfinished.ended(1)
        unfinished.admitted(2, top, facts)
        assertEquals(top, unfinished.newest(facts))
        assertTrue(unfinished.onItsWay.value)
    }

    // 06
    @Test fun anotherCatalogNeverGetsThePlace() {
        val unfinished = ManualUnfinishedPlace()
        unfinished.admitted(1, end, facts)
        assertNull("a place is never answered for another catalog",
            unfinished.newest(ManualCatalogFacts(2, listOf("manual.home", "manual.folders", "manual.artwork"))))
    }

    // 07
    @Test fun anEndedWorkerLeavesNothingOnItsWay() {
        val unfinished = ManualUnfinishedPlace()
        unfinished.admitted(Long.MAX_VALUE - 1, end, facts)
        unfinished.ended(Long.MAX_VALUE)
        assertNull("the worker's end ends every admitted place", unfinished.newest(facts))
        assertFalse(unfinished.onItsWay.value)
        unfinished.ended(1)
        assertNull("an older end afterwards changes nothing", unfinished.newest(facts))
    }
}
