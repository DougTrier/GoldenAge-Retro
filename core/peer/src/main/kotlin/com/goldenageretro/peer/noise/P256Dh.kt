/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.noise

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.KeyAgreement

/**
 * P-256 (secp256r1) Diffie-Hellman from the platform (`EC` / `ECDH`), with public keys as 65-byte uncompressed points.
 * Android 11 has it; X25519 arrived in Android 14 (IMPLEMENTATION-BASELINE-57). Every received point is checked to be on
 * the curve before the platform sees it, a second guard against invalid-curve attacks (CVE-2015-2613, CVE-2015-7940).
 */
object P256Dh : Dh {
    override val name = "P256"
    override val dhLen = 32
    override val publicLen = 65

    private val params: ECParameterSpec by lazy {
        (KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair().public as ECPublicKey).params
    }

    class P256KeyPair internal constructor(public: ByteArray, internal val private: PrivateKey) : DhKeyPair(public)

    /** A key pair around an existing private key (tests replay published vectors with it). */
    fun keyPairOf(private: PrivateKey): DhKeyPair = P256KeyPair(ByteArray(publicLen), private)

    override fun generateKeyPair(): DhKeyPair {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        return P256KeyPair(encode((pair.public as ECPublicKey).w), pair.private)
    }

    override fun agree(own: DhKeyPair, peerPublic: ByteArray): ByteArray {
        own as? P256KeyPair ?: throw NoiseException("not a P-256 key")
        val peer = decode(peerPublic)
        // Whatever the platform refuses is a refusal, never a crash on peer input.
        return try {
            val agreement = KeyAgreement.getInstance("ECDH")
            agreement.init(own.private)
            agreement.doPhase(peer, true)
            agreement.generateSecret()
        } catch (_: java.security.GeneralSecurityException) { throw NoiseException("key agreement refused") }
    }

    /** A received public key, refused unless it is an uncompressed point on the curve other than infinity. */
    fun decode(encoded: ByteArray): java.security.PublicKey {
        if (encoded.size != publicLen || encoded[0] != 0x04.toByte()) throw NoiseException("not an uncompressed P-256 point")
        val x = BigInteger(1, encoded.copyOfRange(1, 33))
        val y = BigInteger(1, encoded.copyOfRange(33, 65))
        if (!onCurve(x, y)) throw NoiseException("point is not on the curve")
        return try { KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), params)) }
            catch (_: java.security.GeneralSecurityException) { throw NoiseException("public key refused") }
    }

    /** y² = x³ − 3x + b (mod p), with 0 ≤ x, y < p. Validation only; no arithmetic on secrets. */
    internal fun onCurve(x: BigInteger, y: BigInteger): Boolean {
        if (x.signum() < 0 || y.signum() < 0 || x >= P || y >= P) return false
        val left = y.multiply(y).mod(P)
        val right = x.pow(3).subtract(x.multiply(BigInteger.valueOf(3))).add(B).mod(P)
        return left == right
    }

    fun encode(point: ECPoint): ByteArray {
        fun fixed(v: BigInteger): ByteArray {
            val raw = v.toByteArray()
            return when {
                raw.size == 32 -> raw
                raw.size == 33 && raw[0] == 0.toByte() -> raw.copyOfRange(1, 33)
                raw.size < 32 -> ByteArray(32 - raw.size) + raw
                else -> throw NoiseException("coordinate too large")
            }
        }
        return byteArrayOf(0x04) + fixed(point.affineX) + fixed(point.affineY)
    }

    private val P = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)
    private val B = BigInteger("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16)
}
