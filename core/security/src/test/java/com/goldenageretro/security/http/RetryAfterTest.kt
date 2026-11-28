/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.http

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Retry-After as bounded advice (baseline 492; INV-28): both forms, the ceiling, and refusal of anything else. */
class RetryAfterTest {
    private val now = Instant.parse("2015-10-21T07:26:30Z").toEpochMilli()
    private fun parse(value: String) = RetryAfter.parse(value, now)

    @Test fun deltaSecondsAreRead() {
        assertEquals(120L, parse("120")?.seconds)
        assertEquals(0L, parse("0")?.seconds)
        assertEquals(30L, parse(" 30\t")?.seconds)
        assertEquals(7L, parse("007")?.seconds)
    }

    @Test fun longWaitsAreHeldAtTheCeiling() {
        assertEquals(RetryAfter.MAX_SECONDS, parse("86400")?.seconds)
        assertEquals(false, parse("86400")?.capped)
        val held = parse("86401")!!
        assertEquals(RetryAfter.MAX_SECONDS, held.seconds)
        assertTrue(held.capped)
        assertEquals(RetryAfter.MAX_SECONDS, parse("9".repeat(40))?.seconds)
        assertTrue(parse("9".repeat(40))!!.capped)
    }

    @Test fun anHttpDateIsMeasuredFromNow() {
        assertEquals(90L, parse("Wed, 21 Oct 2015 07:28:00 GMT")?.seconds)
        assertEquals(1L, RetryAfter.parse("Wed, 21 Oct 2015 07:28:00 GMT", Instant.parse("2015-10-21T07:27:59.001Z").toEpochMilli())?.seconds)
        assertEquals("a past date is no wait", 0L, parse("Wed, 21 Oct 2015 07:00:00 GMT")?.seconds)
        val far = parse("Fri, 01 Jan 2100 00:00:00 GMT")!!
        assertEquals(RetryAfter.MAX_SECONDS, far.seconds)
        assertTrue(far.capped)
    }

    @Test fun anythingElseIsNoAdvice() {
        for (value in listOf("", "  ", "-5", "1.5", "+10", "abc", "10 s", "0x10", "Wed, 21 Oct 2015 07:28:00 +0200",
            "Wed, 21 Oct 2015 07:28:00", "Wednesday, 21-Oct-15 07:28:00 GMT", "Wed, 32 Oct 2015 07:28:00 GMT",
            "x".repeat(65), "1".repeat(65))) {
            assertNull(value, parse(value))
        }
    }
}
