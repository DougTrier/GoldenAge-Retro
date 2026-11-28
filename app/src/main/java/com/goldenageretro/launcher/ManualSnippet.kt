/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import java.text.Normalizer
import java.util.Locale

/**
 * The Manual search's words: runs of letters and digits after NFKC and root lower case, repeats kept. This is the
 * literal search's own policy, repeated here because that file stays byte-exact (baseline 169); `ManualSnippetTest`
 * checks the two agree on every bundled topic and on accent, width, case, ligature and locale inputs (baseline 178).
 */
internal object ManualWords {
    fun tokens(text: String): List<String> {
        val normal = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        val found = ArrayList<String>()
        val word = StringBuilder()
        var at = 0
        while (at < normal.length) {
            val point = normal.codePointAt(at)
            if (Character.isLetterOrDigit(point)) word.appendCodePoint(point)
            else if (word.isNotEmpty()) { found += word.toString(); word.setLength(0) }
            at += Character.charCount(point)
        }
        if (word.isNotEmpty()) found += word.toString()
        return found
    }
}

/** A result's snippet: its text and the character ranges of whole query words to show in semibold. */
internal data class ManualSnippet(val text: String, val words: List<IntRange>)

/**
 * The snippet for a result (baseline 178, D-E): the first sentence of [body] holding a whole word of [query], else its
 * first sentence (an exact-phrase hit may share no word with the text). Longer than [LIMIT] characters, it is cut
 * at the last space before the limit, never inside a supplementary character, and ends in a real "…", so nothing is
 * clipped by drawing. Text is taken from the bundled topic only.
 */
internal object ManualSnippets {
    const val LIMIT = 140
    private val ENDS = Regex("(?<=[.!?])\\s+|\\n+")

    fun of(body: String, query: String): ManualSnippet {
        val wanted = ManualWords.tokens(query).toSet()
        val sentences = body.split(ENDS).map { it.trim() }.filter { it.isNotEmpty() }
        val chosen = sentences.firstOrNull { sentence -> ManualWords.tokens(sentence).any { it in wanted } }
            ?: sentences.firstOrNull().orEmpty()
        val text = if (chosen.length <= LIMIT) chosen else cut(chosen) + "…"
        return ManualSnippet(text, ranges(text, wanted))
    }

    /**
     * The first [LIMIT] UTF-16 units of [sentence], one fewer when the last would be a high surrogate (baseline 178C1),
     * so a supplementary character is never split; then up to the last space, if there is one.
     */
    private fun cut(sentence: String): String {
        val end = if (Character.isHighSurrogate(sentence[LIMIT - 1])) LIMIT - 1 else LIMIT
        return sentence.substring(0, end).substringBeforeLast(' ')
    }

    /** The ranges in [text] of runs of letters and digits that are each exactly one wanted word. */
    private fun ranges(text: String, wanted: Set<String>): List<IntRange> {
        val found = ArrayList<IntRange>()
        var start = -1
        var at = 0
        while (at <= text.length) {
            val point = if (at < text.length) text.codePointAt(at) else -1
            val inWord = point >= 0 && Character.isLetterOrDigit(point)
            if (inWord && start < 0) start = at
            if (!inWord && start >= 0) {
                ManualWords.tokens(text.substring(start, at)).singleOrNull()?.takeIf { it in wanted }
                    ?.let { found += start until at }
                start = -1
            }
            at += if (point >= 0) Character.charCount(point) else 1
        }
        return found
    }
}
