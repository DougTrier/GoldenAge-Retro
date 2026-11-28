/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.text.Normalizer
import java.util.Locale

/**
 * The Latin letter a title is filed under in the Library's A to Z: its first character after compatibility
 * normalization (NFKC), decomposed (NFD) and upper-cased without the phone's language (INV-421). The browse's groups,
 * its letter keys and a game query's Title A–Z all use this one rule, so a title stays in one group whatever the
 * language set on the phone ("iCarly" is I in Turkish too) or the Unicode form its name arrived in (a precomposed and
 * a decomposed "Ōkami" are both O; fullwidth "Ｍario" is M).
 */
object LibraryTitleInitial {
    /** A to Z, or null when the title's first character is no Latin letter (digits, other scripts, symbols, empty). */
    fun latin(label: String): Char? {
        val compatibility = Normalizer.normalize(label, Normalizer.Form.NFKC)
        if (compatibility.isEmpty()) return null
        val decomposed = Normalizer.normalize(compatibility, Normalizer.Form.NFD)
        return decomposed.substring(0, Character.charCount(decomposed.codePointAt(0))).uppercase(Locale.ROOT)
            .firstOrNull()?.takeIf { it in 'A'..'Z' }
    }
}
