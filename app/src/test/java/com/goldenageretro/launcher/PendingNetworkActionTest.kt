/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import com.goldenageretro.bbs.android.LocalNetworkAccess
import com.goldenageretro.bbs.android.ui.PendingNetworkAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Baseline 535: Android's reply to the local network request continues the waiting action only when it names the
 * permission. A reply naming nothing is Android's interrupted request (the prompt taken away unanswered), never a refusal.
 */
class PendingNetworkActionTest {
    @Test fun anInterruptedRequestIsNoAnswerAndAFreshPressAsksAgain() {
        val pending = PendingNetworkAction()
        var dropped = 0
        var fresh = 0
        assertTrue(pending.begin { dropped++ })
        pending.answer(emptyMap())
        assertEquals("the prompt taken away unanswered never turns the BBS on", 0, dropped)
        assertTrue("the barrier opened at once: a fresh explicit press may ask again", pending.begin { fresh++ })
        pending.answer(mapOf(LocalNetworkAccess.PERMISSION to false))
        assertEquals("a refusal is an answer: the fresh explicit action continues (baseline 96)", 1, fresh)
        assertEquals("the dropped action never runs", 0, dropped)
    }

    @Test fun aLaterReplyNeverRevivesAnInterruptedAction() {
        val pending = PendingNetworkAction()
        var started = 0
        assertTrue(pending.begin { started++ })
        pending.answer(emptyMap())
        repeat(3) { pending.answer(mapOf(LocalNetworkAccess.PERMISSION to true)) }
        assertEquals("a reply after the interruption cannot revive the dropped action", 0, started)
    }

    @Test fun aReplyNamingOnlyAnotherPermissionIsNoAnswer() {
        val pending = PendingNetworkAction()
        var started = 0
        assertTrue(pending.begin { started++ })
        pending.answer(mapOf("android.permission.NEARBY_WIFI_DEVICES" to true))
        assertEquals("only an answer naming local network access continues", 0, started)
        assertTrue("and the request is over: a fresh press may ask", pending.begin { started++ })
    }

    @Test fun eitherRealAnswerContinuesOnceAndOnlyOnce() {
        for (granted in listOf(true, false)) {
            val pending = PendingNetworkAction()
            var started = 0
            assertTrue(pending.begin { started++ })
            repeat(100) { assertFalse(pending.begin { started += 10 }) }
            repeat(2) { pending.answer(mapOf(LocalNetworkAccess.PERMISSION to granted)) }
            assertEquals("granted=$granted", 1, started)
        }
    }

    @Test fun aClosedScreenIgnoresEveryReply() {
        val pending = PendingNetworkAction()
        var started = 0
        assertTrue(pending.begin { started++ })
        pending.close()
        pending.answer(mapOf(LocalNetworkAccess.PERMISSION to true))
        pending.answer(emptyMap())
        assertFalse(pending.begin { started++ })
        assertEquals(0, started)
    }
}
