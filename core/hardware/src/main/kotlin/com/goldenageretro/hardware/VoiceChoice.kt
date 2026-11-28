/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

/**
 * The numbered results as shown. [occurrence] names this list: a new search, a changed library or a closed list is another
 * one. [ids] are its stable game IDs in shown order, numbered from 1; [highlighted] is the row really selected, if any.
 */
data class ShownResults(val occurrence: Long, val ids: List<String>, val highlighted: String?)

/** An exact English command word or number, never a near or sound-alike match. */
sealed interface VoiceCommand {
    data class Number(val value: Int) : VoiceCommand
    /** Zero, negative, a fraction or too large: a number that never selects. */
    data object InvalidNumber : VoiceCommand
    data object Yes : VoiceCommand
    data object More : VoiceCommand
    data object Cancel : VoiceCommand
}

/** What a hold's final words do to the shown results. */
sealed interface VoiceDecision {
    /** Ordinary search with the heard words. */
    data object Search : VoiceDecision
    /** Play this game through the same choice a button makes, once. */
    data class Choose(val id: String) : VoiceDecision
    /** Select and show this row ("more"); nothing starts. */
    data class Reveal(val id: String) : VoiceDecision
    /** "more" with nothing unseen left: the list stays where it is. */
    data object AtEnd : VoiceDecision
    /** "cancel": the list and selection close. */
    data object Close : VoiceDecision
    /** Late, repeated, revoked, changed or out of range: nothing happens. */
    data object Ignore : VoiceDecision
}

/** The list captured when a hold began, and every session at or before [consumedThrough] already used. */
data class VoiceChoiceState(val captured: Capture? = null, val consumedThrough: Long = 0) {
    data class Capture(val session: Long, val shown: ShownResults?)
}

/** The voice-choice state after one event, and its decision. */
data class VoiceChoiceStep(val state: VoiceChoiceState, val decision: VoiceDecision)

/**
 * Spoken choice from the shown numbered results (IMP-28.03, baseline 114; INV-12/161/163/165/166). Pure and deterministic.
 *
 * A hold [begin]s by capturing the list and highlight then shown. Its final words act only if that same hold's capture is
 * still open, and only once: a later, repeated, revoked or replaced result does nothing. Only exact command text acts —
 * a whole number, "number" and a number, "yes", "more" or "cancel" — never a near or sound-alike word, and a strong title
 * match ([heard]'s titleMatch, the search's own policy) is always a search. Search, play and start words only search.
 * English words only; other languages are not claimed.
 */
object VoiceChoice {
    private val ONES = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven",
        "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
    private val TENS = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val DIGITS = Regex("[0-9]+")
    /** Signed, decimal or otherwise not a whole positive number. */
    private val NOT_WHOLE = Regex("[-+−]?[0-9]+(?:[.,][0-9]+)?")

    /** The exact command [text] says, or null when it is not one (then it may only be a search). */
    fun command(text: String): VoiceCommand? {
        val words = words(text)
        when (words) {
            "yes" -> return VoiceCommand.Yes
            "more" -> return VoiceCommand.More
            "cancel" -> return VoiceCommand.Cancel
        }
        val spoken = words.removePrefix("number ").takeIf { it != words || !words.startsWith("number") } ?: return null
        return number(spoken)
    }

    /** A hold opened [session] while [shown] was on screen; an already used session captures nothing. */
    fun begin(state: VoiceChoiceState, session: Long, shown: ShownResults?): VoiceChoiceState =
        if (session <= state.consumedThrough) state else state.copy(captured = VoiceChoiceState.Capture(session, shown))

    /** Cancel, leaving the screen, the app hidden: nothing heard for the open hold may act. */
    fun revoke(state: VoiceChoiceState): VoiceChoiceState = state.copy(captured = null)

    /**
     * The final [text] of hold [session], with [current] now shown and [lastSeen] the last fully visible row's index (-1 for
     * none). [titleMatch] is true when the words already name a library title.
     */
    fun heard(state: VoiceChoiceState, session: Long, text: String, titleMatch: Boolean, current: ShownResults?, lastSeen: Int): VoiceChoiceStep {
        val capture = state.captured
        // Late, repeated or from another hold: nothing, and the live hold's capture is left alone.
        if (session <= state.consumedThrough || capture == null || capture.session != session) return VoiceChoiceStep(state, VoiceDecision.Ignore)
        val used = VoiceChoiceState(captured = null, consumedThrough = session)
        val command = if (titleMatch) null else command(text)
        val atStart = capture.shown
        val decision = when {
            command == null -> VoiceDecision.Search
            command == VoiceCommand.Cancel -> VoiceDecision.Close
            atStart == null -> VoiceDecision.Search
            current == null || current.occurrence != atStart.occurrence || current.ids != atStart.ids -> VoiceDecision.Ignore
            else -> act(command, atStart, current, lastSeen)
        }
        return VoiceChoiceStep(used, decision)
    }

    private fun act(command: VoiceCommand, atStart: ShownResults, current: ShownResults, lastSeen: Int): VoiceDecision = when (command) {
        is VoiceCommand.Number -> current.ids.getOrNull(command.value - 1)?.let { VoiceDecision.Choose(it) } ?: VoiceDecision.Ignore
        VoiceCommand.Yes -> atStart.highlighted?.takeIf { it == current.highlighted && it in current.ids }
            ?.let { VoiceDecision.Choose(it) } ?: VoiceDecision.Ignore
        VoiceCommand.More -> current.ids.getOrNull(maxOf(lastSeen, -1) + 1)?.let { VoiceDecision.Reveal(it) } ?: VoiceDecision.AtEnd
        VoiceCommand.InvalidNumber -> VoiceDecision.Ignore
        VoiceCommand.Cancel -> VoiceDecision.Close
    }

    /** Lower case, compatibility forms folded, end punctuation dropped, hyphens between words read as spaces. */
    private fun words(text: String): String =
        java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC).lowercase(java.util.Locale.ROOT).trim()
            .trimEnd('.', '!', '?', ',').trim()
            .replace(Regex("(?<=\\p{L})-(?=\\p{L})"), " ")
            .replace(Regex("\\s+"), " ")

    private fun number(spoken: String): VoiceCommand? {
        if (spoken.matches(DIGITS)) {
            // A whole number as written: no leading zero, and within range of a list position.
            val value = spoken.toIntOrNull()
            return if (value == null || value < 1 || spoken.startsWith("0")) VoiceCommand.InvalidNumber else VoiceCommand.Number(value)
        }
        if (spoken.matches(NOT_WHOLE)) return VoiceCommand.InvalidNumber
        val parts = spoken.split(' ')
        if (parts.first() in setOf("minus", "negative") && parts.size > 1 && wordNumber(parts.drop(1)) != null) return VoiceCommand.InvalidNumber
        val point = parts.indexOf("point")
        if (point > 0 && wordNumber(parts.take(point)) != null) return VoiceCommand.InvalidNumber
        val value = wordNumber(parts) ?: return null
        return if (value < 1) VoiceCommand.InvalidNumber else VoiceCommand.Number(value)
    }

    /** One to ninety-nine in English words ("twenty one"), zero as 0; anything else null. */
    private fun wordNumber(parts: List<String>): Int? = when (parts.size) {
        1 -> ONES.indexOf(parts[0]).takeIf { it >= 0 } ?: TENS.indexOf(parts[0]).takeIf { it >= 0 }?.let { 20 + it * 10 }
        2 -> TENS.indexOf(parts[0]).takeIf { it >= 0 }?.let { tens ->
            ONES.indexOf(parts[1]).takeIf { it in 1..9 }?.let { 20 + tens * 10 + it }
        }
        else -> null
    }
}
