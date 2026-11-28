/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

/** What to do with the screens present: apply a record, use one screen, ask, or offer setup. */
sealed interface Resolution {
    /** A confirmed record fits the screens present; show its roles on [assignment]. */
    data class Apply(val arrangement: Arrangement, val assignment: Map<Label, Int>, val confidence: MatchConfidence) : Resolution
    /** Everything on one display. [preserved] are confirmed records kept untouched for when their screens return. */
    data class SingleScreen(val sessionId: Int, val preserved: List<Arrangement>) : Resolution
    /** Identical or equally fitting screens: ask with numbered identification, never guess. */
    data class NeedsIdentification(val sessionIds: Set<Int>) : Resolution
    /** Two or more usable screens and no record fits: offer setup, or the chooser when there are more than two. */
    data class NeedsSetup(val sessionIds: Set<Int>) : Resolution
    /** A game is running: nothing moves until the user returns. */
    data class Deferred(val current: Resolution) : Resolution
    /** No usable display and no default display observed at all. */
    data object NoSurface : Resolution
}

/**
 * docs/baselines/IMPLEMENTATION-BASELINE-14.md. Pure: reads what is known now, returns what to do, writes nothing.
 * Records are only ever read here, so no situation this function sees can rewrite a confirmed arrangement.
 */
object ArrangementResolver {

    fun resolve(observation: CapabilityObservation, records: Collection<Arrangement>, gameplayActive: Boolean,
        current: Resolution? = null, launcherSessionId: Int? = null): Resolution {
        val usable = UsableSurfaces.usable(observation)
        val proposed = propose(observation, usable, records)
        if (!gameplayActive || current == null || proposed == current) return proposed
        // The launcher itself must survive losing its display during a game; the game is never touched.
        val launcherLost = launcherSessionId != null && usable.none { it.sessionId == launcherSessionId }
        return if (launcherLost && proposed is Resolution.SingleScreen) proposed else Resolution.Deferred(current)
    }

    private fun propose(observation: CapabilityObservation, usable: List<DisplayObservation>, records: Collection<Arrangement>): Resolution {
        val candidates = usable.map { ObservedCandidate(it.sessionId, DisplaySignature.of(it)) }
        val sorted = records.sortedBy { it.configurationKey }
        val fits = ArrayList<Resolution.Apply>()
        val ambiguous = HashSet<Int>()
        for (record in sorted) {
            val matches = DisplayMatching.match(record.labels, confirmedBefore = true, observed = candidates)
            val assigned = matches.mapNotNull { (label, match) -> (match as? LabelMatch.Assigned)?.let { label to it } }.toMap()
            when {
                assigned.size == matches.size && assigned.values.map { it.sessionId }.toSet().size == assigned.size -> {
                    val confidence = if (assigned.values.all { it.confidence == MatchConfidence.Confirmed }) MatchConfidence.Confirmed
                        else MatchConfidence.Probable
                    fits += Resolution.Apply(record, assigned.mapValues { it.value.sessionId }, confidence)
                }
                // Only a record whose displays are all present can be ambiguous; a missing display is loss, not doubt.
                matches.values.none { it == LabelMatch.Unknown } && matches.values.any { it is LabelMatch.Ambiguous } ->
                    matches.values.forEach { match -> if (match is LabelMatch.Ambiguous) ambiguous += match.sessionIds }
            }
        }
        if (fits.isNotEmpty()) {
            val ranked = fits.sortedWith(compareByDescending<Resolution.Apply> { it.confidence == MatchConfidence.Confirmed }
                .thenByDescending { it.assignment.size })
            val best = ranked.first()
            val tied = ranked.filter { it.confidence == best.confidence && it.assignment.size == best.assignment.size }
            return if (tied.size == 1) best else Resolution.NeedsIdentification(tied.flatMap { it.assignment.values }.toSet())
        }
        if (ambiguous.isNotEmpty()) return Resolution.NeedsIdentification(ambiguous)
        if (usable.size >= 2) return Resolution.NeedsSetup(usable.map { it.sessionId }.toSet())
        val single = usable.singleOrNull() ?: observation.displays.firstOrNull { it.isDefault } ?: return Resolution.NoSurface
        return Resolution.SingleScreen(single.sessionId, sorted)
    }
}
