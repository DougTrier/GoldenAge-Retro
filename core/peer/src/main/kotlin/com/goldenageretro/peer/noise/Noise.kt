/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.noise

import java.security.MessageDigest
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The Noise Protocol Framework, revision 34 (https://noiseprotocol.org/noise.html), for the NN pattern with AES-GCM and
 * SHA-256. Every primitive comes from the platform's crypto (INV-214); this file only composes them as the specification
 * says. Proven byte for byte against the official vectors (NoiseVectorTest).
 */

/** A Diffie-Hellman function (Noise §4.1). Key agreement itself is the platform's. */
interface Dh {
    val name: String
    val dhLen: Int
    /** The public key's size on the wire. */
    val publicLen: Int
    fun generateKeyPair(): DhKeyPair
    /** Key agreement with a peer's public key; rejects a key that is not a valid point (INV-214, invalid-curve attacks). */
    fun agree(own: DhKeyPair, peerPublic: ByteArray): ByteArray
}

/** A key pair held by a [Dh]; [public] is its wire encoding. The private part never leaves the implementation. */
abstract class DhKeyPair(val public: ByteArray)

/** Thrown for anything that must end a handshake or session: a bad tag, a malformed or oversized message, misuse. */
class NoiseException(message: String) : Exception(message)

/** Thrown when a key has sent or received [CipherState.NONCE_LIMIT] messages: the session must be renegotiated (INV-216). */
class NonceLimitException : Exception("nonce limit reached; renegotiate")

/** AES-256-GCM with Noise's nonce encoding: 32 zero bits then the 64-bit counter, big-endian (Noise §12.4). */
class CipherState internal constructor(private var key: ByteArray?) {
    /** The next nonce. Never reused and never wrapped: at [NONCE_LIMIT] every use throws (INV-216). */
    internal var nonce: Long = 0L

    val hasKey: Boolean get() = key != null

    fun encryptWithAd(ad: ByteArray, plaintext: ByteArray): ByteArray {
        val k = key ?: return plaintext
        val out = aesGcm(Cipher.ENCRYPT_MODE, k, nextNonce(), ad, plaintext)
        return out
    }

    fun decryptWithAd(ad: ByteArray, ciphertext: ByteArray): ByteArray {
        val k = key ?: return ciphertext
        if (ciphertext.size < TAG_LEN) throw NoiseException("ciphertext shorter than its tag")
        // The nonce advances only on success, so a forged packet cannot desynchronize the counter (Noise §5.1).
        val n = peekNonce()
        val plain = try { aesGcm(Cipher.DECRYPT_MODE, k, n, ad, ciphertext) }
            catch (_: AEADBadTagException) { throw NoiseException("authentication failed") }
        nonce++
        return plain
    }

    /**
     * Transport over packets that may arrive lost or out of order: the sender's own counter is the nonce and travels with
     * the packet (as WireGuard does); the receiver's replay window refuses any counter seen before (Session).
     */
    internal fun encryptAt(n: Long, ad: ByteArray, plaintext: ByteArray): ByteArray {
        val k = key ?: throw NoiseException("no key")
        if (n < 0 || n >= NONCE_LIMIT) throw NonceLimitException()
        return aesGcm(Cipher.ENCRYPT_MODE, k, n, ad, plaintext)
    }

    internal fun decryptAt(n: Long, ad: ByteArray, ciphertext: ByteArray): ByteArray {
        val k = key ?: throw NoiseException("no key")
        if (n < 0 || n >= NONCE_LIMIT) throw NoiseException("counter out of range")
        if (ciphertext.size < TAG_LEN) throw NoiseException("ciphertext shorter than its tag")
        return try { aesGcm(Cipher.DECRYPT_MODE, k, n, ad, ciphertext) }
            catch (_: AEADBadTagException) { throw NoiseException("authentication failed") }
    }

    /** Overwrites the key; any later use is an error. */
    fun destroy() { key?.fill(0); key = null }

    private fun peekNonce(): Long {
        if (nonce >= NONCE_LIMIT || nonce < 0) throw NonceLimitException()
        return nonce
    }

    private fun nextNonce(): Long = peekNonce().also { nonce++ }

    companion object {
        const val TAG_LEN = 16
        /** Far below 2^64: a session renegotiates long before any counter could wrap (CVE-2021-4239). */
        const val NONCE_LIMIT: Long = 1L shl 32

        internal fun aesGcm(mode: Int, key: ByteArray, n: Long, ad: ByteArray, data: ByteArray): ByteArray {
            val iv = ByteArray(12)
            for (i in 0 until 8) iv[4 + i] = (n ushr (56 - 8 * i)).toByte()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_LEN * 8, iv))
            cipher.updateAAD(ad)
            return cipher.doFinal(data)
        }
    }
}

/** Noise §5.2 with SHA-256 and HKDF over HMAC-SHA256. */
class SymmetricState(protocolName: String) {
    private var ck: ByteArray
    var h: ByteArray
        private set
    internal var cipher = CipherState(null)
        private set

    init {
        val name = protocolName.toByteArray(Charsets.US_ASCII)
        h = if (name.size <= HASH_LEN) name.copyOf(HASH_LEN) else sha256(name)
        ck = h.copyOf()
    }

    fun mixKey(ikm: ByteArray) {
        val (newCk, tempK) = hkdf(ck, ikm)
        ck = newCk
        cipher.destroy()
        cipher = CipherState(tempK)
    }

    fun mixHash(data: ByteArray) { h = sha256(h + data) }

    fun encryptAndHash(plaintext: ByteArray): ByteArray = cipher.encryptWithAd(h, plaintext).also { mixHash(it) }

    fun decryptAndHash(ciphertext: ByteArray): ByteArray = cipher.decryptWithAd(h, ciphertext).also { mixHash(ciphertext) }

    /** The two transport keys (Noise §5.2 Split): the first for initiator to responder. Wipes the chaining key. */
    fun split(): Pair<CipherState, CipherState> {
        val (k1, k2) = hkdf(ck, ByteArray(0))
        ck.fill(0)
        cipher.destroy()
        return CipherState(k1) to CipherState(k2)
    }

    companion object {
        const val HASH_LEN = 32
        fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)
        private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

        /** HKDF with two outputs, as Noise §4.3 defines it. */
        fun hkdf(chainingKey: ByteArray, ikm: ByteArray): Pair<ByteArray, ByteArray> {
            val temp = hmac(chainingKey, ikm)
            val out1 = hmac(temp, byteArrayOf(1))
            val out2 = hmac(temp, out1 + byteArrayOf(2))
            temp.fill(0)
            return out1 to out2
        }
    }
}
