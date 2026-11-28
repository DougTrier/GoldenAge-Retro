/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/**
 * The acceptance population of one measured series (baseline 201, B200-1): every planned value, the first included
 * exactly once, with the reviewed 198 nearest-rank convention ([LargeSamples]). The first sample and the subsequent
 * ones are still reported apart, but no value is removed, capped or coerced, and a warmup is never excluded. A missing,
 * empty or negative series is refused by name.
 */
internal class AcceptanceAccount(val label: String, values: List<Long>, val planned: Int) {
    val recorded: List<Long> = values.toList()

    init {
        require(recorded.isNotEmpty()) { "An empty series is refused" }
        require(recorded.size == planned) { "Every planned sample must be present" }
    }

    /** All planned values: what the limits are asserted over. */
    val population = LargeSamples(label, recorded.first(), recorded.toLongArray())

    /** The subsequent values alone, for the separate report; never the acceptance population. */
    val subsequent: LargeSamples? =
        if (recorded.size > 1) LargeSamples(label, recorded.first(), recorded.drop(1).toLongArray()) else null

    fun p95Within(limit: Long): Boolean = population.p95 <= limit

    fun maxWithin(limit: Long): Boolean = population.max <= limit

    fun accepted(p95Limit: Long, maxLimit: Long): Boolean = p95Within(p95Limit) && maxWithin(maxLimit)

    fun describe(): String = "acceptance=all_planned count=${population.rest.size} " +
        "quantile=${LargeSamples.CONVENTION} p95Nanos=${population.p95} maxNanos=${population.max} " +
        "firstNanos=${population.first}"
}

/** One passive counter value and the elapsed time it was read at. */
internal data class CounterCapture(val value: Long, val atNanos: Long)

/**
 * Scan progress bound to a sampling interval (baseline 201, B200-2; strict since 202, B201-1): a passive counter
 * captured just after the first sample starts and just before the last one ends, so both captures lie inside the span.
 * It is credited only when firstStart ≤ before ≤ after ≤ lastEnd holds exactly, with no tolerance, and the counter
 * strictly increased; a capture even 1 ns outside, or no increment, is never credited. A negative value, a reversed
 * interval or reversed captures are refused by name. What the counter means is the caller's to disclose.
 */
internal class ProgressWindow(val before: CounterCapture, val after: CounterCapture, val firstStartNanos: Long,
    val lastEndNanos: Long) {
    init {
        require(before.value >= 0 && after.value >= 0) { "A counter cannot be negative" }
        require(firstStartNanos >= 0 && before.atNanos >= 0) { "A timestamp cannot be negative" }
        require(before.atNanos <= after.atNanos && firstStartNanos <= lastEndNanos) {
            "Captures and samples are ordered"
        }
    }

    val increment: Long get() = after.value - before.value

    /** The before-capture is not earlier than the first sample's start. */
    private val startsInside: Boolean get() = firstStartNanos <= before.atNanos

    /** The after-capture is not later than the last sample's end. */
    private val endsInside: Boolean get() = after.atNanos <= lastEndNanos

    val bracketed: Boolean get() = startsInside && endsInside

    val credited: Boolean get() = bracketed && increment > 0

    val reason: String get() = when {
        !bracketed -> "captured_outside_window"
        increment <= 0 -> "no_increment"
        else -> "credited"
    }

    fun describe(meaning: String): String = "progress=${if (credited) "credited" else "UNQUALIFIED"} reason=$reason " +
        "counter=$meaning increment=$increment windowNanos=${lastEndNanos - firstStartNanos} interval=strict"
}
