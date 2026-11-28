/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

/** Synthetic configuration only; URI parsing never opens a socket or consults Android services. */
class ProviderConnectionTest {
    private val id = UUID.fromString("cf0ce602-a00e-4d78-929e-0116f3c062de")

    @Test fun everyAuthenticationAndNetworkModeRoundTripsWithoutChangingFalseOrUnicode() {
        for (auth in ProviderAuthentication.entries) for (network in ProviderNetworkScope.entries) {
            val value = requireNotNull(connection(name = "遊戲 café", enabled = false, auth = auth, network = network,
                header = if (auth == ProviderAuthentication.HeaderToken) "X-Api-Key" else null))
            val decoded = requireNotNull(ProviderConnectionCodec.decode(value.encode()))
            assertEquals(id, decoded.providerId); assertEquals("遊戲 café", decoded.name); assertFalse(decoded.enabled)
            assertEquals(auth, decoded.authentication); assertEquals(network, decoded.networkScope)
            assertEquals(if (auth == ProviderAuthentication.HeaderToken) "x-api-key" else null, decoded.headerName)
            assertArrayEquals(value.encode(), decoded.encode())
            if (auth == ProviderAuthentication.None) assertNull(decoded.credentialScope())
            else assertArrayEquals(value.credentialScope(), decoded.credentialScope())
        }
    }

    @Test fun originNormalizationIsLexicalAndDoesNotAuthorizeDestinations() {
        for ((text, expected) in listOf("HTTPS://Example.COM:443/" to "https://example.com",
            "https://192.168.1.12:8443" to "https://192.168.1.12:8443",
            "https://[2001:DB8::1]:443" to "https://[2001:db8::1]",
            "https://[::1]:8443/" to "https://[::1]:8443",
            "https://xn--bcher-kva.example" to "https://xn--bcher-kva.example")) {
            assertEquals(expected, requireNotNull(ProviderOrigin.parse(text)).canonical)
        }
        // Local syntax can be retained as intent; runtime endpoint policy must still refuse unsafe addresses.
        assertNotNull(ProviderOrigin.parse("https://127.0.0.1"))
        assertNotNull(ProviderOrigin.parse("https://169.254.169.254"))
        assertNotNull(ProviderOrigin.parse("https://localhost"))
    }

    @Test fun ambiguousOrAuthorityExpandingOriginsAreRejected() {
        for (origin in listOf("http://example.com", "file:///private", "https:example.com", "//example.com",
            "https://u:p@example.com", "https://@example.com", "https://example.com/path", "https://example.com//",
            "https://example.com?", "https://example.com#", "https://example.com?token=x", "https://example.com#x",
            "https://example.com:", "https://example.com:0", "https://example.com:65536", "https://example.com:-1",
            "https://example.com:bad", "https://exa_mple.com", "https://example.com.", "https://example..com",
            "https://-example.com", "https://example-.com", "https://bücher.example", "https://%65xample.com",
            "https://[fe80::1%25eth0]", "https://[bad::address]", "https://example.com\\@other.com",
            "https://127.1", "https://2130706433", "https://0127.0.0.1", "https://256.0.0.1",
            " https://example.com", "https://example.com\n", "https://example.com\u0000", "https://example.com /")) {
            assertNull(origin, ProviderOrigin.parse(origin))
        }
    }

    @Test fun scopeBindsProviderOriginModeHeaderAndNetworkButNotPresentation() {
        val base = requireNotNull(connection())
        val presentation = requireNotNull(connection(name = "Different", enabled = false))
        assertArrayEquals(base.credentialScope(), presentation.credentialScope())
        for (other in listOf(requireNotNull(connection(provider = UUID.randomUUID())),
            requireNotNull(connection(origin = "https://other.example")),
            requireNotNull(connection(auth = ProviderAuthentication.Basic)),
            requireNotNull(connection(network = ProviderNetworkScope.ExplicitPrivateLan)),
            requireNotNull(connection(auth = ProviderAuthentication.HeaderToken, header = "x-key")))) {
            assertFalse(base.credentialScope()!!.contentEquals(other.credentialScope()!!))
        }
        val headerA = requireNotNull(connection(auth = ProviderAuthentication.HeaderToken, header = "x-key-a"))
        val headerB = requireNotNull(connection(auth = ProviderAuthentication.HeaderToken, header = "x-key-b"))
        assertFalse(headerA.credentialScope()!!.contentEquals(headerB.credentialScope()!!))
    }

    @Test fun customHeadersCannotOverrideProtocolOrRoutingHeaders() {
        for (header in listOf("Authorization", "Proxy-Authorization", "Cookie", "Set-Cookie", "Host", "Connection",
            "Content-Length", "Transfer-Encoding", "Upgrade", "Trailer", "TE", "Expect", "Origin", "Referer",
            "User-Agent", "Forwarded", "Proxy-Custom", "Sec-Custom", "Content-Type", "X-Forwarded-Custom",
            "x key", "x_key", "x:key", "x\r\nkey", "1-key", "", "x".repeat(65))) {
            assertNull(header, connection(auth = ProviderAuthentication.HeaderToken, header = header))
        }
        assertNull(connection(auth = ProviderAuthentication.HeaderToken))
        for (auth in listOf(ProviderAuthentication.None, ProviderAuthentication.Basic, ProviderAuthentication.Bearer)) {
            assertNull(connection(auth = auth, header = "x-api-key"))
        }
        assertNotNull(connection(auth = ProviderAuthentication.HeaderToken, header = "X".repeat(64)))
    }

    @Test fun textAndOriginBoundsAreExactAndMalformedUnicodeIsRefused() {
        assertNotNull(connection(name = "a".repeat(256))); assertNull(connection(name = "a".repeat(257)))
        assertNotNull(connection(name = "é".repeat(128))); assertNull(connection(name = "é".repeat(129)))
        for (name in listOf("", "\u0000", "a\nb", "\u007f", "\u0085", "\uD800", "\uDC00")) assertNull(connection(name = name))
        val longestHost = listOf("a".repeat(63), "b".repeat(63), "c".repeat(63), "d".repeat(61)).joinToString(".")
        assertEquals(253, longestHost.length); assertNotNull(ProviderOrigin.parse("https://$longestHost:65535"))
        assertNull(ProviderOrigin.parse("https://$longestHost" + "d"))
        assertNull(ProviderOrigin.parse("https://" + "a".repeat(64) + ".example"))
        assertNull(ProviderOrigin.parse("https://" + "a".repeat(321)))
    }

    @Test fun everyTruncationAndTrailingByteIsRefused() {
        val encoded = requireNotNull(connection(auth = ProviderAuthentication.HeaderToken, header = "x-token")).encode()
        for (length in encoded.indices) assertNull("truncated $length", ProviderConnectionCodec.decode(encoded.copyOf(length)))
        assertNull(ProviderConnectionCodec.decode(encoded + byteArrayOf(0)))
        assertNull(ProviderConnectionCodec.decode(ByteArray(ProviderConnectionCodec.MAX_BYTES + 1)))
    }

    @Test fun unknownVersionEnumsBooleanLengthsAndInvalidUtf8NeverBecomeDefaults() {
        val encoded = requireNotNull(connection()).encode()
        for (offset in listOf(0, 4, 21, 22, 23)) {
            assertNull(ProviderConnectionCodec.decode(encoded.copyOf().also { it[offset] = 99 }))
        }
        assertNull(ProviderConnectionCodec.decode(encoded.copyOf().also { it[24] = -1; it[25] = -1 }))
        assertNull(ProviderConnectionCodec.decode(encoded.copyOf().also { it[26] = 0xc0.toByte(); it[27] = 0xaf.toByte() }))
        assertNull(ProviderConnectionCodec.decode(encoded.copyOf().also { it[it.lastIndex] = 65 }))
    }

    @Test fun noncanonicalStoredOriginOrHeaderIsRefusedWithoutRewriting() {
        val encoded = requireNotNull(connection(auth = ProviderAuthentication.HeaderToken, header = "x-token")).encode()
        val text = encoded.toString(Charsets.ISO_8859_1)
        val originOffset = text.indexOf("https://example.com")
        val headerOffset = text.indexOf("x-token")
        assertTrue(originOffset > 0 && headerOffset > 0)
        assertNull(ProviderConnectionCodec.decode(encoded.copyOf().also { it[originOffset] = 'H'.code.toByte() }))
        assertNull(ProviderConnectionCodec.decode(encoded.copyOf().also { it[headerOffset] = 'X'.code.toByte() }))
    }

    @Test fun callerBuffersAndDiagnosticsDoNotExposeOrMutateConfiguration() {
        val value = requireNotNull(connection(name = "synthetic-private-label"))
        val original = value.encode(); val decoded = requireNotNull(ProviderConnectionCodec.decode(original))
        val expected = decoded.encode(); original.fill(0)
        val scope = requireNotNull(decoded.credentialScope()); val expectedScope = scope.copyOf(); scope.fill(0)
        assertArrayEquals(expected, decoded.encode()); assertArrayEquals(expectedScope, decoded.credentialScope())
        assertEquals("ProviderConnection", value.toString()); assertEquals("ProviderOrigin", value.origin.toString())
    }

    @Test fun exhaustiveSingleByteMutationsEitherRejectOrRetainExactlyCanonicalBytes() {
        val original = requireNotNull(connection(auth = ProviderAuthentication.HeaderToken, header = "x-token")).encode()
        for (offset in original.indices) for (replacement in 0..255) {
            val candidate = original.copyOf().also { it[offset] = replacement.toByte() }
            ProviderConnectionCodec.decode(candidate)?.let { assertArrayEquals(candidate, it.encode()) }
        }
    }

    private fun connection(provider: UUID = id, name: String = "Synthetic provider", enabled: Boolean = true,
        origin: String = "https://example.com", network: ProviderNetworkScope = ProviderNetworkScope.PublicInternet,
        auth: ProviderAuthentication = ProviderAuthentication.Bearer, header: String? = null) =
        ProviderConnection.create(provider, name, enabled, origin, network, auth, header)
}
