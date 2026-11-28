/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.meet

import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.WebSocket

/** Bounded URL projection; metadata numbers never become authorization or numeric objects. */
internal class PublicRelayDirectory(bytes: ByteArray, private val full: Boolean) {
    private val text = WebSocket.strictUtf8(bytes.also { require(it.size in 1..1024*1024) })
    private var at = 0
    private var values = 0
    private var rows = 0
    private val urls = ArrayList<String>()
    private val maxDepth = if (full) 8 else 5

    fun read(): List<String> {
        value(0, ROOT); space()
        require(at == text.length && rows > 0) { "directory end or empty list" }
        return urls
    }
    private fun value(depth: Int, role: Int) {
        require(depth <= maxDepth && ++values <= 100_000) { "directory depth or values" }
        space(); require(at < text.length)
        val char = text[at]
        require(when (role) { ROOT, ROW -> char == '{'; RELAYS -> char == '['; URL -> char == '"'; else -> true })
        when (char) {
            '{' -> objectValue(depth, role)
            '[' -> arrayValue(depth, role)
            '"' -> string(if (role == URL) 2048 else 16384).also { if (role == URL) urls.add(it) }
            't' -> literal("true")
            'f' -> literal("false")
            'n' -> literal("null")
            '-', in '0'..'9' -> number()
            else -> error("directory value")
        }
    }
    private fun objectValue(depth: Int, role: Int) {
        at++; space()
        val keys = HashSet<String>()
        if (take('}')) { require(role != ROOT && role != ROW); return }
        while (true) {
            space(); val key = string(256)
            require(keys.add(key) && keys.size <= 128) { "directory duplicate or excessive keys" }
            space(); require(take(':'))
            val next = when { role == ROOT && key == "relays" -> RELAYS; role == ROW && key == "url" -> URL; else -> NONE }
            value(depth + 1, next); space()
            if (take('}')) break
            require(take(','))
        }
        require(role != ROOT || "relays" in keys)
        require(role != ROW || "url" in keys)
    }
    private fun arrayValue(depth: Int, role: Int) {
        at++; space()
        if (take(']')) return
        while (true) {
            if (role == RELAYS) require(++rows <= (if (full) 2048 else 256)) { "directory rows" }
            value(depth + 1, if (role == RELAYS) ROW else NONE); space()
            if (take(']')) return
            require(take(','))
        }
    }
    private fun string(limit: Int): String {
        require(at < text.length && text[at] == '"')
        val start = at++
        while (at < text.length) {
            require(at - start <= limit*6 + 2) { "directory string token" }
            val char = text[at++]
            if (char == '"') {
                val decoded = Json.parse(text.substring(start, at), 1) as String
                require(decoded.length <= limit) { "directory string" }
                return decoded
            }
            if (char == '\\') { require(at < text.length); at++ }
        }
        error("directory string end")
    }
    private fun number() {
        val start = at
        take('-'); require(at < text.length)
        if (take('0')) require(at == text.length || text[at] !in '0'..'9')
        else digits(start)
        if (take('.')) digits(start)
        if (at < text.length && text[at] in "eE") {
            at++; if (at < text.length && text[at] in "+-") at++
            digits(start)
        }
        require(at - start <= 1024) { "directory number" }
    }
    private fun digits(start: Int) {
        val first = at
        while (at < text.length && text[at] in '0'..'9') {
            at++; require(at - start <= 1024) { "directory number" }
        }
        require(at > first)
    }
    private fun literal(word: String) { require(text.startsWith(word, at)); at += word.length }
    private fun space() { while (at < text.length && text[at] in " \t\r\n") at++ }
    private fun take(char: Char): Boolean = (at < text.length && text[at] == char).also { if (it) at++ }
    companion object {
        private const val NONE=0
        private const val ROOT=1
        private const val RELAYS=2
        private const val ROW=3
        private const val URL=4
    }
}
