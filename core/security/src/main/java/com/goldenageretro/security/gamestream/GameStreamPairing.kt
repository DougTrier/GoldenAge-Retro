/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.gamestream

import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** This device's pairing identity: its certificate (PEM bytes, as the host expects them), that certificate's signature, and its key. */
interface GameStreamClientIdentity {
    val certificatePem: ByteArray
    val certificateSignature: ByteArray

    /** SHA-256 signature of [data] with the identity's private key; the key never leaves Android's keystore. */
    fun sign(data: ByteArray): ByteArray
}

/** The host's certificate as phase 1 sent it. */
interface GameStreamHostCertificate {
    /** DER bytes: what is pinned after pairing, and the only certificate the app list accepts. */
    val encoded: ByteArray

    /** The certificate's own signature bytes, which the protocol hashes. */
    val signature: ByteArray

    /** Whether [signature] over [data] verifies with this certificate's public key (SHA-256). */
    fun verifies(data: ByteArray, signature: ByteArray): Boolean
}

/** One host's pairing calls. Each returns the reply body, or null when the request failed or was refused. */
interface GameStreamPairingHost {
    /** `pair` over plain HTTP with [query] (`phrase=…&…`), for phases 1 to 4. */
    fun pair(query: String): ByteArray?

    /** `pair?phrase=pairchallenge` over HTTPS, accepting only [pinned] and presenting this device's certificate. */
    fun pairChallenge(pinned: ByteArray): ByteArray?

    /** `unpair`, so a failed attempt leaves nothing on the host for this device. */
    fun unpair()

    /** The host's certificate from phase 1's hex `plaincert`, or null when it does not parse. */
    fun certificate(pem: ByteArray): GameStreamHostCertificate?
}

/** How a pairing attempt ended. Only [Paired] carries anything to keep. */
sealed interface GameStreamPairingResult {
    /** All five steps verified; [hostCertificate] is the DER to pin. */
    class Paired internal constructor(val hostCertificate: ByteArray) : GameStreamPairingResult {
        override fun toString(): String = "Paired"
    }

    /** The hashes did not match: the PIN typed on the host was not this one, or someone is between the two. */
    data object WrongPin : GameStreamPairingResult

    /** The host is pairing with another device right now. */
    data object AlreadyPairing : GameStreamPairingResult

    /** The host's signature over its secret did not verify with the certificate it sent. */
    data object BadSignature : GameStreamPairingResult

    /** A step was not answered, was refused by the host, or answered with something that does not parse. */
    data class Failed(val step: Int) : GameStreamPairingResult

    /**
     * Paired, but the caller keeping the pairing could not confirm it was kept (its list was written and could not be
     * read back; Codex release re-audit 16, finding 16-05). Never returned by [GameStreamPairing] itself.
     */
    data object Unconfirmed : GameStreamPairingResult
}

/**
 * GameStream pairing as Sunshine implements it (IMP-30.04; docs/plans/SUNSHINE-PAIRING-DESIGN.md, baseline 644). The
 * person types [pin] on the host; this side never sees it typed anywhere and never stores it.
 *
 * 1. `getservercert`: a random salt and this device's certificate; the AES key is the first 16 bytes of
 *    SHA-256(salt ‖ PIN). The host returns its certificate.
 * 2. `clientchallenge`: a random challenge, AES-encrypted. The host's reply decrypts to its hash and its own challenge.
 * 3. `serverchallengeresp`: SHA-256(host challenge ‖ this certificate's signature ‖ a random secret), encrypted. The
 *    host returns its secret and its signature over it.
 * 4. Checked before anything is sent further: the host's signature with the certificate it sent, then SHA-256(this
 *    challenge ‖ the host certificate's signature ‖ the host's secret) against the host's hash from step 2. A
 *    mismatch is a wrong PIN or someone in between (CVE-2024-45407's attack), and nothing is kept.
 * 5. `clientpairingsecret`: this secret and its signature; then `pairchallenge` over HTTPS to the certificate from step 1.
 *
 * AES runs one 16-byte block at a time with no chaining, as the protocol fixes it, only on random challenges and hashes.
 * Only hosts reporting version 7 or later (SHA-256) are paired; the caller checks `serverinfo` first. Any failure after
 * step 1 unpairs, so the host keeps nothing either, unless [pair]'s caller says this device is already paired with that
 * host (`unpairOnFailure` false): then no failure sends unpair, so an earlier pairing the caller keeps is never asked
 * away (Codex release re-audit 16, finding 16-02). Blocking; call it off the main thread.
 */
class GameStreamPairing(private val random: SecureRandom = SecureRandom()) {
    fun pair(host: GameStreamPairingHost, identity: GameStreamClientIdentity, pin: String,
        unpairOnFailure: Boolean = true): GameStreamPairingResult {
        require(PIN.matches(pin)) { "A pairing PIN is four digits" }
        fun unpair() { if (unpairOnFailure) host.unpair() }
        fun failed(step: Int): GameStreamPairingResult = GameStreamPairingResult.Failed(step).also { unpair() }
        val salt = bytes(16)
        val pinBytes = pin.toByteArray(Charsets.UTF_8)
        val key = sha256(salt + pinBytes).copyOf(16)
        pinBytes.fill(0)
        var secret: ByteArray? = null
        try {
            val first = host.pair("phrase=getservercert&salt=${hex(salt)}&clientcert=${hex(identity.certificatePem)}")
                ?.let(GameStreamXml::read) ?: return GameStreamPairingResult.Failed(1)
            if (first.status != OK || first.field("paired") != "1") return GameStreamPairingResult.Failed(1)
            val plain = first.field("plaincert")
            if (plain.isNullOrEmpty()) { unpair(); return GameStreamPairingResult.AlreadyPairing }
            val certificate = unhex(plain)?.let(host::certificate) ?: return failed(1)

            val challenge = bytes(16)
            val second = step(host, "clientchallenge=${hex(aes(key, challenge, Cipher.ENCRYPT_MODE))}")
                ?: return failed(2)
            val answer = second.field("challengeresponse")?.let(::unhex)?.takeIf { it.size >= 48 && it.size % 16 == 0 }
                ?.let { aes(key, it, Cipher.DECRYPT_MODE) } ?: return failed(2)
            val hostHash = answer.copyOfRange(0, 32)
            val hostChallenge = answer.copyOfRange(32, 48)

            val clientSecret = bytes(16).also { secret = it }
            val response = sha256(hostChallenge + identity.certificateSignature + clientSecret)
            val third = step(host, "serverchallengeresp=${hex(aes(key, response, Cipher.ENCRYPT_MODE))}")
                ?: return failed(3)
            val pairing = third.field("pairingsecret")?.let(::unhex)?.takeIf { it.size > 16 } ?: return failed(3)
            val hostSecret = pairing.copyOfRange(0, 16)
            if (!certificate.verifies(hostSecret, pairing.copyOfRange(16, pairing.size))) {
                unpair(); return GameStreamPairingResult.BadSignature
            }
            if (!MessageDigest.isEqual(sha256(challenge + certificate.signature + hostSecret), hostHash)) {
                unpair(); return GameStreamPairingResult.WrongPin
            }

            step(host, "clientpairingsecret=${hex(clientSecret + identity.sign(clientSecret))}") ?: return failed(4)
            val fifth = host.pairChallenge(certificate.encoded)?.let(GameStreamXml::read)
            if (fifth == null || fifth.status != OK || fifth.field("paired") != "1") return failed(5)
            return GameStreamPairingResult.Paired(certificate.encoded.copyOf())
        } finally {
            key.fill(0)
            secret?.fill(0)
        }
    }

    /** One phase's reply, or null unless the host answered 200 and paired. */
    private fun step(host: GameStreamPairingHost, query: String): GameStreamReply? =
        host.pair(query)?.let(GameStreamXml::read)?.takeIf { it.status == OK && it.field("paired") == "1" }

    private fun bytes(count: Int) = ByteArray(count).also(random::nextBytes)

    companion object {
        private const val OK = 200
        private val PIN = Regex("[0-9]{4}")
        private const val DIGITS = "0123456789ABCDEF"

        /** A new four-digit PIN for the person to type on the host. */
        /** ASCII digits in every device language: the PIN's bytes are hashed into the pairing key (INV-594). */
        fun newPin(random: SecureRandom = SecureRandom()): String =
            String.format(java.util.Locale.ROOT, "%04d", random.nextInt(10_000))

        internal fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

        /**
         * One AES block at a time with no chaining or padding: the mode GameStream fixes, applied only to random
         * challenges and hashes whose length is a multiple of 16.
         */
        internal fun aes(key: ByteArray, data: ByteArray, mode: Int): ByteArray {
            require(data.size % 16 == 0)
            return try {
                @Suppress("GetInstance") // The protocol fixes single-block AES; inputs are random, never repeated text.
                Cipher.getInstance("AES/ECB/NoPadding").run { init(mode, SecretKeySpec(key, "AES")); doFinal(data) }
            } catch (failure: GeneralSecurityException) {
                throw IllegalStateException("AES is unavailable", failure)
            }
        }

        internal fun hex(data: ByteArray): String {
            val out = StringBuilder(data.size * 2)
            for (b in data) out.append(DIGITS[(b.toInt() shr 4) and 15]).append(DIGITS[b.toInt() and 15])
            return out.toString()
        }

        internal fun unhex(text: String): ByteArray? {
            if (text.length % 2 != 0 || text.length > GameStreamXml.MAX_BYTES) return null
            val out = ByteArray(text.length / 2)
            for (i in out.indices) {
                val high = nibble(text[2 * i])
                val low = nibble(text[2 * i + 1])
                if (high < 0 || low < 0) return null
                out[i] = ((high shl 4) or low).toByte()
            }
            return out
        }

        /** ASCII hex only; `Character.digit` would also take other scripts' digits. */
        private fun nibble(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }
    }
}
