/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

import kotlin.math.roundToInt

/** A rotation-normalized mode: short side, long side, refresh rounded to whole hertz. */
data class ModeKey(val shortPx: Int, val longPx: Int, val refreshHz: Int)

/**
 * Identity signals for one display, per DISPLAYS.md. Null means unknown and never matches anything.
 * The session ID, current resolution, rotation and enumeration position are deliberately absent.
 */
data class DisplaySignature(
    val productName: String?,
    val builtIn: Boolean?,
    val sizeMm: Pair<Int, Int>?,
    val modes: Set<ModeKey>?,
    val name: String?,
) {
    /** Deterministic text form, used only to order signatures inside a configuration key. */
    val canonical: String get() = listOf(productName, builtIn?.toString(), sizeMm?.let { "${it.first}x${it.second}" },
        modes?.sortedWith(compareBy({ it.shortPx }, { it.longPx }, { it.refreshHz }))?.joinToString(",") { "${it.shortPx}x${it.longPx}@${it.refreshHz}" },
        name).joinToString("|") { value -> value?.let { "${it.length}:$it" } ?: "-" }

    companion object {
        fun of(display: DisplayObservation) = DisplaySignature(
            productName = (display.productName as? Observed.Known)?.value,
            builtIn = (display.builtIn as? Observed.Known)?.value,
            sizeMm = (display.physicalSizeMm as? Observed.Known)?.value?.let { (a, b) ->
                minOf(a, b).roundToInt() to maxOf(a, b).roundToInt()
            },
            modes = (display.supportedModes as? Observed.Known)?.value?.map {
                ModeKey(minOf(it.widthPx, it.heightPx), maxOf(it.widthPx, it.heightPx), it.refreshHz.roundToInt())
            }?.toSet(),
            name = (display.name as? Observed.Known)?.value,
        )
    }
}

/** A screen's number in an arrangement, as the numbered identification shows it. */
enum class Label { One, Two }

/** How sure a match of a recorded screen to a present one is. */
enum class MatchConfidence { Confirmed, Probable }

/** Which present screen, if any, a recorded label's signature matches. */
sealed interface LabelMatch {
    data class Assigned(val sessionId: Int, val confidence: MatchConfidence) : LabelMatch
    /** Two or more displays fit equally well, or one display fits two labels: ask, never guess. */
    data class Ambiguous(val sessionIds: Set<Int>) : LabelMatch
    data object Unknown : LabelMatch
}

/** A present screen, by its session ID and the signature it shows now. */
data class ObservedCandidate(val sessionId: Int, val signature: DisplaySignature)

/** Identity matching and confidence, docs/baselines/IMPLEMENTATION-BASELINE-12.md §3. */
object DisplayMatching {

    /** Agreement counts by strength, or null when any known signal contradicts. */
    internal data class Score(val strong: Int, val moderate: Int, val weak: Int) : Comparable<Score> {
        val any get() = strong + moderate + weak > 0
        override fun compareTo(other: Score) = compareValuesBy(this, other, { it.strong }, { it.moderate }, { it.weak })
    }

    internal fun score(saved: DisplaySignature, observed: DisplaySignature): Score? {
        var strong = 0; var moderate = 0; var weak = 0
        fun <T> signal(a: T?, b: T?, agree: () -> Unit): Boolean {
            if (a == null || b == null) return true
            if (a != b) return false
            agree(); return true
        }
        if (!signal(saved.productName, observed.productName) { strong++ }) return null
        if (!signal(saved.builtIn, observed.builtIn) { strong++ }) return null
        if (!signal(saved.sizeMm, observed.sizeMm) { moderate++ }) return null
        if (!signal(saved.modes, observed.modes) { moderate++ }) return null
        if (!signal(saved.name, observed.name) { weak++ }) return null
        return Score(strong, moderate, weak)
    }

    fun match(saved: Map<Label, DisplaySignature>, confirmedBefore: Boolean, observed: Collection<ObservedCandidate>): Map<Label, LabelMatch> {
        require(observed.map { it.sessionId }.toSet().size == observed.size) { "Session IDs must be distinct" }
        val best = saved.mapValues { (_, signature) ->
            val scored = observed.mapNotNull { candidate -> score(signature, candidate.signature)?.takeIf { it.any }?.let { candidate to it } }
            val top = scored.maxOfOrNull { it.second }
            top to scored.filter { it.second == top }.map { it.first }
        }
        // A display that is the single best fit for two labels cannot be assigned to either.
        val singleWinners = best.values.mapNotNull { (_, winners) -> winners.singleOrNull()?.sessionId }
        val contested = singleWinners.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        return best.mapValues { (_, value) ->
            val (top, winners) = value
            when {
                top == null || winners.isEmpty() -> LabelMatch.Unknown
                winners.size > 1 -> LabelMatch.Ambiguous(winners.map { it.sessionId }.toSet())
                winners.single().sessionId in contested -> LabelMatch.Ambiguous(setOf(winners.single().sessionId))
                else -> LabelMatch.Assigned(winners.single().sessionId,
                    if (top.strong > 0 && confirmedBefore) MatchConfidence.Confirmed else MatchConfidence.Probable)
            }
        }
    }
}

/** The user's answer to "which number is where", never inferred. */
sealed interface PhysicalLayout {
    val labels: Set<Label>
    data class Single(val label: Label) : PhysicalLayout { override val labels get() = setOf(label) }
    data class Vertical(val top: Label, val bottom: Label) : PhysicalLayout {
        init { require(top != bottom) }
        override val labels get() = setOf(top, bottom)
    }
    data class SideBySide(val left: Label, val right: Label) : PhysicalLayout {
        init { require(left != right) }
        override val labels get() = setOf(left, right)
    }
}

/** Where content appears. Stored apart from physical layout; changing one never rewrites the other. */
data class ContentRoles(val gamesOn: Label, val libraryOn: Label)

/** A confirmed arrangement: each numbered screen's signature, how they sit physically, and where content goes. */
data class Arrangement(
    val labels: Map<Label, DisplaySignature>,
    val layout: PhysicalLayout,
    val roles: ContentRoles,
) {
    init {
        require(labels.isNotEmpty()) { "An arrangement names at least one display" }
        require(labels.keys.containsAll(layout.labels)) { "Layout refers to an unlabelled display" }
        require(labels.keys.containsAll(setOf(roles.gamesOn, roles.libraryOn))) { "Roles refer to an unlabelled display" }
        require(labels.values.toSet().size == labels.size) { "Two labels cannot share one signature" }
    }

    /** Separate record per display set, so handheld and docked configurations never overwrite each other. */
    val configurationKey: String get() = configurationKey(labels.values)

    fun withLayout(layout: PhysicalLayout) = copy(layout = layout)
    fun withRoles(roles: ContentRoles) = copy(roles = roles)

    companion object {
        fun configurationKey(signatures: Collection<DisplaySignature>): String =
            signatures.map { it.canonical }.sorted().joinToString("||")
    }
}
