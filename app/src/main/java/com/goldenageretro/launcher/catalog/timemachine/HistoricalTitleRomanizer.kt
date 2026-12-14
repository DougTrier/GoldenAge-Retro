/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import java.text.Normalizer

/**
 * Normalizes non-Latin historical archive titles into readable English / Romanized script for
 * display in the Year in Review newspaper and Discover lists without fabricating translations:
 *
 * 1. Latin-script titles pass through unchanged.
 * 2. When a title contains Japanese/Chinese/Korean script and the archive record carries a
 *    source-attested English or Romanized (`ja-latn`) alias, returns that verified alias.
 * 3. When a title contains Japanese Kana (Hiragana/Katakana) with no Kanji/Hanzi and no Latin
 *    alias, applies deterministic Modified Hepburn phonetic transliteration.
 * 4. Otherwise returns the original title verbatim so no unverified translation is ever invented.
 */
internal fun readableHistoricalTitle(title: String, aliases: List<String> = emptyList()): String {
    val clean = title.trim()
    if (clean.isEmpty() || !containsNonLatinCjk(clean)) return clean
    val attestedLatin = aliases.firstOrNull { alias ->
        val a = alias.trim()
        a.length >= 2 && !containsNonLatinCjk(a) && a.any { it in 'A'..'Z' || it in 'a'..'z' }
    }?.trim()
    if (attestedLatin != null) return attestedLatin
    if (!containsIdeographOrHangul(clean) && containsKana(clean)) {
        val romanized = kanaToRomaji(clean)
        if (romanized.isNotBlank()) return romanized
    }
    return clean
}

internal fun containsNonLatinCjk(text: String): Boolean = text.any { ch ->
    ch in '\u3040'..'\u30FF' || // Hiragana & Katakana
        ch in '\u31F0'..'\u31FF' || // Katakana Phonetic Extensions
        ch in '\u3400'..'\u4DBF' || // CJK Unified Ideographs Extension A
        ch in '\u4E00'..'\u9FFF' || // CJK Unified Ideographs
        ch in '\uAC00'..'\uD7AF' || // Hangul Syllables
        ch in '\uFF65'..'\uFF9F' // Halfwidth Katakana
}

private fun containsKana(text: String): Boolean = text.any { ch ->
    ch in '\u3041'..'\u3096' || ch in '\u30A1'..'\u30FA' || ch in '\uFF65'..'\uFF9F'
}

private fun containsIdeographOrHangul(text: String): Boolean = text.any { ch ->
    ch in '\u3400'..'\u4DBF' || ch in '\u4E00'..'\u9FFF' || ch in '\uAC00'..'\uD7AF'
}

/** Deterministic Modified Hepburn phonetic transliteration for pure Kana + ASCII titles. */
internal fun kanaToRomaji(raw: String): String {
    val normalized = Normalizer.normalize(raw, Normalizer.Form.NFKC)
    val hira = buildString(normalized.length) {
        for (ch in normalized) {
            append(
                when {
                    ch in '\u30A1'..'\u30F6' -> (ch.code - 0x60).toChar()
                    ch == '\u30FB' -> ' ' // Katakana middle dot -> word separator
                    ch == '\u3000' -> ' '
                    else -> ch
                },
            )
        }
    }
    val out = StringBuilder(hira.length * 2)
    var i = 0
    while (i < hira.length) {
        val ch = hira[i]
        if (ch == 'っ' && i + 1 < hira.length) {
            val next = lookupDigraph(hira, i + 1) ?: lookupSingleKana(hira[i + 1])
            if (!next.isNullOrEmpty() && next[0] in 'a'..'z') {
                out.append(if (next.startsWith("ch")) 't' else next[0])
                i++
                continue
            }
        }
        if (ch == 'ー') {
            i++
            continue
        }
        val dig = if (i + 1 < hira.length) lookupDigraph(hira, i) else null
        if (dig != null) {
            out.append(dig)
            i += 2
            continue
        }
        val single = lookupSingleKana(ch)
        if (single != null) {
            out.append(single)
            i++
            continue
        }
        out.append(ch)
        i++
    }
    return out.toString()
        .replace(Regex("\\s+"), " ")
        .trim()
        .split(' ')
        .joinToString(" ") { word ->
            if (word.isEmpty() || word.any { it in 'A'..'Z' }) {
                word
            } else {
                word.replaceFirstChar { it.uppercaseChar() }
            }
        }
}

private fun lookupDigraph(s: String, idx: Int): String? {
    if (idx + 1 >= s.length) return null
    return KANA_DIGRAPHS[s.substring(idx, idx + 2)]
}

private fun lookupSingleKana(ch: Char): String? = KANA_SINGLES[ch]

private val KANA_DIGRAPHS = mapOf(
    "きゃ" to "kya", "きゅ" to "kyu", "きょ" to "kyo",
    "しゃ" to "sha", "しゅ" to "shu", "しょ" to "sho", "しぇ" to "she",
    "ちゃ" to "cha", "ちゅ" to "chu", "ちょ" to "cho", "ちぇ" to "che",
    "にゃ" to "nya", "にゅ" to "nyu", "にょ" to "nyo",
    "ひゃ" to "hya", "ひゅ" to "hyu", "ひょ" to "hyo",
    "みゃ" to "mya", "みゅ" to "myu", "みょ" to "myo",
    "りゃ" to "rya", "りゅ" to "ryu", "りょ" to "ryo",
    "ぎゃ" to "gya", "ぎゅ" to "gyu", "ぎょ" to "gyo",
    "じゃ" to "ja", "じゅ" to "ju", "じょ" to "jo", "じぇ" to "je",
    "びゃ" to "bya", "びゅ" to "byu", "びょ" to "byo",
    "ぴゃ" to "pya", "ぴゅ" to "pyu", "ぴょ" to "pyo",
    "ふぁ" to "fa", "ふぃ" to "fi", "ふぇ" to "fe", "ふぉ" to "fo",
    "てぃ" to "ti", "でぃ" to "di", "とぅ" to "tu", "どぅ" to "du",
    "うぃ" to "wi", "うぇ" to "we", "うぉ" to "wo",
    "ゔぁ" to "va", "ゔぃ" to "vi", "ゔぇ" to "ve", "ゔぉ" to "vo",
    "つぁ" to "tsa", "つぃ" to "tsi", "つぇ" to "tse", "つぉ" to "tso",
)

private val KANA_SINGLES = mapOf(
    'あ' to "a", 'い' to "i", 'う' to "u", 'え' to "e", 'お' to "o",
    'ぁ' to "a", 'ぃ' to "i", 'ぅ' to "u", 'ぇ' to "e", 'ぉ' to "o",
    'か' to "ka", 'き' to "ki", 'く' to "ku", 'け' to "ke", 'こ' to "ko",
    'さ' to "sa", 'し' to "shi", 'す' to "su", 'せ' to "se", 'そ' to "so",
    'た' to "ta", 'ち' to "chi", 'つ' to "tsu", 'て' to "te", 'と' to "to",
    'な' to "na", 'に' to "ni", 'ぬ' to "nu", 'ね' to "ne", 'の' to "no",
    'は' to "ha", 'ひ' to "hi", 'ふ' to "fu", 'へ' to "he", 'ほ' to "ho",
    'ま' to "ma", 'み' to "mi", 'む' to "mu", 'め' to "me", 'も' to "mo",
    'や' to "ya", 'ゆ' to "yu", 'よ' to "yo",
    'ゃ' to "ya", 'ゅ' to "yu", 'ょ' to "yo",
    'ら' to "ra", 'り' to "ri", 'る' to "ru", 'れ' to "re", 'ろ' to "ro",
    'わ' to "wa", 'ゐ' to "wi", 'ゑ' to "we", 'を' to "o", 'ん' to "n",
    'が' to "ga", 'ぎ' to "gi", 'ぐ' to "gu", 'げ' to "ge", 'ご' to "go",
    'ざ' to "za", 'じ' to "ji", 'ず' to "zu", 'ぜ' to "ze", 'ぞ' to "zo",
    'だ' to "da", 'ぢ' to "ji", 'づ' to "zu", 'で' to "de", 'ど' to "do",
    'ば' to "ba", 'び' to "bi", 'ぶ' to "bu", 'べ' to "be", 'ぼ' to "bo",
    'ぱ' to "pa", 'ぴ' to "pi", 'ぷ' to "pu", 'ぺ' to "pe", 'ぽ' to "po",
    'ゔ' to "vu",
)
