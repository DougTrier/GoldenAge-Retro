/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

/**
 * Minimal, pure-Kotlin RFC 8259 JSON parser with strict nesting-depth cap (`MAX_DEPTH = 32`) for untrusted
 * MusicBrainz & Cover Art Archive payloads. Runs identically on JVM host tests and Android devices with zero
 * third-party dependencies and protects against stack-overflow JSON bombs.
 */
internal object HopJson {
    const val MAX_DEPTH = 32

    fun parseObject(raw: String): Map<String, Any?>? = runCatching {
        val p = Parser(raw)
        val v = p.readValue(0)
        p.skipWs()
        if (p.pos != raw.length) null else (v as? Map<*, *>)?.entries?.associate { (k, vl) -> k.toString() to vl }
    }.getOrNull()

    fun obj(v: Any?): Map<String, Any?>? =
        (v as? Map<*, *>)?.entries?.associate { (k, vl) -> k.toString() to vl }

    fun arr(v: Any?): List<Any?> = (v as? List<*>) ?: emptyList()

    fun str(m: Map<String, Any?>?, key: String): String = (m?.get(key) as? String).orEmpty()

    fun bool(m: Map<String, Any?>?, key: String, default: Boolean = false): Boolean =
        (m?.get(key) as? Boolean) ?: default

    fun int(m: Map<String, Any?>?, key: String, default: Int = 0): Int =
        (m?.get(key) as? Number)?.toInt() ?: default

    private class Parser(private val s: String) {
        var pos = 0

        fun skipWs() {
            while (pos < s.length && s[pos] in " \t\r\n") pos++
        }

        fun readValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) error("json-too-deep")
            skipWs()
            if (pos >= s.length) error("eof")
            return when (s[pos]) {
                '{' -> readObject(depth + 1)
                '[' -> readArray(depth + 1)
                '"' -> readString()
                't' -> { expect("true"); true }
                'f' -> { expect("false"); false }
                'n' -> { expect("null"); null }
                '-', in '0'..'9' -> readNumber()
                else -> error("unexpected")
            }
        }

        private fun readObject(depth: Int): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (pos < s.length && s[pos] == '}') { pos++; return map }
            while (true) {
                skipWs()
                if (pos >= s.length || s[pos] != '"') error("key")
                val k = readString()
                skipWs()
                if (pos >= s.length || s[pos] != ':') error("colon")
                pos++
                map[k] = readValue(depth)
                skipWs()
                if (pos >= s.length) error("eof")
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> { pos++; return map }
                    else -> error("obj-end")
                }
            }
        }

        private fun readArray(depth: Int): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWs()
            if (pos < s.length && s[pos] == ']') { pos++; return list }
            while (true) {
                list.add(readValue(depth))
                skipWs()
                if (pos >= s.length) error("eof")
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> { pos++; return list }
                    else -> error("arr-end")
                }
            }
        }

        private fun readString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= s.length) error("escape")
                        when (val e = s[pos++]) {
                            '"', '\\', '/' -> sb.append(e)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) error("hex")
                                val hex = s.substring(pos, pos + 4)
                                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) error("hex")
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> error("esc")
                        }
                    }
                    else -> sb.append(c)
                }
            }
            error("unterminated")
        }

        private fun readNumber(): Number {
            val start = pos
            if (s[pos] == '-') pos++
            while (pos < s.length && s[pos] in "0123456789.eE+-") pos++
            val token = s.substring(start, pos)
            if (!token.contains('.') && !token.contains('e', true)) {
                token.toLongOrNull()?.let { return it }
            }
            val d = token.toDouble()
            if (!d.isFinite()) error("non-finite")
            return d
        }

        private fun expect(lit: String) {
            if (!s.startsWith(lit, pos)) error("lit")
            pos += lit.length
        }
    }
}
