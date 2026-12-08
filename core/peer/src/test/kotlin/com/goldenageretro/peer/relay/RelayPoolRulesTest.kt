/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.relay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Behavioral JVM verification of [parseRelayTextFrame], [isValidRelayPublicationReport], and [relayBackoffMs]. */
class RelayPoolRulesTest {

    @Test fun parseRelayTextFrameClassifiesValidFramesAndRejectsMalformedInput() {
        val event = parseRelayTextFrame("""["EVENT","sub-1",{"id":"abc"}]""") as RelayTextFrame.Event
        assertEquals("sub-1", event.subscription)

        val closed = parseRelayTextFrame("""["CLOSED","sub-1","error: rate limited"]""") as RelayTextFrame.Closed
        assertEquals("sub-1", closed.subscription)
        assertEquals("error: rate limited", closed.reason)

        val notice = parseRelayTextFrame("""["NOTICE","${"x".repeat(200)}"]""") as RelayTextFrame.Notice
        assertEquals(120, notice.text.length)

        val hexId = "a".repeat(64)
        val okValid = parseRelayTextFrame("""["OK","$hexId",true,""]""") as RelayTextFrame.Ok
        assertTrue(okValid.accepted)
        assertTrue(okValid.validReport)

        val okBadId = parseRelayTextFrame("""["OK","short",false,"rate-limited: slow"]""") as RelayTextFrame.Ok
        assertFalse(okBadId.accepted)
        assertFalse(okBadId.validReport)
        assertEquals("rate-limited: slow", okBadId.reason)

        assertNull(parseRelayTextFrame("not-json"))
        assertNull(parseRelayTextFrame("""{"not":"a-list"}"""))
        assertNull(parseRelayTextFrame("""["EVENT","missing-payload"]"""))
        assertNull(parseRelayTextFrame("""["OK","$hexId","not-a-bool",""]"""))
        assertNull(parseRelayTextFrame("""["UNKNOWN"]"""))
    }

    @Test fun relayBackoffMsRespectsEqualJitterHalfToFullBoundsAndCap() {
        assertEquals(500L, relayBackoffMs(failures = 1, base = 1_000L, max = 30_000L, r = 0.0))
        assertEquals(1_000L, relayBackoffMs(failures = 1, base = 1_000L, max = 30_000L, r = 1.0))
        assertEquals(15_000L, relayBackoffMs(failures = 10, base = 1_000L, max = 30_000L, r = 0.0))
        assertEquals(30_000L, relayBackoffMs(failures = 10, base = 1_000L, max = 30_000L, r = 1.0))
    }
}
