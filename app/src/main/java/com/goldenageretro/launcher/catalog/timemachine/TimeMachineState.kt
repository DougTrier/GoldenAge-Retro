/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.roundToInt

/**
 * Validated calendar date used for Point of Origin and Destination drums.
 * Prevents impossible calendar dates (e.g. Feb 30, Apr 31) and respects leap years.
 */
internal data class TemporalDate(
    val year: Int,
    val month: Int,
    val day: Int,
) : Comparable<TemporalDate> {

    fun normalized(minYear: Int = MIN_SELECTABLE_YEAR, maxYear: Int = MAX_SELECTABLE_YEAR): TemporalDate {
        val y = year.coerceIn(minYear, maxYear)
        val m = month.coerceIn(1, 12)
        val maxDay = daysInMonth(y, m)
        val d = day.coerceIn(1, maxDay)
        return TemporalDate(y, m, d)
    }

    fun withYear(newYear: Int, maxDate: TemporalDate? = null): TemporalDate {
        val next = TemporalDate(newYear, month, day).normalized()
        return if (maxDate != null && next > maxDate) maxDate else next
    }

    fun withMonth(newMonth: Int, maxDate: TemporalDate? = null): TemporalDate {
        val wrapped = ((newMonth - 1).mod(12)) + 1
        val next = TemporalDate(year, wrapped, day).normalized()
        return if (maxDate != null && next > maxDate) maxDate else next
    }

    fun withDay(newDay: Int, maxDate: TemporalDate? = null): TemporalDate {
        val maxD = daysInMonth(year, month)
        val wrapped = ((newDay - 1).mod(maxD)) + 1
        val next = TemporalDate(year, month, wrapped).normalized()
        return if (maxDate != null && next > maxDate) maxDate else next
    }

    fun shortMonth(): String = SHORT_MONTHS[(month - 1).coerceIn(0, 11)]

    fun format(precision: TemporalPrecision): String = when (precision) {
        TemporalPrecision.DECADE -> "${(year / 10) * 10}s"
        TemporalPrecision.YEAR -> "$year"
        TemporalPrecision.MONTH -> "${shortMonth()} $year"
        TemporalPrecision.DAY -> "${shortMonth()} ${day.toString().padStart(2, '0')}, $year"
    }

    override fun compareTo(other: TemporalDate): Int {
        if (year != other.year) return year.compareTo(other.year)
        if (month != other.month) return month.compareTo(other.month)
        return day.compareTo(other.day)
    }

    companion object {
        /** Allows dialing far into prehistory so users can discover the Pre-Video-Game Era Easter egg. */
        const val MIN_SELECTABLE_YEAR = 1800
        const val MAX_SELECTABLE_YEAR = 2100

        /**
         * Earliest historically documented interactive video game era (Tennis for Two, Oct 1958).
         * Dates earlier than this trigger the humorous Pre-Video-Game Era Temporal Anomaly without
         * committing an invalid origin or fabricating catalog results.
         */
        const val EARLIEST_VIDEO_GAME_YEAR = 1958

        private val SHORT_MONTHS = listOf(
            "JAN", "FEB", "MAR", "APR", "MAY", "JUN",
            "JUL", "AUG", "SEP", "OCT", "NOV", "DEC",
        )

        fun today(): TemporalDate {
            val now = LocalDate.now()
            return TemporalDate(now.year, now.monthValue, now.dayOfMonth)
        }

        fun daysInMonth(year: Int, month: Int): Int {
            val m = month.coerceIn(1, 12)
            return runCatching { YearMonth.of(year.coerceIn(1, 9999), m).lengthOfMonth() }.getOrDefault(30)
        }
    }
}

/** Date-selection granularity driving the Discover era/year query (Month & Year default; no exact-day misses). */
internal enum class TemporalPrecision(val label: String) {
    DECADE("Decade"),
    YEAR("Year"),
    MONTH("Month & Year"),
    DAY("Present Date"),
    ;

    fun next(): TemporalPrecision = when (this) {
        MONTH -> YEAR
        YEAR -> DECADE
        DECADE -> MONTH
        DAY -> MONTH
    }
}

/** Deterministic phases of the Time Machine experience. */
internal enum class TemporalPhase {
    STANDBY,
    COCKPIT_READY,
    DRIVE_CHARGING,
    TEMPORAL_ACCELERATION,
    TIME_WARP,
    DECELERATION,
    ARRIVAL,
    DESTINATION_RESULTS,
    TEMPORAL_ANOMALY,
    AUTOMATIC_RETURN,
}

/** Family-friendly original pre-video-game era temporal anomaly skits. */
internal enum class PrehistoricAnomalyKind(
    val title: String,
    val subtitle: String,
    val message: String,
) {
    CAVEMAN_CARTRIDGE(
        title = "THE FIRST GAMER — PREHISTORIC ERA",
        subtitle = "Stone Television & Flint Cartridge Detected",
        message = "YOU WENT BACK TOO FAR.\nVIDEO GAMES HAVEN'T BEEN INVENTED YET.\nPLEASE RETURN TO A MORE ADVANCED CIVILIZATION.",
    ),
    DINO_ARCADE(
        title = "CRETACEOUS ARCADE ANOMALY",
        subtitle = "Tiny Arms Cannot Reach The Joystick",
        message = "YOU WENT BACK TOO FAR.\nVIDEO GAMES HAVEN'T BEEN INVENTED YET.\nPLEASE WAIT ANOTHER 65 MILLION YEARS.",
    ),
    MEDIEVAL_CONTROLLER(
        title = "MEDIEVAL GAMEPAD MALFUNCTION",
        subtitle = "Carved Oak Controller Has Zero Bluetooth",
        message = "YOU WENT BACK TOO FAR.\nVIDEO GAMES HAVEN'T BEEN INVENTED YET.\nRETURNING TO PRESENT DAY.",
    ),
    VICTORIAN_INVENTOR(
        title = "1893 STEAM-POWERED CONSOLE",
        subtitle = "140 PSI Boiler Required To Boot Title Screen",
        message = "YOU WENT BACK TOO FAR.\nVIDEO GAMES HAVEN'T BEEN INVENTED YET.\nRETURNING TO PRESENT DAY.",
    ),
    ;

    companion object {
        fun forAttempt(attemptCount: Int): PrehistoricAnomalyKind =
            entries[attemptCount.mod(entries.size)]
    }
}

/** Immutable snapshot captured the instant Warp or Automatic Return is engaged. */
internal data class TemporalJourney(
    val journeyId: Long,
    val origin: TemporalDate,
    val destination: TemporalDate,
    val precision: TemporalPrecision,
    val isAutomaticReturn: Boolean,
    val isPreGamingAnomaly: Boolean,
    val anomalyKind: PrehistoricAnomalyKind?,
) {
    /** -1 = backward in time, +1 = forward in time, 0 = same year. */
    val direction: Int
        get() = destination.compareTo(origin)

    /** Smoothly interpolates the displayed year strictly from origin toward destination. */
    fun interpolatedYear(progress: Float): Int {
        val p = progress.coerceIn(0f, 1f)
        val raw = origin.year + (destination.year - origin.year) * p
        return raw.roundToInt()
    }
}

/**
 * Pure, deterministic state machine governing Point of Origin, Destination, Warp journeys,
 * Automatic Return, Cancellation, and Pre-Video-Game Era Anomaly recovery (Sections 5 & 24).
 */
internal data class TemporalSession(
    val sessionId: Long,
    val poweredOn: Boolean = true,
    val presentDate: TemporalDate,
    val currentOrigin: TemporalDate,
    val originPrecision: TemporalPrecision = TemporalPrecision.DAY,
    val selectedDestination: TemporalDate,
    val destinationSelected: Boolean = false,
    val precision: TemporalPrecision = TemporalPrecision.MONTH,
    val phase: TemporalPhase = TemporalPhase.COCKPIT_READY,
    val activeJourney: TemporalJourney? = null,
    val nextJourneyId: Long = 1L,
    val anomalyCount: Int = 0,
    val lastCompletedOrigin: TemporalDate? = null,
) {
    val isInFlight: Boolean
        get() = phase in setOf(
            TemporalPhase.DRIVE_CHARGING,
            TemporalPhase.TEMPORAL_ACCELERATION,
            TemporalPhase.TIME_WARP,
            TemporalPhase.DECELERATION,
            TemporalPhase.ARRIVAL,
            TemporalPhase.AUTOMATIC_RETURN,
        )

    /**
     * Refreshes the present-day ceiling (guards midnight & timezone rollback, D03 / CFC-003).
     * Never mutates a valid historical Point of Origin; clamps only if a clock/timezone rollback
     * left [currentOrigin] ahead of [today], returning safely from impossible future results.
     */
    fun withPresentDate(today: TemporalDate = TemporalDate.today()): TemporalSession {
        val clampedDest = if (selectedDestination > today) today else selectedDestination
        val originPastPresent = currentOrigin > today
        val clampedOrigin = if (originPastPresent) today else currentOrigin
        val nextPhase = if (originPastPresent && phase == TemporalPhase.DESTINATION_RESULTS) {
            if (poweredOn) TemporalPhase.COCKPIT_READY else TemporalPhase.STANDBY
        } else {
            phase
        }
        return copy(
            presentDate = today,
            currentOrigin = clampedOrigin,
            originPrecision = if (originPastPresent) TemporalPrecision.DAY else originPrecision,
            selectedDestination = clampedDest,
            phase = nextPhase,
        )
    }

    /**
     * Revalidates a saved Activity-recreation origin against the freshly read [today] ceiling
     * (D03 / CFC-003). Rejects impossible future restored origins so a clock or timezone rollback
     * can never restore or re-query future [TemporalPhase.DESTINATION_RESULTS].
     */
    fun restoreSavedOrigin(
        savedOrigin: TemporalDate,
        savedPrecision: TemporalPrecision,
        savedInResults: Boolean,
        today: TemporalDate = TemporalDate.today(),
    ): TemporalSession {
        val normalized = savedOrigin.normalized()
        if (normalized > today) {
            return copy(
                presentDate = today,
                currentOrigin = today,
                originPrecision = TemporalPrecision.DAY,
                selectedDestination = today,
                destinationSelected = false,
                precision = savedPrecision,
                phase = if (poweredOn) TemporalPhase.COCKPIT_READY else TemporalPhase.STANDBY,
            )
        }
        return copy(
            presentDate = today,
            currentOrigin = normalized,
            originPrecision = savedPrecision,
            selectedDestination = normalized,
            precision = savedPrecision,
            phase = if (savedInResults) TemporalPhase.DESTINATION_RESULTS else TemporalPhase.COCKPIT_READY,
            nextJourneyId = if (savedInResults) maxOf(nextJourneyId, 2L) else nextJourneyId,
        )
    }

    /** Adjusts only Destination — NEVER mutates Point of Origin! */
    fun selectDestination(next: TemporalDate, today: TemporalDate = presentDate): TemporalSession {
        if (isInFlight || phase == TemporalPhase.TEMPORAL_ANOMALY) return this
        val ceiling = today
        val clamped = next.normalized().let { if (it > ceiling) ceiling else it }
        return copy(
            presentDate = ceiling,
            selectedDestination = clamped,
            destinationSelected = true,
            phase = if (poweredOn) TemporalPhase.COCKPIT_READY else TemporalPhase.STANDBY,
        )
    }

    fun adjustYear(delta: Int, today: TemporalDate = presentDate): TemporalSession =
        selectDestination(selectedDestination.withYear(selectedDestination.year + delta, maxDate = today), today)

    fun adjustDecade(deltaDecades: Int, today: TemporalDate = presentDate): TemporalSession =
        selectDestination(
            selectedDestination.withYear(selectedDestination.year + deltaDecades * 10, maxDate = today),
            today,
        )

    fun adjustMonth(delta: Int, today: TemporalDate = presentDate): TemporalSession =
        selectDestination(selectedDestination.withMonth(selectedDestination.month + delta, maxDate = today), today)

    fun adjustDay(delta: Int, today: TemporalDate = presentDate): TemporalSession =
        selectDestination(selectedDestination.withDay(selectedDestination.day + delta, maxDate = today), today)

    fun setPrecision(next: TemporalPrecision): TemporalSession = copy(precision = next)

    fun togglePower(): TemporalSession {
        if (isInFlight) return abortJourney().copy(poweredOn = false, phase = TemporalPhase.STANDBY)
        val nextPower = !poweredOn
        return copy(
            poweredOn = nextPower,
            phase = if (nextPower) TemporalPhase.COCKPIT_READY else TemporalPhase.STANDBY,
        )
    }

    /** Captures an immutable journey snapshot and begins Drive Charging (or Prehistoric Anomaly). */
    fun engageWarp(
        easterEggsEnabled: Boolean = true,
        today: TemporalDate = presentDate,
    ): TemporalSession {
        if (!poweredOn || isInFlight || phase == TemporalPhase.TEMPORAL_ANOMALY) return this
        val ceiling = today
        val target = selectedDestination.normalized().let { if (it > ceiling) ceiling else it }
        val preGaming = target.year < TemporalDate.EARLIEST_VIDEO_GAME_YEAR
        val anomalyKind = if (preGaming && easterEggsEnabled) {
            PrehistoricAnomalyKind.forAttempt(anomalyCount)
        } else null
        val effectiveDest = if (preGaming && !easterEggsEnabled) {
            target.withYear(TemporalDate.EARLIEST_VIDEO_GAME_YEAR, maxDate = ceiling)
        } else {
            target
        }
        val journey = TemporalJourney(
            journeyId = nextJourneyId,
            origin = currentOrigin,
            destination = effectiveDest,
            precision = precision,
            isAutomaticReturn = false,
            isPreGamingAnomaly = preGaming && easterEggsEnabled,
            anomalyKind = anomalyKind,
        )
        return copy(
            presentDate = ceiling,
            selectedDestination = target,
            activeJourney = journey,
            nextJourneyId = nextJourneyId + 1L,
            phase = TemporalPhase.DRIVE_CHARGING,
        )
    }

    /** Engages the Automatic Return lever targeting the actual present local date. */
    fun engageAutomaticReturn(now: TemporalDate = TemporalDate.today()): TemporalSession {
        if (!poweredOn || isInFlight || phase == TemporalPhase.TEMPORAL_ANOMALY) return this
        val journey = TemporalJourney(
            journeyId = nextJourneyId,
            origin = currentOrigin,
            destination = now,
            precision = TemporalPrecision.DAY,
            isAutomaticReturn = true,
            isPreGamingAnomaly = false,
            anomalyKind = null,
        )
        return copy(
            presentDate = now,
            selectedDestination = now,
            destinationSelected = true,
            activeJourney = journey,
            nextJourneyId = nextJourneyId + 1L,
            phase = TemporalPhase.AUTOMATIC_RETURN,
        )
    }

    /** Advances presentation phase strictly for the matching [journeyId]. */
    fun advancePhase(journeyId: Long, nextPhase: TemporalPhase): TemporalSession {
        val current = activeJourney ?: return this
        if (current.journeyId != journeyId) return this
        return copy(phase = nextPhase)
    }

    /**
     * Commits arrival ONLY if [journeyId] matches, the machine is actively in-flight, the journey
     * is NOT a pre-gaming anomaly, and the destination is still not in the future relative to the
     * freshly read local calendar [today] (ASTRA-FINAL-002 / UNI-044). If a clock or timezone rollback
     * made the pending destination a future date, arrival is rejected while preserving [currentOrigin].
     */
    fun completeArrival(journeyId: Long, today: TemporalDate = TemporalDate.today()): TemporalSession {
        if (!isInFlight) return this
        val journey = activeJourney ?: return this
        if (journey.journeyId != journeyId) return this
        if (journey.isPreGamingAnomaly) {
            return copy(
                presentDate = today,
                phase = TemporalPhase.TEMPORAL_ANOMALY,
                anomalyCount = anomalyCount + 1,
            )
        }
        if (journey.isAutomaticReturn) {
            val committedReturn = if (journey.destination > today) today else journey.destination
            return copy(
                presentDate = today,
                currentOrigin = committedReturn,
                originPrecision = TemporalPrecision.DAY,
                selectedDestination = committedReturn,
                destinationSelected = false,
                activeJourney = null,
                lastCompletedOrigin = committedReturn,
                phase = TemporalPhase.COCKPIT_READY,
            )
        }
        if (journey.destination > today) {
            val originPastPresent = currentOrigin > today
            return copy(
                presentDate = today,
                currentOrigin = if (originPastPresent) today else currentOrigin,
                originPrecision = if (originPastPresent) TemporalPrecision.DAY else originPrecision,
                selectedDestination = today,
                destinationSelected = false,
                activeJourney = null,
                phase = if (poweredOn) TemporalPhase.COCKPIT_READY else TemporalPhase.STANDBY,
            )
        }
        return copy(
            presentDate = today,
            currentOrigin = journey.destination,
            originPrecision = journey.precision,
            selectedDestination = journey.destination,
            destinationSelected = false,
            activeJourney = null,
            lastCompletedOrigin = journey.destination,
            phase = TemporalPhase.DESTINATION_RESULTS,
        )
    }

    /**
     * Completes the Pre-Video-Game Era Easter Egg video by safely returning the Time Machine
     * all the way back to the actual current calendar day without ever committing a pre-1958 year.
     * Strictly gated on [TemporalPhase.TEMPORAL_ANOMALY] and matching [journeyId].
     */
    fun recoverFromAnomalyToPresent(
        journeyId: Long,
        today: TemporalDate = TemporalDate.today(),
    ): TemporalSession {
        if (phase != TemporalPhase.TEMPORAL_ANOMALY) return this
        val journey = activeJourney ?: return this
        if (journey.journeyId != journeyId) return this
        return copy(
            presentDate = today,
            currentOrigin = today,
            originPrecision = TemporalPrecision.DAY,
            selectedDestination = today,
            destinationSelected = false,
            activeJourney = null,
            phase = TemporalPhase.COCKPIT_READY,
        )
    }

    /** Immediately aborts an in-flight journey while preserving the previous valid Point of Origin. */
    fun abortJourney(): TemporalSession = copy(
        activeJourney = null,
        phase = if (poweredOn) TemporalPhase.COCKPIT_READY else TemporalPhase.STANDBY,
    )

    /** Reopens cockpit controls from Destination Results without losing the current historical origin. */
    fun openCockpit(): TemporalSession = copy(
        phase = if (poweredOn) TemporalPhase.COCKPIT_READY else TemporalPhase.STANDBY,
    )

    companion object {
        /** Initializes a brand-new Discover session anchored strictly to today's actual local calendar date. */
        fun startFresh(sessionId: Long, today: TemporalDate = TemporalDate.today()): TemporalSession =
            TemporalSession(
                sessionId = sessionId,
                poweredOn = true,
                presentDate = today,
                currentOrigin = today,
                originPrecision = TemporalPrecision.DAY,
                selectedDestination = today,
                destinationSelected = false,
                precision = TemporalPrecision.MONTH,
                phase = TemporalPhase.COCKPIT_READY,
            )
    }
}
