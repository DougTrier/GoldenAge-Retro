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

/**
 * Bounded v1 framing only; parsing is not authentication. The cipher must verify the tag
 * and caller-supplied context before releasing plaintext. Unknown records are retained.
 */
internal object SecretEnvelope {
    const val MAX_PLAINTEXT = 65_520
    const val MAX_CIPHERTEXT = 65_536
    const val MAX_ENVELOPE = 65_558
    const val IV_BYTES = 12
    const val TAG_BYTES = 16
    private const val HEADER_BYTES = 22
    private const val MAGIC = 0x47525345 // GRSE

    /** Owns parsed copies, never aliases the untrusted input array. */
    class Parsed(val iv: ByteArray, val ciphertext: ByteArray) {
        override fun toString(): String = "EncryptedRecord"
    }

    /** Returns null before allocating payload buffers for malformed or oversized input. */
    fun decode(bytes: ByteArray): Parsed? {
        if (bytes.size !in (HEADER_BYTES + TAG_BYTES)..MAX_ENVELOPE) return null
        val input = ByteBuffer.wrap(bytes)
        if (input.int != MAGIC || input.get().toInt() != 1 ||
            input.get().toInt() != IV_BYTES) return null
        val size = input.int
        if (size !in TAG_BYTES..MAX_CIPHERTEXT || size != bytes.size - HEADER_BYTES) return null
        val iv = ByteArray(IV_BYTES).also(input::get)
        val ciphertext = ByteArray(size).also(input::get)
        return Parsed(iv, ciphertext)
    }

    /** Copies provider output into canonical framing, refusing an unexpected IV/tag bound. */
    fun encode(iv: ByteArray, ciphertext: ByteArray): ByteArray? {
        if (iv.size != IV_BYTES || ciphertext.size !in TAG_BYTES..MAX_CIPHERTEXT) return null
        return ByteBuffer.allocate(HEADER_BYTES + ciphertext.size).apply {
            putInt(MAGIC)
            put(1)
            put(IV_BYTES.toByte())
            putInt(ciphertext.size)
            put(iv)
            put(ciphertext)
        }.array()
    }
}
