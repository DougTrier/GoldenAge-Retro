/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.relay

/** A JSON text broke a rule; the whole message is ignored. */
class JsonException(message: String) : Exception(message)

/**
 * A strict, bounded JSON reader and writer for relay messages (IMPLEMENTATION-BASELINE-61; INV-218, INV-225).
 *
 * Values are `null`, [Boolean], [Long] (integers only — relay messages carry no fractions), [String], [List] and [Map].
 * Refused: depth over [MAX_DEPTH], more than [MAX_ITEMS] values, fractions and exponents, integers outside [Long],
 * leading zeros, duplicate object keys, unescaped control characters, and `\u` escapes that leave a surrogate unpaired
 * (which would let two different strings hash to the same Nostr event id).
 */
object Json {
    const val MAX_DEPTH = 16
    const val MAX_ITEMS = 10_000

    /** Parses [text]; [maxDepth] may only tighten the default (a protocol can demand shallower messages). */
    fun parse(text: String, maxDepth: Int = MAX_DEPTH): Any? {
        require(maxDepth in 1..MAX_DEPTH)
        val p = Parser(text, maxDepth)
        val value = p.value(0)
        p.skipSpace()
        if (p.i != text.length) throw JsonException("trailing characters")
        return value
    }

    /** Wire JSON: control characters other than NIP-01's named escapes are written as `\u00XX`. */
    fun write(value: Any?): String = StringBuilder().also { write(value, it, hashing = false) }.toString()

    /** NIP-01's serialization for hashing an event: identical, except those other control characters go in verbatim. */
    fun writeForHash(value: Any?): String = StringBuilder().also { write(value, it, hashing = true) }.toString()

    private fun write(value: Any?, out: StringBuilder, hashing: Boolean) {
        when (value) {
            null -> out.append("null")
            is Boolean -> out.append(value)
            is Int, is Long -> out.append(value)
            is String -> string(value, out, hashing)
            is List<*> -> { out.append('['); value.forEachIndexed { k, v -> if (k > 0) out.append(','); write(v, out, hashing) }; out.append(']') }
            is Map<*, *> -> {
                out.append('{')
                value.entries.forEachIndexed { k, e ->
                    if (k > 0) out.append(',')
                    string(e.key as String, out, hashing); out.append(':'); write(e.value, out, hashing)
                }
                out.append('}')
            }
            else -> throw IllegalArgumentException("cannot write ${value::class.simpleName}")
        }
    }

    /** NIP-01's escaping: \n \" \\ \r \t \b \f; other control characters per [write] or [writeForHash]. */
    private fun string(s: String, out: StringBuilder, hashing: Boolean) {
        out.append('"')
        var k = 0
        while (k < s.length) {
            val c = s[k]
            when {
                c == '\n' -> out.append("\\n")
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c == '\b' -> out.append("\\b")
                c == '\u000c' -> out.append("\\f")
                c < ' ' -> if (hashing) out.append(c) else out.append("\\u%04x".format(c.code))
                c.isHighSurrogate() -> {
                    require(k + 1 < s.length && s[k + 1].isLowSurrogate()) { "unpaired surrogate" }
                    out.append(c).append(s[k + 1]); k++
                }
                c.isLowSurrogate() -> throw IllegalArgumentException("unpaired surrogate")
                else -> out.append(c)
            }
            k++
        }
        out.append('"')
    }

    private class Parser(val s: String, val maxDepth: Int) {
        var i = 0
        var items = 0

        fun skipSpace() { while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++ }

        fun value(depth: Int): Any? {
            if (depth > maxDepth) throw JsonException("nested too deeply")
            if (++items > MAX_ITEMS) throw JsonException("too many values")
            skipSpace()
            if (i >= s.length) throw JsonException("unexpected end")
            return when (s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> number()
            }
        }

        private fun literal(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) throw JsonException("unexpected character")
            i += word.length
            return v
        }

        private fun number(): Long {
            val start = i
            if (i < s.length && s[i] == '-') i++
            val digits = i
            while (i < s.length && s[i] in '0'..'9') i++
            if (i == digits) throw JsonException("unexpected character")
            if (s[digits] == '0' && i - digits > 1) throw JsonException("leading zero")
            // A fraction or exponent is refused as a syntax error by the caller: the digits stop at '.', 'e' or 'E'.
            return s.substring(start, i).toLongOrNull() ?: throw JsonException("integer out of range")
        }

        private fun str(): String {
            i++ // opening quote
            val out = StringBuilder()
            while (true) {
                if (i >= s.length) throw JsonException("unterminated string")
                val c = s[i++]
                when {
                    c == '"' -> break
                    c < ' ' -> throw JsonException("control character in a string")
                    c == '\\' -> {
                        if (i >= s.length) throw JsonException("unterminated escape")
                        when (val e = s[i++]) {
                            '"' -> out.append('"'); '\\' -> out.append('\\'); '/' -> out.append('/')
                            'b' -> out.append('\b'); 'f' -> out.append('\u000c'); 'n' -> out.append('\n')
                            'r' -> out.append('\r'); 't' -> out.append('\t')
                            'u' -> out.append(hex4())
                            else -> throw JsonException("bad escape \\$e")
                        }
                    }
                    else -> out.append(c)
                }
            }
            // Every surrogate must be half of a pair, whether it came escaped or not.
            for (k in out.indices) {
                val c = out[k]
                if (c.isHighSurrogate() && (k + 1 >= out.length || !out[k + 1].isLowSurrogate())) throw JsonException("unpaired surrogate")
                if (c.isLowSurrogate() && (k == 0 || !out[k - 1].isHighSurrogate())) throw JsonException("unpaired surrogate")
            }
            return out.toString()
        }

        private fun hex4(): Char {
            if (i + 4 > s.length) throw JsonException("short \\u escape")
            val v = s.substring(i, i + 4).toIntOrNull(16) ?: throw JsonException("bad \\u escape")
            if (s.substring(i, i + 4).any { it == '+' || it == '-' }) throw JsonException("bad \\u escape")
            i += 4
            return v.toChar()
        }

        private fun arr(depth: Int): List<Any?> {
            i++
            val list = ArrayList<Any?>()
            skipSpace()
            if (i < s.length && s[i] == ']') { i++; return list }
            while (true) {
                list += value(depth + 1)
                skipSpace()
                if (i >= s.length) throw JsonException("unterminated array")
                when (s[i++]) { ',' -> continue; ']' -> return list; else -> throw JsonException("expected , or ]") }
            }
        }

        private fun obj(depth: Int): Map<String, Any?> {
            i++
            val map = LinkedHashMap<String, Any?>()
            skipSpace()
            if (i < s.length && s[i] == '}') { i++; return map }
            while (true) {
                skipSpace()
                if (i >= s.length || s[i] != '"') throw JsonException("expected a key")
                val key = str()
                skipSpace()
                if (i >= s.length || s[i++] != ':') throw JsonException("expected :")
                if (map.containsKey(key)) throw JsonException("duplicate key")
                map[key] = value(depth + 1)
                skipSpace()
                if (i >= s.length) throw JsonException("unterminated object")
                when (s[i++]) { ',' -> continue; '}' -> return map; else -> throw JsonException("expected , or }") }
            }
        }
    }
}
