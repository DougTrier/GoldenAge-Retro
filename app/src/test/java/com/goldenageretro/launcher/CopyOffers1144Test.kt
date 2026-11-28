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
 * INV-833 (the Thor, 2026-11-05): ActRaiser's kept copy no longer matched its network original, RetroArch was refused
 * for needing the game on this device, and the page offered only Remove the copy: a dead end. A kept copy that was just
 * refused is offered afresh; otherwise the card is as before (INV-827).
 */
class CopyOffers1144Test {
    @Test fun aKeptCopyThatWasJustRefusedCanBeMadeAfresh() {
        assertEquals(CopyOffer.REMOVE_OR_RENEW, CopyOffers.offer(copying = false, kept = true, refusedForDevice = true))
    }

    @Test fun everyOtherStateIsAsBefore() {
        assertEquals(CopyOffer.REMOVE, CopyOffers.offer(copying = false, kept = true, refusedForDevice = false))
        assertEquals(CopyOffer.MAKE, CopyOffers.offer(copying = false, kept = false, refusedForDevice = true))
        assertEquals(CopyOffer.MAKE, CopyOffers.offer(copying = false, kept = false, refusedForDevice = false))
        for (kept in listOf(true, false)) for (refused in listOf(true, false)) {
            assertEquals("a copy under way shows only its progress", CopyOffer.PROGRESS, CopyOffers.offer(true, kept, refused))
        }
    }
}
