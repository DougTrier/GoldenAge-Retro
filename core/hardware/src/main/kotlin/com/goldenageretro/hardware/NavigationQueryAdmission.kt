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
 * One query boundary for the launcher's typed and heard local lookups (baseline253). Raw UTF-16 work is bounded
 * before normalization; malformed/control/format text is refused, never repaired. Scalars count the checked NFKC
 * and root-case text before punctuation is separated. Words use the matcher's existing canonical separation.
 * This pure admission retains no query and performs no lookup, navigation, storage or network action.
 */
object NavigationQueryAdmission {
    const val MAX_RAW_UNITS = 1024
    const val MAX_SCALARS = 256
    const val MAX_WORDS = 32

    sealed interface Result
    /** Nothing to look up. */
    data object Blank : Result
    /** Checked, canonical words for the existing matcher; never a route or action. */
    data class Admitted(val normalized: String) : Result
    /** Only the reason, never rejected input. */
    data class Refused(val reason: NavigationRefusal) : Result

    fun admit(raw: String): Result {
        if (raw.length > MAX_RAW_UNITS) return Refused(NavigationRefusal.QUERY_TOO_LONG)
        // Whitespace has no surrogate, NUL or format character and needs no compatibility expansion.
        if (raw.isBlank()) return Blank
        val text = when (val checked = NavigationText.normalized(raw, MAX_RAW_UNITS, NavigationRefusal.QUERY_TOO_LONG)) {
            is NavigationText.Refused -> return Refused(checked.reason)
            is NavigationText.Normalized -> checked.text
        }
        if (text.codePointCount(0, text.length) > MAX_SCALARS) return Refused(NavigationRefusal.NORMALIZED_TOO_LONG)
        val words = NavigationText.words(text)
        return when {
            words.isEmpty() -> Blank
            words.count { it == ' ' } + 1 > MAX_WORDS -> Refused(NavigationRefusal.QUERY_TOO_MANY_WORDS)
            else -> Admitted(words)
        }
    }
}
