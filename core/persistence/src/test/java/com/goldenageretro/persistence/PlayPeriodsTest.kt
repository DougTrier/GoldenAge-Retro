/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The calendar policy of history summaries (baseline 497; T35): a week starts at local midnight on the locale's first
 * day of the week, a month at local midnight on its first day, in the device's zone; daylight-saving changes make a
 * period shorter or longer rather than moving its boundary off midnight. Pure: fixed instants, zones and locales.
 */
class PlayPeriodsTest {
    private val newYork = ZoneId.of("America/New_York")
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun millis(local: LocalDateTime, zone: ZoneId) = local.atZone(zone).toInstant().toEpochMilli()
    private fun local(millis: Long, zone: ZoneId) = Instant.ofEpochMilli(millis).atZone(zone).toLocalDateTime()

    @Test fun `a week starts on the locale's first day at local midnight`() {
        // Wednesday 2026-10-07 at noon.
        val now = millis(LocalDateTime.of(2026, 10, 7, 12, 0), newYork)
        val us = PlayPeriods.window(PlayPeriod.Week, now, newYork, Locale.US)
        assertEquals(LocalDate.of(2026, 10, 4), us.first)
        assertEquals(LocalDateTime.of(2026, 10, 4, 0, 0), local(requireNotNull(us.fromWallMillis), newYork))
        assertEquals(LocalDateTime.of(2026, 10, 11, 0, 0), local(requireNotNull(us.untilWallMillis), newYork))
        val germany = PlayPeriods.window(PlayPeriod.Week, millis(LocalDateTime.of(2026, 10, 7, 12, 0), berlin), berlin,
            Locale.GERMANY)
        assertEquals(LocalDate.of(2026, 10, 5), germany.first)
        assertEquals(LocalDateTime.of(2026, 10, 12, 0, 0), local(requireNotNull(germany.untilWallMillis), berlin))
    }

    @Test fun `a week across a daylight-saving change keeps midnight boundaries and changes length`() {
        // US clocks spring forward on Sunday 2026-03-08 and fall back on Sunday 2026-11-01.
        val spring = PlayPeriods.window(PlayPeriod.Week, millis(LocalDateTime.of(2026, 3, 10, 9, 0), newYork), newYork, Locale.US)
        assertEquals(Duration.ofHours(167), Duration.ofMillis(spring.untilWallMillis!! - spring.fromWallMillis!!))
        val autumn = PlayPeriods.window(PlayPeriod.Week, millis(LocalDateTime.of(2026, 11, 3, 9, 0), newYork), newYork, Locale.US)
        assertEquals(Duration.ofHours(169), Duration.ofMillis(autumn.untilWallMillis!! - autumn.fromWallMillis!!))
        for (window in listOf(spring, autumn)) {
            assertEquals(LocalTime.MIDNIGHT, local(window.fromWallMillis!!, newYork).toLocalTime())
            assertEquals(LocalTime.MIDNIGHT, local(window.untilWallMillis!!, newYork).toLocalTime())
        }
    }

    @Test fun `consecutive periods meet exactly, so no session is counted twice or lost`() {
        var now = millis(LocalDateTime.of(2026, 1, 1, 12, 0), newYork)
        repeat(60) {
            val week = PlayPeriods.window(PlayPeriod.Week, now, newYork, Locale.US)
            val until = requireNotNull(week.untilWallMillis)
            val next = PlayPeriods.window(PlayPeriod.Week, until, newYork, Locale.US)
            assertEquals(until, next.fromWallMillis)
            val last = PlayPeriods.window(PlayPeriod.Week, until - 1, newYork, Locale.US)
            assertEquals("the last millisecond belongs to its own week", week, last)
            now = until + 3_600_000
        }
    }

    @Test fun `a month runs from its first day to the next, leap years included`() {
        val february = PlayPeriods.window(PlayPeriod.Month, millis(LocalDateTime.of(2028, 2, 29, 23, 59), berlin), berlin,
            Locale.GERMANY)
        assertEquals(LocalDate.of(2028, 2, 1), february.first)
        assertEquals(LocalDateTime.of(2028, 3, 1, 0, 0), local(february.untilWallMillis!!, berlin))
        val october = PlayPeriods.window(PlayPeriod.Month, millis(LocalDateTime.of(2026, 10, 31, 23, 59, 59), berlin),
            berlin, Locale.GERMANY)
        assertEquals("a month with the autumn change is 31 days and one hour", Duration.ofDays(31).plusHours(1),
            Duration.ofMillis(october.untilWallMillis!! - october.fromWallMillis!!))
    }

    @Test fun `the same instant falls in the period of the device's own zone`() {
        // 2026-10-05T02:00Z is Monday in Berlin but still Sunday evening in New York.
        val instant = Instant.parse("2026-10-05T02:00:00Z").toEpochMilli()
        assertEquals(LocalDate.of(2026, 10, 5), PlayPeriods.window(PlayPeriod.Week, instant, berlin, Locale.GERMANY).first)
        assertEquals(LocalDate.of(2026, 9, 28),
            PlayPeriods.window(PlayPeriod.Week, instant, newYork, Locale.GERMANY).first)
    }

    @Test fun `all time has no bounds`() {
        val all = PlayPeriods.window(PlayPeriod.All, 0, newYork, Locale.US)
        assertNull(all.fromWallMillis); assertNull(all.untilWallMillis); assertNull(all.first)
    }
}
