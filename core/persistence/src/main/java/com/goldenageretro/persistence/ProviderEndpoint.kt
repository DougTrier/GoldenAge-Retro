/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** A value a lookup template may ask for. No secret is among them, so no template can put a credential in a URL. */
enum class EndpointPlaceholder(val token: String) {
    Platform("platform"), Title("title"), FileName("fileName"), Size("size"), Crc32("crc32"), Md5("md5"), Sha1("sha1"),
    Region("region"), Language("language"), Page("page"),
}

/** An image role a provider definition may declare; any other role is refused. */
enum class EndpointImageRole(val wire: String) {
    Box("box"), Box3d("box3d"), Physical("physical"), Screenshot("screenshot"), Fanart("fanart"), Logo("logo"),
}

/** Why a definition was refused. */
enum class EndpointRefusal {
    NotAnObject, UnknownField, MissingField, WrongType, UnsupportedVersion, BadOrigin, OriginMismatch, BadTemplate,
    UnknownPlaceholder, CredentialInQuery, OutOfRange, BadRole,
}

/** The outcome of validating one definition. */
sealed interface EndpointValidation {
    /** Every rule holds. */
    class Valid(val definition: ProviderEndpointDefinition) : EndpointValidation

    /** The first broken rule. [field] names a fixed schema field, never submitted text; null for an unknown field. */
    data class Invalid(val refusal: EndpointRefusal, val field: String? = null) : EndpointValidation
}

/**
 * A provider's lookup endpoint as versioned declarative data (SCRAPERS.md custom provider contract; IMP-17.02,
 * IMPLEMENTATION-BASELINE-492). Data only: no code, expression, regex or arbitrary header. This validates; it sends
 * nothing and makes no DNS, TLS or redirect decision — the bounded client does those at request time.
 *
 * - The lookup origin must equal the stored connection's origin; media may come only from that origin or a short list
 *   of declared HTTPS origins. Credentials still attach only to the connection's own origin (the client's rule).
 * - Templates take values only from the fixed [EndpointPlaceholder] set. Every value is percent-encoded so that only
 *   letters, digits, `-`, `_` and `~` stay literal: `@`, `/`, `\`, `%`, `.`, `?`, `#`, `:`, CR and LF can never change
 *   the scheme, host, port, path depth or query of the URL built ([lookupUrl]).
 * - Template literals are restricted to the unreserved characters, so `..`, `%2F`, `@evil` and CRLF cannot be written
 *   into a template either; credential-shaped query names are refused (no URL authentication, baseline 08).
 * - Pages, timeouts, response and media sizes and image roles have hard ceilings; an unknown field or version is
 *   refused rather than ignored, so a newer definition is never half-understood.
 */
class ProviderEndpointDefinition private constructor(
    val origin: ProviderOrigin,
    val mediaOrigins: List<ProviderOrigin>,
    private val path: List<List<Part>>,
    private val query: List<Pair<String, List<Part>>>,
    val maxPages: Int,
    val timeoutSeconds: Int,
    val maxResponseBytes: Int,
    val maxMediaBytes: Int,
    val imageRoles: Set<EndpointImageRole>,
) {
    private sealed interface Part {
        data class Text(val text: String) : Part
        data class Value(val placeholder: EndpointPlaceholder) : Part
    }

    /** The placeholders the lookup needs; [lookupUrl] refuses a request missing any of them. */
    val placeholders: Set<EndpointPlaceholder>
        get() = (path.flatten() + query.flatMap { it.second }).filterIsInstance<Part.Value>().map { it.placeholder }.toSet()

    /**
     * The lookup URL for [values], or null when one is missing, empty, longer than [MAX_VALUE_CHARS], not well-formed
     * Unicode, or a page outside 1..[maxPages]. The result always begins with exactly [origin] followed by `/`.
     */
    fun lookupUrl(values: Map<EndpointPlaceholder, String>): String? {
        val out = StringBuilder(origin.canonical)
        for (segment in path) {
            out.append('/')
            for (part in segment) out.append(expand(part, values) ?: return null)
        }
        query.forEachIndexed { index, (name, parts) ->
            out.append(if (index == 0) '?' else '&').append(name).append('=')
            for (part in parts) out.append(expand(part, values) ?: return null)
        }
        return out.toString()
    }

    /** Whether [url] is HTTPS on this definition's own origin or one of its declared media origins. */
    fun allowsMedia(url: String): Boolean {
        if (url.length > MAX_URL_CHARS || !url.startsWith("https://", ignoreCase = true)) return false
        val rest = url.substring("https://".length)
        val end = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
        val candidate = ProviderOrigin.parse("https://" + rest.substring(0, end))?.canonical ?: return false
        return candidate == origin.canonical || mediaOrigins.any { it.canonical == candidate }
    }

    override fun toString(): String = "ProviderEndpointDefinition"

    private fun expand(part: Part, values: Map<EndpointPlaceholder, String>): String? = when (part) {
        is Part.Text -> part.text
        is Part.Value -> values[part.placeholder]?.takeIf { it.isNotEmpty() && it.length <= MAX_VALUE_CHARS }
            ?.takeIf { part.placeholder != EndpointPlaceholder.Page || it.toIntOrNull() in 1..maxPages }
            ?.let(::encode)
    }

    /** Validation and its hard ceilings. */
    companion object {
        /** The only definition version this build understands. */
        const val VERSION = 1
        const val MAX_PAGES = 10
        const val MAX_TIMEOUT_SECONDS = 30
        const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        const val MAX_MEDIA_BYTES = 40 * 1024 * 1024
        const val MAX_MEDIA_ORIGINS = 8
        const val MAX_QUERY = 32
        const val MAX_TEMPLATE_CHARS = 256
        const val MAX_VALUE_CHARS = 1_024
        private const val MAX_URL_CHARS = 8 * 1024
        private const val MAX_TEXT_CHARS = 512
        private val fields = setOf("version", "origin", "mediaOrigins", "lookup", "maxPages", "timeoutSeconds",
            "maxResponseBytes", "maxMediaBytes", "imageRoles")
        private val lookupFields = setOf("path", "query")
        private val queryName = Regex("[A-Za-z0-9._-]{1,64}")
        private val credentialNames = setOf("key", "apikey", "api_key", "api-key", "token", "access_token", "auth",
            "authorization", "password", "passwd", "pass", "pwd", "secret", "client_secret", "signature", "sig",
            "devpassword", "sspassword", "session", "sid")

        private class Refuse(val refusal: EndpointRefusal, val field: String?) : RuntimeException(null, null, false, false)

        /**
         * [data] — a parsed tree of maps with string keys, lists, strings and whole numbers — as a definition for
         * [connection], or the first rule it breaks. Nothing from [data] is retained when it is refused.
         */
        fun validate(connection: ProviderConnection, data: Any?): EndpointValidation = try {
            EndpointValidation.Valid(read(connection, data))
        } catch (refused: Refuse) {
            EndpointValidation.Invalid(refused.refusal, refused.field)
        }

        private fun read(connection: ProviderConnection, data: Any?): ProviderEndpointDefinition {
            val root = objectOf(data, null, fields)
            // An unknown version is refused, never read as the nearest one this build knows.
            if (number(root, "version", Int.MIN_VALUE, Int.MAX_VALUE) != VERSION) {
                throw Refuse(EndpointRefusal.UnsupportedVersion, "version")
            }
            val origin = ProviderOrigin.parse(text(root, "origin")) ?: throw Refuse(EndpointRefusal.BadOrigin, "origin")
            if (origin.canonical != connection.origin.canonical) throw Refuse(EndpointRefusal.OriginMismatch, "origin")
            val lookup = objectOf(root["lookup"] ?: throw Refuse(EndpointRefusal.MissingField, "lookup"), "lookup", lookupFields)
            return ProviderEndpointDefinition(origin, mediaOrigins(root["mediaOrigins"]),
                path(text(lookup, "path", "lookup.path")), query(lookup["query"]),
                number(root, "maxPages", 1, MAX_PAGES), number(root, "timeoutSeconds", 1, MAX_TIMEOUT_SECONDS),
                number(root, "maxResponseBytes", 1, MAX_RESPONSE_BYTES), number(root, "maxMediaBytes", 1, MAX_MEDIA_BYTES),
                roles(root["imageRoles"] ?: throw Refuse(EndpointRefusal.MissingField, "imageRoles")))
        }

        private fun objectOf(value: Any?, field: String?, known: Set<String>): Map<String, Any?> {
            if (value !is Map<*, *>) throw Refuse(if (field == null) EndpointRefusal.NotAnObject else EndpointRefusal.WrongType, field)
            if (value.keys.any { it !is String }) throw Refuse(EndpointRefusal.WrongType, field)
            if (value.keys.any { it !in known }) throw Refuse(EndpointRefusal.UnknownField, null)
            return value.entries.associate { (key, item) -> key as String to item }
        }

        private fun text(source: Map<String, Any?>, key: String, field: String = key): String = when (val value = source[key]) {
            null -> throw Refuse(EndpointRefusal.MissingField, field)
            is String -> if (value.length <= MAX_TEXT_CHARS) value else throw Refuse(EndpointRefusal.OutOfRange, field)
            else -> throw Refuse(EndpointRefusal.WrongType, field)
        }

        private fun number(source: Map<String, Any?>, key: String, min: Int, max: Int): Int {
            val value = when (val raw = source[key]) {
                null -> throw Refuse(EndpointRefusal.MissingField, key)
                is Int -> raw.toLong()
                is Long -> raw
                else -> throw Refuse(EndpointRefusal.WrongType, key)
            }
            if (value !in min.toLong()..max.toLong()) throw Refuse(EndpointRefusal.OutOfRange, key)
            return value.toInt()
        }

        private fun list(value: Any?, field: String, max: Int): List<Any?> {
            if (value !is List<*>) throw Refuse(EndpointRefusal.WrongType, field)
            if (value.size > max) throw Refuse(EndpointRefusal.OutOfRange, field)
            return value
        }

        private fun mediaOrigins(value: Any?): List<ProviderOrigin> {
            if (value == null) return emptyList()
            val origins = list(value, "mediaOrigins", MAX_MEDIA_ORIGINS).map {
                (it as? String)?.let(ProviderOrigin::parse) ?: throw Refuse(EndpointRefusal.BadOrigin, "mediaOrigins")
            }
            if (origins.map { it.canonical }.toSet().size != origins.size) throw Refuse(EndpointRefusal.BadOrigin, "mediaOrigins")
            return origins
        }

        private fun roles(value: Any?): Set<EndpointImageRole> {
            val names = list(value, "imageRoles", EndpointImageRole.entries.size)
            val roles = names.map { name ->
                EndpointImageRole.entries.firstOrNull { it.wire == name } ?: throw Refuse(EndpointRefusal.BadRole, "imageRoles")
            }
            if (roles.toSet().size != roles.size) throw Refuse(EndpointRefusal.BadRole, "imageRoles")
            return roles.toSet()
        }

        private fun path(template: String): List<List<Part>> {
            if (template.isEmpty() || template.length > MAX_TEMPLATE_CHARS || !template.startsWith("/")) {
                throw Refuse(EndpointRefusal.BadTemplate, "lookup.path")
            }
            val segments = template.substring(1).split('/')
            return segments.mapIndexed { index, segment ->
                val parts = parts(segment, "lookup.path")
                // Empty only as a trailing slash; "." or ".." would climb or collapse the path.
                if ((segment.isEmpty() && index != segments.lastIndex) || segment == "." || segment == "..") {
                    throw Refuse(EndpointRefusal.BadTemplate, "lookup.path")
                }
                parts
            }
        }

        private fun query(value: Any?): List<Pair<String, List<Part>>> {
            if (value == null) return emptyList()
            if (value !is Map<*, *>) throw Refuse(EndpointRefusal.WrongType, "lookup.query")
            if (value.size > MAX_QUERY) throw Refuse(EndpointRefusal.OutOfRange, "lookup.query")
            return value.entries.map { (name, template) ->
                if (name !is String || !queryName.matches(name)) throw Refuse(EndpointRefusal.BadTemplate, "lookup.query")
                if (name.lowercase() in credentialNames) throw Refuse(EndpointRefusal.CredentialInQuery, "lookup.query")
                if (template !is String) throw Refuse(EndpointRefusal.WrongType, "lookup.query")
                if (template.length > MAX_TEMPLATE_CHARS) throw Refuse(EndpointRefusal.BadTemplate, "lookup.query")
                name to parts(template, "lookup.query")
            }
        }

        /** Literal runs of unreserved characters and whole `{placeholder}` tokens; nothing else. */
        private fun parts(template: String, field: String): List<Part> {
            val parts = mutableListOf<Part>()
            var index = 0
            while (index < template.length) {
                if (template[index] == '{') {
                    val close = template.indexOf('}', index)
                    if (close < 0) throw Refuse(EndpointRefusal.BadTemplate, field)
                    val token = template.substring(index + 1, close)
                    if (token.any { it !in 'A'..'Z' && it !in 'a'..'z' && it !in '0'..'9' }) throw Refuse(EndpointRefusal.BadTemplate, field)
                    val placeholder = EndpointPlaceholder.entries.firstOrNull { it.token == token }
                        ?: throw Refuse(EndpointRefusal.UnknownPlaceholder, field)
                    parts += Part.Value(placeholder)
                    index = close + 1
                } else {
                    val end = (index until template.length).firstOrNull { template[it] == '{' } ?: template.length
                    val literal = template.substring(index, end)
                    if (literal.any { !unreserved(it) && it != '.' }) throw Refuse(EndpointRefusal.BadTemplate, field)
                    parts += Part.Text(literal)
                    index = end
                }
            }
            return parts
        }

        private fun unreserved(c: Char): Boolean = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_' || c == '~'

        /** UTF-8 percent-encoding of everything but letters, digits, `-`, `_` and `~`; null for malformed Unicode. */
        private fun encode(value: String): String? {
            val bytes = try {
                Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(value))
            } catch (_: CharacterCodingException) {
                return null
            }
            val out = StringBuilder(bytes.remaining() * 3)
            while (bytes.hasRemaining()) {
                val b = bytes.get().toInt() and 0xff
                if (b < 0x80 && unreserved(b.toChar())) out.append(b.toChar())
                else out.append('%').append(HEX[b shr 4]).append(HEX[b and 15])
            }
            return out.toString()
        }
        private const val HEX = "0123456789ABCDEF"
    }
}
