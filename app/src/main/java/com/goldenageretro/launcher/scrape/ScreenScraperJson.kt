/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * ScreenScraper answers as Android JSON objects, with their nesting bounded first (baseline 123; INV-09, INV-48).
 * Android's JSONObject reads each nested object or array by recursion, so a small answer nested deeply enough could
 * exhaust the stack whatever its byte limit. Before it is read, the text is scanned once, without recursion or copies,
 * and refused when more than [MAX_DEPTH] objects and arrays are open at once, the root included.
 *
 * The scan follows Android's own JSONTokener lexically, so it counts exactly the containers JSONObject would open:
 * an initial byte-order mark is skipped; brackets inside single- or double-quoted strings (with their backslash
 * escapes), block comments and `//` or `#` line comments count nothing; an unquoted literal runs to Android's literal
 * delimiters, so a quote inside one opens no string; `=>` is one separator; and scanning stops once the first root
 * value ends, because JSONObject ignores what follows. Everything else, malformed text included, is JSONObject's to
 * accept or refuse, unchanged.
 */
internal object ScreenScraperJson {
    /** The most objects and arrays open at once in an answer, the root included: a conservative development limit. */
    const val MAX_DEPTH = 64

    private const val BOM = '\uFEFF'
    private const val TOO_DEEP = "Answer nested too deeply"

    /** Android JSONTokener's whitespace between tokens. */
    private const val SPACE = " \t\r\n"

    /** Android JSONTokener's end of an unquoted literal (`nextToInternal`), with line ends. */
    private const val LITERAL_END = "{}[]/\\:,=;# \t\u000c\r\n"

    /** [text] as a JSON object, refused with a [JSONException] naming none of it when nested too deeply. */
    fun parseObject(text: String): JSONObject {
        admit(text)
        return JSONObject(text)
    }

    /** Arrays use the same existing lexical depth admission, including backup sections (baseline745). */
    fun parseArray(text: String): JSONArray {
        admit(text)
        return JSONArray(text)
    }

    /** Throws when the first root value of [text] opens more than [MAX_DEPTH] containers at once. */
    private fun admit(text: String) {
        var pos = if (text.isNotEmpty() && text[0] == BOM) 1 else 0
        var depth = 0
        var started = false
        while (pos < text.length && !(started && depth <= 0)) {
            if (significant(text, pos)) {
                depth += nesting(text[pos])
                if (depth > MAX_DEPTH) throw JSONException(TOO_DEEP)
                started = true
            }
            pos = tokenEnd(text, pos)
        }
    }

    /** True for a token JSONObject reads, false for whitespace or a comment it skips. */
    private fun significant(text: String, pos: Int): Boolean = text[pos] !in SPACE && !comment(text, pos)

    /** How a token starting with [c] changes the number of open containers. */
    private fun nesting(c: Char): Int = when (c) {
        '{', '[' -> 1
        '}', ']' -> -1
        else -> 0
    }

    private fun comment(text: String, pos: Int): Boolean = text[pos] == '#' ||
        (text[pos] == '/' && pos + 1 < text.length && (text[pos + 1] == '*' || text[pos + 1] == '/'))

    /** Where the token, comment or whitespace character starting at [pos] ends. Always after [pos]. */
    private fun tokenEnd(text: String, pos: Int): Int {
        val c = text[pos]
        return when {
            text.startsWith("/*", pos) -> text.indexOf("*/", pos + 2).let { if (it < 0) text.length else it + 2 }
            c == '#' || text.startsWith("//", pos) -> lineEnd(text, pos + 1)
            c == '"' || c == '\'' -> stringEnd(text, pos + 1, c)
            // Android skips one '>' after an object's ':' or '=' separator.
            c == ':' || c == '=' -> if (pos + 1 < text.length && text[pos + 1] == '>') pos + 2 else pos + 1
            c in LITERAL_END -> pos + 1
            else -> literalEnd(text, pos)
        }
    }

    /** Past the line end (CR or LF) after [from], as Android's `skipToEndOfLine`. */
    private fun lineEnd(text: String, from: Int): Int {
        var i = from
        while (i < text.length && text[i] != '\r' && text[i] != '\n') i++
        return minOf(i + 1, text.length)
    }

    /** Past the closing [quote] of a string whose text starts at [from]; a backslash escapes the next character. */
    private fun stringEnd(text: String, from: Int, quote: Char): Int {
        var i = from
        while (i < text.length && text[i] != quote) i += if (text[i] == '\\') 2 else 1
        return minOf(i + 1, text.length)
    }

    /** The end of an unquoted literal starting at [pos], whose first character is not a delimiter. */
    private fun literalEnd(text: String, pos: Int): Int {
        var i = pos
        while (i < text.length && text[i] !in LITERAL_END) i++
        return i
    }
}
