/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.http

import com.goldenageretro.persistence.ProviderOrigin

/**
 * One HTTPS GET target: a canonical [origin] and the path and query sent in the request line (IMPLEMENTATION-BASELINE-492).
 *
 * The authority is parsed by the same strict rules as a stored provider origin, so what is checked is exactly what is
 * connected to: no user information, backslash, percent escape or zone in it (the URL-parser confusions that sent
 * requests to a host other than the one validated). The path and query refuse controls, non-ASCII, backslashes,
 * fragments and broken percent escapes; the few printable characters a URL may not carry raw are percent-encoded, as
 * a browser would. A path and query often carry credentials (ScreenScraper's do), so [toString] shows none of it (INV-49).
 */
class HttpsTarget private constructor(val origin: ProviderOrigin, private val pathAndQuery: String) {
    /** The host as the origin spells it: a lower-case DNS name, dotted IPv4 or a bracketed IPv6 literal. */
    val host: String

    /** The TCP port; 443 when the origin names none. */
    val port: Int

    init {
        val authority = origin.canonical.removePrefix(SCHEME)
        val colon = authority.lastIndexOf(':')
        if (colon > authority.lastIndexOf(']')) {
            host = authority.substring(0, colon)
            port = authority.substring(colon + 1).toInt()
        } else {
            host = authority
            port = DEFAULT_PORT
        }
    }

    /** The host without IPv6 brackets: what is resolved and what the server's certificate must name. */
    internal val bareHost: String get() = host.removePrefix("[").removeSuffix("]")

    /** Whether the host is an address literal, which carries no server name indication. */
    internal val literalAddress: Boolean get() = host.startsWith("[") || host.all { it in '0'..'9' || it == '.' }

    /** The Host header: the origin's own authority, default port omitted. */
    internal val authority: String get() = origin.canonical.removePrefix(SCHEME)

    /** The request-target of the request line; never logged. */
    internal val requestTarget: String get() = pathAndQuery

    override fun toString(): String = "HttpsTarget"

    /** Strict parsing; anything that could mean two different places is refused. */
    companion object {
        /** The longest URL accepted, far above any provider's; a longer one is refused, never cut. */
        const val MAX_CHARS = 8 * 1024
        private const val DEFAULT_PORT = 443
        private const val SCHEME = "https://"
        private const val ENCODED = "\"<>^`{|} "
        private const val HEX = "0123456789ABCDEF"

        /** [url] as a target, or null when it is not an unambiguous HTTPS URL. */
        fun parse(url: String): HttpsTarget? {
            if (url.length !in 1..MAX_CHARS || !url.startsWith(SCHEME, ignoreCase = true)) return null
            val rest = url.substring(SCHEME.length)
            val end = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
            val origin = ProviderOrigin.parse(SCHEME + rest.substring(0, end)) ?: return null
            val tail = requestTarget(rest.substring(end)) ?: return null
            return HttpsTarget(origin, tail).takeUnless { !it.literalAddress && numericName(it.host) }
        }

        /**
         * Whether [host]'s last label is a number (`0x7f.0.0.1`, `example.123`). Such a name is no DNS name: browsers and
         * the C resolver read it as IPv4 in hex or octal shorthand, so the name checked and the address used could differ.
         * The PC's `java.net.URI` already refuses these inside [ProviderOrigin]; Android's URI is a different
         * implementation, so this check does not lean on it.
         */
        internal fun numericName(host: String): Boolean {
            val last = host.substringAfterLast('.')
            return last.isNotEmpty() && (last.all { it in '0'..'9' } ||
                (last.length > 2 && last.startsWith("0x", ignoreCase = true) && last.drop(2).all { it.isHex() }))
        }

        private fun requestTarget(tail: String): String? {
            val out = StringBuilder(tail.length + 1)
            if (!tail.startsWith("/")) out.append('/')
            for ((index, c) in tail.withIndex()) {
                when {
                    c in ENCODED -> out.append('%').append(HEX[c.code shr 4]).append(HEX[c.code and 15])
                    // A fragment is never sent, a backslash is read as a slash by some parsers, and CR/LF would end the line.
                    c.code !in 0x21..0x7e || c == '\\' || c == '#' -> return null
                    c == '%' && !escapeAt(tail, index) -> return null
                    else -> out.append(c)
                }
            }
            return out.toString()
        }

        private fun escapeAt(text: String, index: Int): Boolean =
            index + 2 < text.length && text[index + 1].isHex() && text[index + 2].isHex()

        private fun Char.isHex(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
    }
}
