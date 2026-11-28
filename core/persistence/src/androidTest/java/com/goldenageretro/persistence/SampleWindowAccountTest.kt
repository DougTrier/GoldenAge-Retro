/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The all-sample acceptance and progress-window account the 200 measurement uses (baseline 201, B200-1/2), with
 * deterministic adversarial series: a slow first or late worst sample, exact ceilings, an independently reasoned p95
 * population, unordered input, malformed input, and progress outside the window or without an increment. Nearest-rank
 * over N = 21 makes p95 the 20th smallest value (ceil(21·95/100) = 20). No threshold or workload is changed here.
 */
@RunWith(AndroidJUnit4::class)
class SampleWindowAccountTest {
    private fun ms(value: Long) = value * MILLIS

    private fun account(values: List<Long>) = AcceptanceAccount("test", values, PLANNED)

    private fun refusal(block: () -> Unit): String? = try {
        block()
        null
    } catch (refused: IllegalArgumentException) {
        refused.message
    }

    private fun window(before: CounterCapture, after: CounterCapture) =
        ProgressWindow(before, after, firstStartNanos = ms(100), lastEndNanos = ms(200))

    /** W01: a slow first sample above 1000 ms is in the population and rejects the run. */
    @Test fun w01ASlowFirstSampleIsNeverExcluded() {
        val values = listOf(ms(1_100)) + List(PLANNED - 1) { ms(10) }
        val run = account(values)
        assertFalse("a slow first sample is never excluded", run.maxWithin(MAX_LIMIT))
        assertEquals("the population's max is the first sample", ms(1_100), run.population.max)
        assertTrue("prerequisite: the subsequent report alone would have hidden it",
            requireNotNull(run.subsequent).max <= MAX_LIMIT)
    }

    /** W02: a late worst sample above 1000 ms rejects the run. */
    @Test fun w02ALateWorstSampleIsRejected() {
        val run = account(List(PLANNED - 1) { ms(10) } + ms(1_001))
        assertFalse("a late worst sample is rejected", run.accepted(P95_LIMIT, MAX_LIMIT))
        assertEquals(ms(1_001), run.population.max)
    }

    /** W03: exactly 500 ms at the 20th rank and exactly 1000 ms at the max are accepted. */
    @Test fun w03ExactCeilingsAreAccepted() {
        val run = account(List(19) { ms(100) } + ms(500) + ms(1_000))
        assertEquals("p95 is the 20th smallest of 21", ms(500), run.population.p95)
        assertEquals(ms(1_000), run.population.max)
        assertTrue("exact ceilings are accepted", run.accepted(P95_LIMIT, MAX_LIMIT))
    }

    /**
     * W04: two 600 ms samples among 21, one of them first, put the 20th smallest above 500 ms: rejected, though max is
     * within 1000 ms (the twenty subsequent samples alone would put their 19th smallest at 100 ms).
     */
    @Test fun w04AP95Above500MsOverAllSamplesIsRejected() {
        val run = account(listOf(ms(600)) + List(19) { ms(100) } + ms(600))
        assertEquals("the independently reasoned 20th smallest", ms(600), run.population.p95)
        assertFalse("p95 above 500 ms over all samples is rejected", run.p95Within(P95_LIMIT))
        assertTrue("prerequisite: the max alone is within its limit", run.maxWithin(MAX_LIMIT))
    }

    /** W05: the population holds all 21 values with the first counted once; the subsequent report holds 20. */
    @Test fun w05TheFirstSampleIsRetainedExactlyOnce() {
        val values = listOf(ms(7)) + List(PLANNED - 1) { ms(3) }
        val run = account(values)
        assertEquals("the population holds every planned sample", PLANNED, run.population.rest.size)
        assertEquals("the first is counted exactly once", 1, run.population.rest.count { it == ms(7) })
        assertEquals("the subsequent report holds the rest", PLANNED - 1, requireNotNull(run.subsequent).rest.size)
        assertEquals("and keeps the first apart", ms(7), requireNotNull(run.subsequent).first)
    }

    /** W06: unordered input gives the same quantiles and acceptance, and the input is not changed. */
    @Test fun w06UnorderedSamplesAreStable() {
        val ordered = (1L..PLANNED).map { ms(it * 40) }
        val shuffled = ordered.reversed().let { it.drop(7) + it.take(7) }
        val first = account(ordered)
        val second = account(shuffled)
        assertEquals("p95 is order-independent", first.population.p95, second.population.p95)
        assertEquals("max is order-independent", first.population.max, second.population.max)
        assertEquals("acceptance is order-independent", first.accepted(P95_LIMIT, MAX_LIMIT),
            second.accepted(P95_LIMIT, MAX_LIMIT))
        assertEquals("the caller's order is kept", ordered.reversed().let { it.drop(7) + it.take(7) }, shuffled)
        assertEquals(shuffled, second.recorded)
    }

    /** W07: an empty, a negative or an incomplete series is refused by name. */
    @Test fun w07MalformedSeriesAreRefusedByName() {
        assertEquals("an empty series is refused", "An empty series is refused", refusal { account(emptyList()) })
        assertEquals("a negative sample is refused", "A duration cannot be negative",
            refusal { account(List(PLANNED - 1) { ms(1) } + (-1L)) })
        assertEquals("a missing sample is refused", "Every planned sample must be present",
            refusal { account(List(PLANNED - 1) { ms(1) }) })
    }

    /** W08: a tightly bracketed window whose counter did not move is never credited. */
    @Test fun w08NoIncrementIsNeverCredited() {
        val still = window(CounterCapture(5, ms(101)), CounterCapture(5, ms(199)))
        assertTrue("prerequisite: the captures bracket the samples tightly", still.bracketed)
        assertFalse("no increment is never credited", still.credited)
        assertEquals("no_increment", still.reason)
    }

    /** W09: progress captured after or before the window is never credited; inverted captures are refused. */
    @Test fun w09ProgressOutsideTheWindowIsNeverCredited() {
        val late = window(CounterCapture(5, ms(101)), CounterCapture(9, ms(250)))
        assertFalse("progress captured after the window is never credited", late.credited)
        assertEquals("captured_outside_window", late.reason)
        val early = window(CounterCapture(5, ms(50)), CounterCapture(9, ms(199)))
        assertFalse("progress captured before the window is never credited", early.credited)
        assertEquals("inverted captures are refused", "Captures and samples are ordered",
            refusal { window(CounterCapture(5, ms(201)), CounterCapture(9, ms(99))) })
    }

    /** W10: a tightly bracketed increment is credited with exactly that increment and interval. */
    @Test fun w10ATightlyBracketedIncrementIsCredited() {
        val moved = window(CounterCapture(5, ms(101)), CounterCapture(9, ms(199)))
        assertTrue("a tightly bracketed increment is credited", moved.credited)
        assertEquals(4L, moved.increment)
        assertTrue("its account names the counter and interval",
            moved.describe("meaning").contains("progress=credited reason=credited counter=meaning increment=4"))
    }

    /** W11 (202): an after-capture 1 ns past the last end is outside the strict interval and never credited. */
    @Test fun w11AnAfterCaptureOneNanosecondLateIsNeverCredited() {
        val late = window(CounterCapture(5, ms(100)), CounterCapture(9, ms(200) + 1))
        assertFalse("an after-capture 1 ns past the last end is never credited", late.credited)
        assertEquals("captured_outside_window", late.reason)
    }

    /** W12 (202): a before-capture 1 ns before the first start is outside the strict interval and never credited. */
    @Test fun w12ABeforeCaptureOneNanosecondEarlyIsNeverCredited() {
        val early = window(CounterCapture(5, ms(100) - 1), CounterCapture(9, ms(200)))
        assertFalse("a before-capture 1 ns before the first start is never credited", early.credited)
        assertEquals("captured_outside_window", early.reason)
    }

    /** W13 (202): captures exactly at the first start and the last end are inside and credited. */
    @Test fun w13ExactBoundaryCapturesAreCredited() {
        val exact = window(CounterCapture(5, ms(100)), CounterCapture(6, ms(200)))
        assertTrue("captures exactly at both boundaries are inside", exact.bracketed)
        assertTrue("and an increment there is credited", exact.credited)
        assertEquals(1L, exact.increment)
    }

    /** W14 (202): ordered captures strictly inside the span are credited. */
    @Test fun w14OrderedInsideCapturesAreCredited() {
        val inside = window(CounterCapture(5, ms(130)), CounterCapture(8, ms(170)))
        assertTrue("ordered inside captures are credited", inside.credited)
        assertEquals("credited", inside.reason)
    }

    /** W15 (202): a sample interval whose first start follows its last end is refused by name. */
    @Test fun w15AReversedSampleIntervalIsRefused() {
        assertEquals("a reversed interval is refused", "Captures and samples are ordered", refusal {
            ProgressWindow(CounterCapture(5, ms(150)), CounterCapture(6, ms(150)), firstStartNanos = ms(200),
                lastEndNanos = ms(100))
        })
    }

    /** W16 (202): a negative counter value or a negative timestamp is refused by name. */
    @Test fun w16NegativeValuesAndTimestampsAreRefused() {
        assertEquals("a negative counter is refused", "A counter cannot be negative",
            refusal { window(CounterCapture(-1, ms(150)), CounterCapture(6, ms(160))) })
        assertEquals("a negative timestamp is refused", "A timestamp cannot be negative", refusal {
            ProgressWindow(CounterCapture(5, -1), CounterCapture(6, ms(160)), firstStartNanos = -2,
                lastEndNanos = ms(200))
        })
    }

    /** W17 (202): a capture 4 ms past the last end, which 201's tolerance credited, is now never credited. */
    @Test fun w17TheRemoved201ToleranceNoLongerCreditsANearCapture() {
        val near = window(CounterCapture(5, ms(150)), CounterCapture(9, ms(204)))
        assertFalse("a capture 4 ms outside is never credited", near.credited)
        assertTrue("its report is unqualified", near.describe("meaning").startsWith("progress=UNQUALIFIED"))
    }

    /** W18 (202): exact boundary captures without an increment stay UNQUALIFIED no_increment. */
    @Test fun w18ExactBoundariesWithoutAnIncrementStayUnqualified() {
        val still = window(CounterCapture(5, ms(100)), CounterCapture(5, ms(200)))
        assertTrue("prerequisite: the captures are inside", still.bracketed)
        assertFalse("no increment is never credited at exact boundaries", still.credited)
        assertEquals("no_increment", still.reason)
    }

    private companion object {
        const val PLANNED = 21
        const val MILLIS = 1_000_000L
        const val P95_LIMIT = 500_000_000L
        const val MAX_LIMIT = 1_000_000_000L
    }
}
