/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.http

import com.goldenageretro.persistence.ProviderAuthentication
import com.goldenageretro.persistence.ProviderConnection
import com.goldenageretro.persistence.ProviderOrigin
import java.util.Base64

/**
 * A provider credential bound to exactly one [origin] (INV-49, INV-113; IMPLEMENTATION-BASELINE-492). The client puts
 * it on a request only when the request's origin equals [origin] in scheme, host and port; a media host, a redirect
 * target, another port or a look-alike name never receives it. The curl (CVE-2022-27776) and follow-redirects
 * (CVE-2024-28849) leaks came from a same-host test that forgot the port or the scheme, or a strip list that forgot one
 * more header; here the comparison is the whole canonical origin and the credential is the only header the client ever
 * adds, and redirects are never followed. The header bytes are owned here, cleared by
 * [close], and never rendered: [toString] names the type only.
 */
class ScopedCredential private constructor(val origin: ProviderOrigin, private val line: ByteArray) : AutoCloseable {
    /** A fresh copy of the header line (CRLF-terminated) for [target], or null for any other origin. The caller clears it. */
    internal fun headerFor(target: HttpsTarget): ByteArray? =
        if (target.origin.canonical == origin.canonical) line.copyOf() else null

    /** Overwrites the held header so the secret does not outlive its use. */
    override fun close() = line.fill(0)

    override fun toString(): String = "ScopedCredential"

    /** Construction from a stored connection and its secret. */
    companion object {
        /** The longest secret accepted for one header. */
        const val MAX_SECRET_BYTES = 4_096
        private val crlf = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte())

        /**
         * The credential [connection] describes, carrying [secret] (copied; the caller still owns and clears its own
         * array). Null when the connection is disabled or unauthenticated, or the secret cannot be carried safely: a
         * bearer or header token must be visible ASCII, and a basic secret `user:password` with no control characters.
         */
        fun of(connection: ProviderConnection, secret: ByteArray): ScopedCredential? {
            if (!connection.enabled || secret.isEmpty() || secret.size > MAX_SECRET_BYTES) return null
            val token = secret.all { it.toInt() in 0x21..0x7e }
            return when (connection.authentication) {
                ProviderAuthentication.None -> null
                ProviderAuthentication.Bearer -> if (token) build(connection.origin, "Authorization: Bearer ", secret) else null
                ProviderAuthentication.HeaderToken -> connection.headerName?.takeIf { token }
                    ?.let { build(connection.origin, "$it: ", secret) }
                ProviderAuthentication.Basic -> if (basic(secret)) {
                    val encoded = Base64.getEncoder().encode(secret)
                    try { build(connection.origin, "Authorization: Basic ", encoded) } finally { encoded.fill(0) }
                } else null
            }
        }

        private fun basic(secret: ByteArray): Boolean =
            secret.indexOf(':'.code.toByte()) > 0 && secret.none { (it.toInt() and 0xff) < 0x20 || it.toInt() == 0x7f }

        private fun build(origin: ProviderOrigin, prefix: String, value: ByteArray): ScopedCredential {
            val head = prefix.toByteArray(Charsets.US_ASCII)
            val line = ByteArray(head.size + value.size + crlf.size)
            head.copyInto(line)
            value.copyInto(line, head.size)
            crlf.copyInto(line, head.size + value.size)
            return ScopedCredential(origin, line)
        }
    }
}
