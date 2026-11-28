/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.http

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * A server's Retry-After (RFC 9110 §10.2.3) as a bounded wait in whole [seconds] (INV-28). It is information for the
 * caller's own scheduling: the client never retries because of it. A wait beyond [MAX_SECONDS] is held at that ceiling
 * and marked [capped], so a hostile or mistaken server cannot park work for years; a date already past is no wait.
 */
class RetryAfter private constructor(val seconds: Long, val capped: Boolean) {
    override fun equals(other: Any?): Boolean = other is RetryAfter && other.seconds == seconds && other.capped == capped
    override fun hashCode(): Int = seconds.hashCode() * 31 + capped.hashCode()
    override fun toString(): String = "RetryAfter($seconds${if (capped) ", capped" else ""})"

    /** Parsing of both forms the header may take. */
    companion object {
        /** One day: ScreenScraper's quotas reset daily, and nothing the launcher does waits longer for a provider. */
        const val MAX_SECONDS = 86_400L
        private const val MAX_CHARS = 64
        private const val MAX_DIGITS = 18
        private const val MILLIS = 1_000L

        /**
         * [value] as delta-seconds or an IMF-fixdate in GMT, measured from [nowMillis]; null when it is neither, which the
         * caller treats as no advice rather than as zero.
         */
        fun parse(value: String, nowMillis: Long): RetryAfter? {
            val text = value.trim(' ', '\t')
            if (text.isEmpty() || text.length > MAX_CHARS) return null
            if (text.all { it in '0'..'9' }) {
                return if (text.length > MAX_DIGITS) RetryAfter(MAX_SECONDS, true) else bounded(text.toLong())
            }
            if (!text.endsWith(" GMT")) return null
            val at = try {
                ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
            } catch (_: DateTimeParseException) {
                return null
            }
            val wait = at - nowMillis
            return bounded(if (wait <= 0) 0 else Math.floorDiv(wait + MILLIS - 1, MILLIS))
        }

        private fun bounded(seconds: Long): RetryAfter = RetryAfter(minOf(seconds, MAX_SECONDS), seconds > MAX_SECONDS)
    }
}
