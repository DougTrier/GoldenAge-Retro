/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale

/**
 * One reading of the device's clocks at a moment the launcher observed (IMPLEMENTATION-BASELINE-497; INV-31, INV-34).
 * [boot] is Android's boot count, null when the device does not give one; [elapsedMillis] counts through sleep and
 * [uptimeMillis] stops in deep sleep, both since that boot. [wallMillis] is the device clock, used for dates only and
 * never for a duration: it can be changed by the user or the network at any time. [process] names the launcher process
 * that took the reading; the screen observer lives and dies with that process. [interactive] is whether Android said
 * the screen was on at that moment.
 */
data class PlayPoint(val boot: Long?, val elapsedMillis: Long, val uptimeMillis: Long, val wallMillis: Long,
    val process: String, val interactive: Boolean)

/** A screen change the launcher saw while a game was out. [wire] is the exact stored value. */
enum class PlayMark(internal val wire: String) {
    ScreenOff("screen_off"), ScreenOn("screen_on");
    internal companion object { fun of(wire: String) = entries.firstOrNull { it.wire == wire } ?: error("Unknown play mark") }
}

/** Whether every moment of a closed session was accounted for, or some of it could not be measured. */
enum class PlayQuality(internal val wire: String) {
    Measured("measured"), Incomplete("incomplete");
    internal companion object { fun of(wire: String) = entries.firstOrNull { it.wire == wire } ?: error("Unknown play quality") }
}

/** How a session ended: at the return the launcher saw, or closed later without one (never a guessed end). */
enum class PlayEnding(internal val wire: String) {
    Returned("returned"), Unobserved("unobserved");
    internal companion object { fun of(wire: String) = entries.firstOrNull { it.wire == wire } ?: error("Unknown play ending") }
}

/**
 * What one closed session credits: [activeMillis] measured with the screen on and the device awake, [uncertainMillis]
 * not counted because the launcher could not observe it (null when even its length is unknown, as across a reboot),
 * and its [quality]. Uncertain time is shown as such and never added to playtime (INV-34).
 */
data class PlayCredit(val activeMillis: Long, val uncertainMillis: Long?, val quality: PlayQuality)

/**
 * The one rule that turns observations into playtime (INV-31, INV-32, INV-34). Pure: the same observations always give
 * the same credit, so a session closed once is credited once whatever happened to the process before.
 *
 * The session is split at its start, every screen mark and its end. An interval is counted only when all of this holds:
 * both ends were read in the same boot and the same launcher process (so the screen observer was alive throughout),
 * the screen was on at its start, it ends at the observed return or at a screen-off seen while the screen was off,
 * and the device did not sleep inside it. It is then counted on the uptime clock, which stops in deep sleep, and the wall
 * clock is never read. An interval that starts at a screen-off seen while the screen was off and ends at a screen-on seen
 * while it was on is known screen-off time and is excluded. Everything else is uncertain: its length on the
 * elapsed clock when both ends are in one boot, otherwise unknown. A mark whose reported screen state contradicts its
 * kind arrived late (Android may hold a background app's broadcasts) and makes the interval before it uncertain.
 */
internal object PlayAccounting {
    /** Readings are not atomic; elapsed and uptime may differ by this much without the device having slept. */
    const val SLEEP_TOLERANCE_MILLIS = 1_000L

    fun credit(start: PlayPoint, marks: List<Pair<PlayMark, PlayPoint>>, end: PlayPoint, ending: PlayEnding,
        marksLost: Boolean): PlayCredit {
        val points = listOf<Pair<PlayMark?, PlayPoint>>(null to start) + marks + listOf<Pair<PlayMark?, PlayPoint>>(null to end)
        var active = 0L
        var uncertain = 0L
        var unknown = false
        for (index in 0 until points.lastIndex) {
            val a = points[index].second
            val (kind, b) = points[index + 1]
            val final = index == points.lastIndex - 1
            val span = span(a, b)
            val observed = span != null && a.process == b.process && !(final && (ending == PlayEnding.Unobserved || marksLost))
            // A mark seen in the state it announces arrived on time; the end is a clean return only with the screen on.
            val clean = if (kind == null) b.interactive else (kind == PlayMark.ScreenOn) == b.interactive
            val counted = observed && clean && when {
                // Screen on: counted to a timely screen-off or the return; another screen-on means an off was missed.
                a.interactive -> kind != PlayMark.ScreenOn && span - (b.uptimeMillis - a.uptimeMillis) <= SLEEP_TOLERANCE_MILLIS
                // Screen off: known off only up to a timely screen-on; anything else hides when the screen came back.
                else -> kind == PlayMark.ScreenOn
            }
            when {
                counted && a.interactive -> active += b.uptimeMillis - a.uptimeMillis
                counted -> Unit
                span == null -> unknown = true
                else -> uncertain += span
            }
        }
        val quality = if (unknown || uncertain > 0) PlayQuality.Incomplete else PlayQuality.Measured
        return PlayCredit(active, if (unknown) null else uncertain, quality)
    }

    /** Elapsed time from [a] to [b] when both were read in one known boot and both clocks moved forward; else null. */
    private fun span(a: PlayPoint, b: PlayPoint): Long? {
        if (a.boot == null || a.boot != b.boot) return null
        if (b.elapsedMillis < a.elapsedMillis || b.uptimeMillis < a.uptimeMillis) return null
        return b.elapsedMillis - a.elapsedMillis
    }
}

/** The periods My most played offers. */
enum class PlayPeriod { Week, Month, All }

/** Sessions that started in [fromWallMillis, untilWallMillis); null bounds are open. [first] is the period's first day. */
data class PlayWindow(val fromWallMillis: Long?, val untilWallMillis: Long?, val first: LocalDate?)

/**
 * The calendar policy for history summaries (INV-35): a session belongs to the period in which it started, by the
 * device clock and time zone at reading time. A week starts at local midnight on [locale]'s first day of the week, a
 * month at local midnight on its first day; on a day that begins inside a daylight-saving gap the period starts at the
 * first valid local time. Durations never come from these dates.
 */
object PlayPeriods {
    fun window(period: PlayPeriod, nowMillis: Long, zone: ZoneId, locale: Locale): PlayWindow {
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val (first, next) = when (period) {
            PlayPeriod.All -> return PlayWindow(null, null, null)
            PlayPeriod.Week -> today.with(TemporalAdjusters.previousOrSame(WeekFields.of(locale).firstDayOfWeek))
                .let { it to it.plusWeeks(1) }
            PlayPeriod.Month -> today.withDayOfMonth(1).let { it to it.plusMonths(1) }
        }
        return PlayWindow(first.atStartOfDay(zone).toInstant().toEpochMilli(),
            next.atStartOfDay(zone).toInstant().toEpochMilli(), first)
    }
}
