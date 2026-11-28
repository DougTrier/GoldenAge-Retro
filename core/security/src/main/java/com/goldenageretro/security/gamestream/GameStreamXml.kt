/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.gamestream

/** A GameStream host's reply: the root's status code and its flat child fields, each named once. */
class GameStreamReply internal constructor(val status: Int, private val fields: Map<String, String>) {
    /** The text of the child element [name], or null when the host sent none. */
    fun field(name: String): String? = fields[name]

    override fun toString(): String = "GameStreamReply($status, ${fields.size} fields)"
}

/**
 * Reads the small flat replies of a GameStream host's `serverinfo` and `pair` (IMP-30.04, baseline 644):
 * `<root status_code="200"><paired>1</paired>…</root>`. Built here rather than on an XML parser, so there is no
 * entity, document type or external reference to resolve at all: one optional `<?xml?>` declaration, one root with
 * attributes, and child elements holding text only. A document type, comment, CDATA, processing instruction, nested
 * element, repeated field, entity other than the five predefined ones and numeric references, or anything over its
 * bound is refused whole (null). The app list keeps its own reviewed parser (baseline 225).
 */
object GameStreamXml {
    const val MAX_BYTES = 64 * 1024
    private const val MAX_FIELDS = 64
    private const val MAX_NAME = 64
    private val NAME = Regex("[A-Za-z_][A-Za-z0-9_.-]{0,${MAX_NAME - 1}}")
    private val ATTRIBUTE = Regex("""\s+([A-Za-z_][A-Za-z0-9_.-]*)\s*=\s*"([^"<]*)"""")

    fun read(bytes: ByteArray): GameStreamReply? {
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) return null
        val text = strictUtf8(bytes)?.removePrefix("\uFEFF")?.trim() ?: return null
        var at = 0
        if (text.startsWith("<?xml")) {
            val end = text.indexOf("?>")
            if (end < 0) return null
            at = end + 2
        }
        at = skipSpace(text, at)
        if (!text.startsWith("<root", at)) return null
        val rootEnd = text.indexOf('>', at)
        if (rootEnd < 0) return null
        val attributes = attributes(text.substring(at + "<root".length, rootEnd)) ?: return null
        val status = attributes["status_code"]?.toIntOrNull() ?: return null
        if (text[rootEnd - 1] == '/') return if (skipSpace(text, rootEnd + 1) == text.length) GameStreamReply(status, emptyMap()) else null
        at = rootEnd + 1
        val fields = LinkedHashMap<String, String>()
        while (true) {
            at = skipSpace(text, at)
            if (text.startsWith("</root>", at)) {
                return if (skipSpace(text, at + "</root>".length) == text.length) GameStreamReply(status, fields) else null
            }
            if (at >= text.length || text[at] != '<' || fields.size >= MAX_FIELDS) return null
            val nameEnd = text.indexOf('>', at)
            if (nameEnd < 0) return null
            val name = text.substring(at + 1, nameEnd)
            if (!NAME.matches(name)) return null
            val close = text.indexOf("</$name>", nameEnd + 1)
            if (close < 0) return null
            val raw = text.substring(nameEnd + 1, close)
            if ('<' in raw || fields.containsKey(name)) return null
            fields[name] = unescape(raw) ?: return null
            at = close + name.length + 3
        }
    }

    private fun attributes(text: String): Map<String, String>? {
        val out = HashMap<String, String>()
        val body = text.removeSuffix("/")
        var at = 0
        for (match in ATTRIBUTE.findAll(body)) {
            if (match.range.first != at || out.put(match.groupValues[1], unescape(match.groupValues[2]) ?: return null) != null) {
                return null
            }
            at = match.range.last + 1
        }
        return if (body.substring(at).isBlank()) out else null
    }

    /** The five predefined entities and decimal or hex character references; any other `&` refuses the reply. */
    private fun unescape(text: String): String? {
        if ('&' !in text) return text
        val out = StringBuilder(text.length)
        var at = 0
        while (at < text.length) {
            val c = text[at]
            if (c != '&') { out.append(c); at++; continue }
            val end = text.indexOf(';', at)
            if (end < 0 || end - at > 10) return null
            val entity = text.substring(at + 1, end)
            val code = when {
                entity == "amp" -> '&'.code
                entity == "lt" -> '<'.code
                entity == "gt" -> '>'.code
                entity == "quot" -> '"'.code
                entity == "apos" -> '\''.code
                entity.startsWith("#x") -> entity.substring(2).toIntOrNull(16)
                entity.startsWith("#") -> entity.substring(1).toIntOrNull()
                else -> null
            } ?: return null
            if (code !in 0x20..0x10FFFF && code != 0x9 && code != 0xA && code != 0xD) return null
            out.appendCodePoint(code)
            at = end + 1
        }
        return out.toString()
    }

    private fun skipSpace(text: String, from: Int): Int {
        var at = from
        while (at < text.length && text[at].isWhitespace()) at++
        return at
    }

    private fun strictUtf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    } catch (_: java.nio.charset.CharacterCodingException) { null }
}
