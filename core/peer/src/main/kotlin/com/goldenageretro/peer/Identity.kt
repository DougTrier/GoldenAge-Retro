/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.noise.NoiseException
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.noise.SymmetricState
import java.math.BigInteger
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec

/**
 * A device's long-term identity: an ECDSA P-256 key whose private half never leaves where it lives (Android Keystore on a
 * device, INV-221). Implementations sign with SHA256withECDSA and return a DER signature.
 */
interface IdentityKey {
    /** The public key as X.509 SubjectPublicKeyInfo. */
    val publicKey: ByteArray
    fun sign(data: ByteArray): ByteArray
}

/** Another device's identity as proven by a handshake: its public key and fingerprint. Names are never identity. */
class PeerIdentity internal constructor(val publicKey: ByteArray) {
    /** SHA-256 of the SubjectPublicKeyInfo (BBS-CONNECTION-CONTRACT §1). */
    val fingerprint: ByteArray = SymmetricState.sha256(publicKey)

    companion object {
        /** The fingerprint of any public key: public information, used to remember a peer. */
        fun fingerprintOf(publicKey: ByteArray): ByteArray = SymmetricState.sha256(publicKey)
    }

    fun sameAs(fingerprint: ByteArray): Boolean = java.security.MessageDigest.isEqual(this.fingerprint, fingerprint)
}


/**
 * Signature checks that do not trust the platform alone. The DER is parsed strictly and r and s must lie in 1..n−1 before
 * the platform verifies — the check Java 15–18 missed (CVE-2022-21449, "psychic signatures"). Public keys must be P-256
 * points on the curve (invalid-curve attacks).
 */
object Signatures {
    const val MAX_SIGNATURE = 72
    const val MAX_PUBLIC_KEY = 128
    private val P = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)
    private val A = BigInteger("ffffffff00000001000000000000000000000000fffffffffffffffffffffffc", 16)
    private val B = BigInteger("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16)
    private val GX = BigInteger("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296", 16)
    private val GY = BigInteger("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5", 16)
    private val N = BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16)

    fun publicKey(spki: ByteArray): PublicKey {
        if (spki.isEmpty() || spki.size > MAX_PUBLIC_KEY) throw NoiseException("public key size")
        val key = try { KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki)) }
            catch (_: java.security.GeneralSecurityException) { throw NoiseException("not an EC public key") }
        val ec = key as? ECPublicKey ?: throw NoiseException("not an EC public key")
        val params = ec.params ?: throw NoiseException("not P-256")
        val field = params.curve.field as? java.security.spec.ECFieldFp ?: throw NoiseException("not P-256")
        if (field.p != P || params.curve.a != A || params.curve.b != B ||
            params.generator.affineX != GX || params.generator.affineY != GY ||
            params.order != N || params.cofactor != 1
        ) throw NoiseException("not P-256")
        if (!P256Dh.onCurve(ec.w.affineX, ec.w.affineY)) throw NoiseException("point is not on the curve")
        return key
    }

    fun verify(spki: ByteArray, data: ByteArray, der: ByteArray): Boolean = verifyWith(spki, data, der, ::platformVerify)

    /**
     * [platform] is the platform's verification; tests pass one that accepts everything to prove our own checks refuse
     * r = s = 0 and malformed DER even on a platform with the CVE-2022-21449 bug.
     */
    fun verifyWith(spki: ByteArray, data: ByteArray, der: ByteArray, platform: (PublicKey, ByteArray, ByteArray) -> Boolean): Boolean {
        val (r, s) = parseDer(der) ?: return false
        if (r.signum() <= 0 || s.signum() <= 0 || r >= N || s >= N) return false
        val key = try { publicKey(spki) } catch (_: NoiseException) { return false }
        return platform(key, data, der)
    }

    private fun platformVerify(key: PublicKey, data: ByteArray, der: ByteArray): Boolean = try {
        Signature.getInstance("SHA256withECDSA").run { initVerify(key); update(data); verify(der) }
    } catch (_: java.security.GeneralSecurityException) { false }

    /** SEQUENCE { INTEGER r, INTEGER s } in minimal DER, nothing after it; null when it is anything else. */
    internal fun parseDer(der: ByteArray): Pair<BigInteger, BigInteger>? {
        if (der.size < 8 || der.size > MAX_SIGNATURE) return null
        if (der[0] != 0x30.toByte()) return null
        val total = der[1].toInt() and 0xff
        if (total >= 0x80 || total != der.size - 2) return null
        var at = 2
        fun integer(): BigInteger? {
            if (at + 2 > der.size || der[at] != 0x02.toByte()) return null
            val len = der[at + 1].toInt() and 0xff
            if (len == 0 || len > 33 || at + 2 + len > der.size) return null
            val bytes = der.copyOfRange(at + 2, at + 2 + len)
            // Minimal: no negative numbers and no needless leading zero.
            if (bytes[0] < 0) return null
            if (len > 1 && bytes[0] == 0.toByte() && bytes[1] >= 0) return null
            at += 2 + len
            return BigInteger(1, bytes)
        }
        val r = integer() ?: return null
        val s = integer() ?: return null
        return if (at == der.size) r to s else null
    }
}
