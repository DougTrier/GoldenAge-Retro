/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.bbs.BbsDialer
import com.goldenageretro.bbs.BbsGuest
import com.goldenageretro.bbs.android.R
import com.goldenageretro.bbs.android.ui.endingWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * The BBS page's words for why a call ended (IMPLEMENTATION-BASELINE-548; BBS-CONNECTION-CONTRACT.md §6): each ending the
 * engine reports has its own string, never the plain "The call has ended.", and time up is the contract's "Your time on this
 * BBS is up" (the words themselves are checked on a device by BbsPageTest).
 */
class CallEndingWordsTest {
    @Test fun eachEndingHasItsOwnWords() {
        val words = BbsDialer.Ending.entries.associateWith(::endingWords)
        assertEquals("no two endings share words: $words", BbsDialer.Ending.entries.size, words.values.toSet().size)
        assertFalse("never the plain ended line", R.string.bbs_call_ended in words.values)
        assertEquals(R.string.bbs_call_time_up, endingWords(BbsDialer.Ending.TIME_UP))
        assertEquals(R.string.bbs_call_kicked, endingWords(BbsDialer.Ending.KICKED))
        assertEquals(R.string.bbs_call_closed, endingWords(BbsDialer.Ending.CLOSED))
        assertEquals(R.string.bbs_call_ended_network, endingWords(BbsDialer.Ending.NETWORK))
    }

    /** From the reason on the wire to the words on the screen, for every reason a BBS gives. */
    @Test fun everyReasonABbsGivesReachesItsWords() {
        val expected = mapOf(BbsGuest.TIME_UP to R.string.bbs_call_time_up, BbsGuest.KICKED to R.string.bbs_call_kicked,
            BbsGuest.CLOSED to R.string.bbs_call_closed, BbsDialer.NETWORK to R.string.bbs_call_ended_network)
        assertEquals(BbsGuest.REASONS + BbsDialer.NETWORK, expected.keys)
        expected.forEach { (reason, id) -> assertEquals(reason, id, BbsDialer.endingOf(reason)?.let(::endingWords)) }
    }
}
