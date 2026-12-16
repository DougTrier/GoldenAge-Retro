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

    /**
     * Pure-Kotlin strict RFC 8259 JSON object parser bounded to [MAX_DEPTH] containers (INV-EX-07). Preserves exact
     * JSON value types (`Map`, `List`, `String`, `Long`, `Double`, `Boolean`, `null`) without Android `org.json` type
     * coercions, and rejects trailing non-whitespace tokens or malformed input by returning null.
     */
    fun parseStrictObject(text: String): Map<String, Any?>? {
        val reader = StrictJsonReader(text, MAX_DEPTH)
        val value = reader.readObject() ?: return null
        return if (reader.atEnd()) value else null
    }

    /** Pure-Kotlin strict RFC 8259 JSON array parser bounded to [MAX_DEPTH] containers (INV-EX-07, INV-EX-08). */
    fun parseStrictArray(text: String): List<Any?>? {
        val reader = StrictJsonReader(text, MAX_DEPTH)
        val value = reader.readArray() ?: return null
        return if (reader.atEnd()) value else null
    }

    private class StrictJsonReader(private val s: String, private val maxDepth: Int) {
        private var i = if (s.isNotEmpty() && s[0] == BOM) 1 else 0
        private var depth = 0
        private var failed = false

        fun atEnd(): Boolean {
            skipWs()
            return !failed && i == s.length
        }

        private fun skipWs() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\r' || s[i] == '\n')) i++
        }

        fun readObject(): Map<String, Any?>? {
            skipWs()
            if (i >= s.length || s[i] != '{' || depth >= maxDepth) { failed = true; return null }
            depth++
            i++
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (i < s.length && s[i] == '}') { i++; depth--; return map }
            while (true) {
                val key = readString() ?: return null
                skipWs()
                if (i >= s.length || s[i] != ':') { failed = true; return null }
                i++
                val value = readValue()
                if (failed) return null
                map[key] = value
                skipWs()
                if (i >= s.length) { failed = true; return null }
                when (s[i]) {
                    ',' -> i++
                    '}' -> { i++; depth--; return map }
                    else -> { failed = true; return null }
                }
            }
        }

        fun readArray(): List<Any?>? {
            skipWs()
            if (i >= s.length || s[i] != '[' || depth >= maxDepth) { failed = true; return null }
            depth++
            i++
            val list = ArrayList<Any?>()
            skipWs()
            if (i < s.length && s[i] == ']') { i++; depth--; return list }
            while (true) {
                val value = readValue()
                if (failed) return null
                list.add(value)
                skipWs()
                if (i >= s.length) { failed = true; return null }
                when (s[i]) {
                    ',' -> i++
                    ']' -> { i++; depth--; return list }
                    else -> { failed = true; return null }
                }
            }
        }

        private fun readValue(): Any? {
            skipWs()
            if (i >= s.length) { failed = true; return null }
            return when (s[i]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                '-', in '0'..'9' -> readNumber()
                else -> { failed = true; null }
            }
        }

        private fun readLiteral(token: String, value: Any?): Any? {
            if (!s.startsWith(token, i)) { failed = true; return null }
            i += token.length
            return value
        }

        private fun readString(): String? {
            skipWs()
            if (i >= s.length || s[i] != '"') { failed = true; return null }
            i++
            val out = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when {
                    c == '"' -> return out.toString()
                    c < ' ' -> { failed = true; return null }
                    c == '\\' -> {
                        if (i >= s.length) { failed = true; return null }
                        when (val esc = s[i++]) {
                            '"', '\\', '/' -> out.append(esc)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) { failed = true; return null }
                                val code = s.substring(i, i + 4).toIntOrNull(16)
                                if (code == null) { failed = true; return null }
                                out.append(code.toChar())
                                i += 4
                            }
                            else -> { failed = true; return null }
                        }
                    }
                    else -> out.append(c)
                }
            }
            failed = true
            return null
        }

        private fun readNumber(): Number? {
            val start = i
            if (s[i] == '-') i++
            if (i >= s.length) { failed = true; return null }
            if (s[i] == '0') i++
            else if (s[i] in '1'..'9') { while (i < s.length && s[i] in '0'..'9') i++ }
            else { failed = true; return null }
            var fractional = false
            if (i < s.length && s[i] == '.') {
                fractional = true
                i++
                if (i >= s.length || s[i] !in '0'..'9') { failed = true; return null }
                while (i < s.length && s[i] in '0'..'9') i++
            }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                fractional = true
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                if (i >= s.length || s[i] !in '0'..'9') { failed = true; return null }
                while (i < s.length && s[i] in '0'..'9') i++
            }
            val token = s.substring(start, i)
            val parsed: Number? = if (!fractional) token.toLongOrNull() ?: token.toDoubleOrNull() else token.toDoubleOrNull()
            if (parsed == null) failed = true
            return parsed
        }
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
