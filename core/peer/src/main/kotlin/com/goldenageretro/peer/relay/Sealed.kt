/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.relay

import com.goldenageretro.peer.noise.CipherState
import com.goldenageretro.peer.noise.DhKeyPair
import com.goldenageretro.peer.noise.NoiseException
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.noise.SymmetricState
import java.security.GeneralSecurityException
import javax.crypto.Cipher

/**
 * A message only the holder of one P-256 key can read, for everything that crosses a relay before approval
 * (IMPLEMENTATION-BASELINE-65; INV-227, INV-251).
 *
 * `version ‖ ephemeral public key (65) ‖ AES-256-GCM(padded plaintext)`, the key from HKDF over the ECDH secret, both
 * public keys and a context label. A **fresh ephemeral key for every message** makes every AES key single-use, so the
 * all-zero nonce can never repeat under one key (the GCM nonce-reuse failure). Authenticated encryption only — NIP-04's
 * unauthenticated AES-CBC let relays and users forge and read direct messages (Kimura et al., EuroS&P 2025). Plaintext is
 * padded to one of a few fixed sizes, so a relay learns nothing from lengths (NIP-44's padding lesson).
 */
object Sealed {
    private const val VERSION: Byte = 1
    private const val HEADER = 1 + 65
    /** The only sizes a sealed body ever has, before the 16-byte tag. */
    val SIZES = intArrayOf(512, 1_024, 2_048, 4_096, 8_192, 16_384)
    val MAX_PLAINTEXT = SIZES.last() - 2

    fun seal(recipientPublic: ByteArray, plaintext: ByteArray, context: String): ByteArray {
        require(plaintext.size <= MAX_PLAINTEXT) { "message too large to seal" }
        val ephemeral = P256Dh.generateKeyPair()
        val shared = P256Dh.agree(ephemeral, recipientPublic)
        val key = derive(shared, ephemeral.public, recipientPublic, context)
        val header = byteArrayOf(VERSION) + ephemeral.public
        return try { header + CipherState.aesGcm(Cipher.ENCRYPT_MODE, key, 0, header, pad(plaintext)) } finally { shared.fill(0); key.fill(0) }
    }

    /** The plaintext, or null for anything not sealed to [recipient] under [context] — never an exception on input. */
    fun open(recipient: DhKeyPair, sealed: ByteArray, context: String): ByteArray? {
        if (sealed.size < HEADER + CipherState.TAG_LEN || sealed[0] != VERSION) return null
        val ephemeralPublic = sealed.copyOfRange(1, HEADER)
        val shared = try { P256Dh.agree(recipient, ephemeralPublic) } catch (_: NoiseException) { return null }
        val key = derive(shared, ephemeralPublic, recipient.public, context)
        val padded = try {
            CipherState.aesGcm(Cipher.DECRYPT_MODE, key, 0, sealed.copyOfRange(0, HEADER), sealed.copyOfRange(HEADER, sealed.size))
        } catch (_: GeneralSecurityException) { null } finally { shared.fill(0); key.fill(0) }
        return padded?.let(::unpad)
    }

    private fun derive(shared: ByteArray, ephemeralPublic: ByteArray, recipientPublic: ByteArray, context: String): ByteArray {
        val salt = SymmetricState.sha256("goldenage-sealed-v1|$context".toByteArray(Charsets.UTF_8))
        val (key, other) = SymmetricState.hkdf(salt, shared + ephemeralPublic + recipientPublic)
        other.fill(0)
        return key
    }

    /** `u16 length ‖ plaintext ‖ zeros` up to the smallest size that fits. */
    fun pad(plaintext: ByteArray): ByteArray {
        val size = SIZES.first { it >= plaintext.size + 2 }
        return ByteArray(size).also {
            it[0] = (plaintext.size ushr 8).toByte(); it[1] = plaintext.size.toByte()
            plaintext.copyInto(it, 2)
        }
    }

    /** Strict: the length must fit and every padding byte must be zero. */
    fun unpad(padded: ByteArray): ByteArray? {
        if (padded.size !in SIZES) return null
        val length = ((padded[0].toInt() and 0xff) shl 8) or (padded[1].toInt() and 0xff)
        if (length > padded.size - 2) return null
        for (i in 2 + length until padded.size) if (padded[i] != 0.toByte()) return null
        return padded.copyOfRange(2, 2 + length)
    }
}
