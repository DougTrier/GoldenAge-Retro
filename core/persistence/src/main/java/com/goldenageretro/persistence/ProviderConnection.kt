/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.net.URI
import java.net.URISyntaxException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.UUID

/** Retained routing intent; actual destinations still need request-time authorization. */
enum class ProviderNetworkScope(val wire: Int) { PublicInternet(1), ExplicitPrivateLan(2) }
/** Nonsecret authentication scheme; credential material is owned by the vault. */
enum class ProviderAuthentication(val wire: Int) { None(0), Bearer(1), Basic(2), HeaderToken(3) }

/**
 * Nonsecret connection intent, not a request capability or a complete provider definition.
 * Actual use still needs current credentials, endpoint/DNS/TLS policy and enabled-state checks.
 * Immutable strings/IDs are owned here; encodings are fresh copies. Diagnostics are redacted.
 */
class ProviderConnection private constructor(
    val providerId: UUID,
    val name: String,
    val enabled: Boolean,
    val origin: ProviderOrigin,
    val networkScope: ProviderNetworkScope,
    val authentication: ProviderAuthentication,
    val headerName: String?,
) {
    /** Internal canonical storage representation; never use as a raw export or network request. */
    fun encode(): ByteArray = ProviderConnectionCodec.encode(this)

    /** Exact scope for protected payload comparison; None has no credential binding. */
    fun credentialScope(): ByteArray? = if (authentication == ProviderAuthentication.None) null
        else ProviderConnectionCodec.scope(this)

    override fun toString(): String = "ProviderConnection"

    /** Validated construction and wire-size bounds; input is never retained on rejection. */
    companion object {
        const val MAX_NAME_BYTES = 256
        private val headerPattern = Regex("[a-zA-Z][a-zA-Z0-9-]{0,63}")
        private val reservedHeaders = setOf("authorization", "proxy-authorization", "cookie", "set-cookie", "host",
            "connection", "content-length", "transfer-encoding", "upgrade", "trailer", "te", "expect", "origin",
            "referer", "user-agent", "forwarded")
        private val reservedPrefixes = listOf("proxy-", "sec-", "content-", "x-forwarded-")

        /** Invalid input returns null without retaining it; normalization applies only to origin/header. */
        fun create(providerId: UUID, name: String, enabled: Boolean, origin: String,
            networkScope: ProviderNetworkScope, authentication: ProviderAuthentication, headerName: String? = null): ProviderConnection? {
            if (name.isEmpty() || name.length > MAX_NAME_BYTES || name.any { Character.isISOControl(it) }) return null
            val nameBytes = ProviderText.encode(name) ?: return null
            if (nameBytes.size > MAX_NAME_BYTES) return null
            val parsedOrigin = ProviderOrigin.parse(origin) ?: return null
            val header = headerName?.lowercase(Locale.ROOT)
            if (authentication == ProviderAuthentication.HeaderToken) {
                if (header == null || !headerPattern.matches(header) || header in reservedHeaders ||
                    reservedPrefixes.any(header::startsWith)) return null
            } else if (header != null) return null
            return ProviderConnection(providerId, name, enabled, parsedOrigin, networkScope, authentication, header)
        }
    }
}

/** Syntactic HTTPS origin only. No DNS lookup, destination authorization or Android dependency. */
class ProviderOrigin private constructor(val canonical: String) {
    override fun toString(): String = "ProviderOrigin"

    /** Canonical syntactic origin parsing without DNS, transport or trust decisions. */
    companion object {
        const val MAX_CHARS = 320
        private val labelPattern = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")

        /** Rejects invalid authority syntax; returned origins still require request-time policy. */
        fun parse(text: String): ProviderOrigin? {
            if (text.length !in 1..MAX_CHARS || text.any { it.code !in 33..126 || it == '%' || it == '\\' }) return null
            val uri = try { URI(text).parseServerAuthority() } catch (_: URISyntaxException) { return null }
            if (!uri.scheme.equals("https", ignoreCase = true) || uri.isOpaque || uri.rawUserInfo != null ||
                uri.rawQuery != null || uri.rawFragment != null || uri.rawPath !in setOf("", "/")) return null
            val host = uri.host?.lowercase(Locale.ROOT) ?: return null
            if (!validHost(host)) return null
            val authority = uri.rawAuthority ?: return null
            val suffix = authority.substring(uri.host.length)
            if (suffix.isNotEmpty() && (!suffix.startsWith(":") || suffix.length == 1 ||
                suffix.drop(1).any { it !in '0'..'9' })) return null
            if (uri.port != -1 && uri.port !in 1..65535) return null
            val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
            return ProviderOrigin("https://$host$port")
        }

        private fun validHost(host: String): Boolean {
            if (host.startsWith("[")) return host.endsWith("]") // URI validates literal IPv6; zone IDs were refused above.
            if (host.length !in 1..253 || host.endsWith('.')) return false
            val labels = host.split('.')
            if (host.all { it in '0'..'9' || it == '.' }) {
                return labels.size == 4 && labels.all {
                    it.length in 1..3 && (it.length == 1 || it[0] != '0') && (it.toIntOrNull() ?: -1) in 0..255
                }
            }
            return labels.all(labelPattern::matches)
        }
    }
}

/** Canonical byte grammar shared by storage and encrypted scope binding; no secret bytes accepted. */
internal object ProviderConnectionCodec {
    const val MAX_BYTES = 1_024
    private const val VERSION: Byte = 1
    private val configurationMagic = byteArrayOf(71, 82, 80, 67)
    private val scopeMagic = byteArrayOf(71, 80, 67, 83)

    fun encode(value: ProviderConnection): ByteArray = encode(value, includePresentation = true)
    fun scope(value: ProviderConnection): ByteArray = encode(value, includePresentation = false)

    private fun encode(value: ProviderConnection, includePresentation: Boolean): ByteArray {
        val output = ByteBuffer.allocate(MAX_BYTES)
        output.put(if (includePresentation) configurationMagic else scopeMagic).put(VERSION)
        output.putLong(value.providerId.mostSignificantBits).putLong(value.providerId.leastSignificantBits)
        if (includePresentation) output.put(if (value.enabled) 1.toByte() else 0.toByte())
        output.put(value.networkScope.wire.toByte()).put(value.authentication.wire.toByte())
        if (includePresentation) output.putText(value.name)
        output.putText(value.origin.canonical)
        val header = value.headerName?.toByteArray(Charsets.US_ASCII) ?: byteArrayOf()
        output.put(header.size.toByte()).put(header)
        return output.array().copyOf(output.position())
    }

    /** Bounded strict decoding; unsupported or noncanonical bytes are retained by the caller, never repaired here. */
    fun decode(bytes: ByteArray): ProviderConnection? {
        if (bytes.size !in 29..MAX_BYTES) return null
        val input = ByteBuffer.wrap(bytes)
        if (!ByteArray(configurationMagic.size).also(input::get).contentEquals(configurationMagic) || input.get() != VERSION) return null
        val id = UUID(input.long, input.long)
        val enabled = when (input.get().toInt()) { 0 -> false; 1 -> true; else -> return null }
        val networkWire = input.get().toInt(); val authWire = input.get().toInt()
        val network = ProviderNetworkScope.entries.singleOrNull { it.wire == networkWire } ?: return null
        val auth = ProviderAuthentication.entries.singleOrNull { it.wire == authWire } ?: return null
        val name = input.readText(ProviderConnection.MAX_NAME_BYTES) ?: return null
        val origin = input.readText(ProviderOrigin.MAX_CHARS) ?: return null
        if (!input.hasRemaining()) return null
        val headerLength = input.get().toInt() and 255
        if (headerLength > 64 || headerLength != input.remaining()) return null
        val header = ByteArray(headerLength).also(input::get).let(ProviderText::decode) ?: return null
        val value = ProviderConnection.create(id, name, enabled, origin, network, auth, header.ifEmpty { null }) ?: return null
        return value.takeIf { it.encode().contentEquals(bytes) }
    }

    private fun ByteBuffer.putText(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        putShort(bytes.size.toShort()); put(bytes)
    }

    private fun ByteBuffer.readText(maxBytes: Int): String? {
        if (remaining() < 2) return null
        val length = short.toInt() and 65535
        if (length !in 1..maxBytes || length > remaining()) return null
        return ProviderText.decode(ByteArray(length).also(::get))
    }
}

/** Reject malformed Unicode rather than silently changing the user's retained text or scope. */
private object ProviderText {
    fun encode(text: String): ByteArray? = try {
        val encoded = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(text))
        ByteArray(encoded.remaining()).also(encoded::get)
    } catch (_: CharacterCodingException) { null }

    fun decode(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) { null }
}
