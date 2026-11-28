/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * Owned decrypted scope/secret buffers. The consumer first validates its scope schema,
 * then requests a copy for that exact scope. This does not confer network/session authority.
 * Close clears owned buffers best-effort; callers must also clear copies they receive.
 */
internal class SecretPayload private constructor(
    private val scope: ByteArray,
    private val secret: ByteArray,
) : AutoCloseable {
    private var closed = false

    /** Returns a fresh plaintext encoding for immediate encryption; caller must clear it. */
    @Synchronized fun encode(): ByteArray? {
        if (closed) return null
        return ByteBuffer.allocate(HEADER_BYTES + scope.size + secret.size).apply {
            put(VERSION)
            putInt(scope.size)
            put(scope)
            putInt(secret.size)
            put(secret)
        }.array()
    }

    /** Authenticated scope comparison for reconciliation; never releases a secret copy. */
    @Synchronized fun matchesScope(expectedScope: ByteArray): Boolean =
        !closed && MessageDigest.isEqual(scope, expectedScope)

    /** Refuses mismatched or closed scope before creating any secret copy. */
    @Synchronized fun copySecretForScope(expectedScope: ByteArray): ByteArray? {
        if (closed || !MessageDigest.isEqual(scope, expectedScope)) return null
        return secret.copyOf()
    }

    @Synchronized override fun close() {
        closed = true
        scope.fill(0)
        secret.fill(0)
    }

    override fun toString(): String = "SecretPayload"

    companion object {
        const val MAX_SCOPE = 8_192
        const val MAX_SECRET = 57_319
        private const val HEADER_BYTES = 9
        private const val VERSION: Byte = 1

        /** Validates before copying caller-owned input; subsequent caller edits cannot alter it. */
        fun create(scope: ByteArray, secret: ByteArray): SecretPayload? {
            if (scope.size !in 1..MAX_SCOPE || secret.size > MAX_SECRET) return null
            return SecretPayload(scope.copyOf(), secret.copyOf())
        }

        /** Parses authenticated plaintext only; malformed/oversized/trailing input is refused. */
        fun decode(bytes: ByteArray): SecretPayload? {
            if (bytes.size !in (HEADER_BYTES + 1)..SecretEnvelope.MAX_PLAINTEXT) return null
            val input = ByteBuffer.wrap(bytes)
            if (input.get() != VERSION) return null
            val scopeLength = input.int
            if (scopeLength !in 1..MAX_SCOPE || scopeLength > input.remaining() - 4) return null
            val secretLengthOffset = input.position() + scopeLength
            val secretLength = input.getInt(secretLengthOffset)
            if (secretLength !in 0..MAX_SECRET || secretLength != bytes.size - secretLengthOffset - 4) return null
            val scope = ByteArray(scopeLength).also(input::get)
            input.int // Validated above, before allocating either buffer.
            val secret = ByteArray(secretLength).also(input::get)
            return SecretPayload(scope, secret)
        }
    }
}
