/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.relay

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * BIP-340 Schnorr signatures on secp256k1, written from the specification and checked against its official test vectors
 * (IMPLEMENTATION-BASELINE-62). This is **the single named exception to INV-214**: Android has no secp256k1, and public
 * Nostr relays accept only events signed this way. It is used only with **throwaway keys** so a relay takes a post — never
 * to protect an identity or content, which the Keystore identity and the Noise session do.
 *
 * The arithmetic uses [BigInteger] and is **not constant-time**; that is acceptable only because a throwaway key protects
 * nothing (a timing leak would reveal a key that signs a relay post once). Nonces follow the specification exactly —
 * derived from the key, the message and fresh auxiliary randomness — so a nonce is never reused (the classic Schnorr
 * key-recovery failure), and every signature is verified before it is returned, as the specification recommends.
 */
object Bip340 {
    private val P = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F", 16)
    private val N = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141", 16)
    private val G = Point(
        BigInteger("79BE667EF9DCBBAC55A06295CE870B07029BFCDB2DCE28D959F2815B16F81798", 16),
        BigInteger("483ADA7726A3C4655DA4FBFC0E1108A8FD17B448A68554199C47D08FFB10D4B8", 16),
    )
    private val SEVEN = BigInteger.valueOf(7)
    private val random = SecureRandom()

    /** An affine point; null stands for the point at infinity. */
    private class Point(val x: BigInteger, val y: BigInteger)

    /**
     * k1·a + k2·b in one pass (Shamir's trick): one doubling per bit instead of two separate multiplications, which
     * matters on the Odin, where each BigInteger operation is a native call.
     */
    private fun multiplyTwo(a: Point, k1: BigInteger, b: Point, k2: BigInteger): Point? {
        val aj = Jacobian(a.x, a.y, BigInteger.ONE)
        val bj = Jacobian(b.x, b.y, BigInteger.ONE)
        val sum = addJ(aj, bj)
        var r: Jacobian? = null
        for (i in maxOf(k1.bitLength(), k2.bitLength()) - 1 downTo 0) {
            r = double(r)
            val one = k1.testBit(i)
            val two = k2.testBit(i)
            r = when {
                one && two -> addJ(r, sum)
                one -> addJ(r, aj)
                two -> addJ(r, bj)
                else -> r
            }
        }
        return toAffine(r)
    }

    /**
     * Jacobian coordinates (x = X/Z², y = Y/Z³): no inversion per step, one at the end. Affine arithmetic cost 28 ms per
     * verification on the Odin, so a relay flooding validly signed junk could occupy a core (IMPLEMENTATION-BASELINE-63).
     */
    private class Jacobian(val x: BigInteger, val y: BigInteger, val z: BigInteger)

    private fun double(p: Jacobian?): Jacobian? {
        if (p == null || p.y.signum() == 0) return null
        val a = p.x.multiply(p.x).mod(P)
        val b = p.y.multiply(p.y).mod(P)
        val c = b.multiply(b).mod(P)
        val xb = p.x.add(b)
        val d = xb.multiply(xb).subtract(a).subtract(c).shiftLeft(1).mod(P)
        val e = a.multiply(BigInteger.valueOf(3)).mod(P)
        val f = e.multiply(e).mod(P)
        val x3 = f.subtract(d.shiftLeft(1)).mod(P)
        val y3 = e.multiply(d.subtract(x3)).subtract(c.shiftLeft(3)).mod(P)
        val z3 = p.y.multiply(p.z).shiftLeft(1).mod(P)
        return Jacobian(x3, y3, z3)
    }

    private fun addJ(p: Jacobian?, q: Jacobian?): Jacobian? {
        if (p == null) return q
        if (q == null) return p
        val z1z1 = p.z.multiply(p.z).mod(P)
        val z2z2 = q.z.multiply(q.z).mod(P)
        val u1 = p.x.multiply(z2z2).mod(P)
        val u2 = q.x.multiply(z1z1).mod(P)
        val s1 = p.y.multiply(q.z).multiply(z2z2).mod(P)
        val s2 = q.y.multiply(p.z).multiply(z1z1).mod(P)
        if (u1 == u2) return if (s1 == s2) double(p) else null
        val h = u2.subtract(u1).mod(P)
        val r = s2.subtract(s1).mod(P)
        val hh = h.multiply(h).mod(P)
        val hhh = hh.multiply(h).mod(P)
        val v = u1.multiply(hh).mod(P)
        val x3 = r.multiply(r).subtract(hhh).subtract(v.shiftLeft(1)).mod(P)
        val y3 = r.multiply(v.subtract(x3)).subtract(s1.multiply(hhh)).mod(P)
        val z3 = h.multiply(p.z).multiply(q.z).mod(P)
        return Jacobian(x3, y3, z3)
    }

    private fun toAffine(p: Jacobian?): Point? {
        if (p == null) return null
        val zi = p.z.modInverse(P)
        val zi2 = zi.multiply(zi).mod(P)
        return Point(p.x.multiply(zi2).mod(P), p.y.multiply(zi2).multiply(zi).mod(P))
    }

    private fun multiply(p: Point?, k: BigInteger): Point? {
        if (p == null) return null
        var result: Jacobian? = null
        var addend: Jacobian? = Jacobian(p.x, p.y, BigInteger.ONE)
        for (i in 0 until k.bitLength()) {
            if (k.testBit(i)) result = addJ(result, addend)
            addend = double(addend)
        }
        return toAffine(result)
    }

    private fun bytes(v: BigInteger): ByteArray {
        val raw = v.toByteArray()
        return when {
            raw.size == 32 -> raw
            raw.size > 32 -> raw.copyOfRange(raw.size - 32, raw.size)
            else -> ByteArray(32 - raw.size) + raw
        }
    }

    private fun int(b: ByteArray) = BigInteger(1, b)

    /** True when x < p and some curve point has this x (BIP-340 lift_x). */
    fun liftXOk(x: BigInteger): Boolean = liftX(x) != null

    private fun liftX(x: BigInteger): Point? {
        if (x >= P) return null
        val c = x.modPow(BigInteger.valueOf(3), P).add(SEVEN).mod(P)
        val y = c.modPow(P.add(BigInteger.ONE).shiftRight(2), P)
        if (y.modPow(BigInteger.valueOf(2), P) != c) return null
        return Point(x, if (y.testBit(0)) P.subtract(y) else y)
    }

    private fun taggedHash(tag: String, vararg parts: ByteArray): ByteArray {
        val tagHash = MessageDigest.getInstance("SHA-256").digest(tag.toByteArray(Charsets.UTF_8))
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(tagHash)
        digest.update(tagHash)
        parts.forEach(digest::update)
        return digest.digest()
    }

    /** A fresh throwaway secret key, uniformly in 1..n−1. */
    fun newSecretKey(): ByteArray {
        while (true) secretKeyOrNull(ByteArray(32).also(random::nextBytes))?.let { return it }
    }

    /** [candidate] when it is a valid secret key (1..n−1), else null — the one-in-2^128 draw that must be redrawn. */
    fun secretKeyOrNull(candidate: ByteArray): ByteArray? {
        val d = int(candidate)
        return if (candidate.size == 32 && d.signum() > 0 && d < N) candidate else null
    }

    /** r and s of a signature when r < p and s < n (BIP-340's range rules; s < n also rules out s + n malleability). */
    fun signatureInRange(signature: ByteArray): Boolean {
        if (signature.size != 64) return false
        return int(signature.copyOfRange(0, 32)) < P && int(signature.copyOfRange(32, 64)) < N
    }

    /** The 32-byte x-only public key for [secretKey]. */
    fun publicKey(secretKey: ByteArray): ByteArray {
        val d = int(secretKey)
        require(secretKey.size == 32 && d.signum() > 0 && d < N) { "secret key out of range" }
        return bytes(checkNotNull(multiply(G, d)) { "Scalar multiplication yielded point at infinity" }.x)
    }

    /** Signs [message] with fresh auxiliary randomness (or the given [aux], for the official vectors). */
    fun sign(secretKey: ByteArray, message: ByteArray, aux: ByteArray = ByteArray(32).also(random::nextBytes)): ByteArray {
        require(aux.size == 32)
        val d0 = int(secretKey)
        require(secretKey.size == 32 && d0.signum() > 0 && d0 < N) { "secret key out of range" }
        val pPoint = checkNotNull(multiply(G, d0)) { "Public point yielded point at infinity" }
        val d = if (pPoint.y.testBit(0)) N.subtract(d0) else d0
        val t = bytes(d).also { val h = taggedHash("BIP0340/aux", aux); for (i in 0 until 32) it[i] = (it[i].toInt() xor h[i].toInt()).toByte() }
        val pBytes = bytes(pPoint.x)
        val k0 = int(taggedHash("BIP0340/nonce", t, pBytes, message)).mod(N)
        check(k0.signum() != 0) { "nonce is zero" }
        val rPoint = checkNotNull(multiply(G, k0)) { "Nonce point yielded point at infinity" }
        val k = if (rPoint.y.testBit(0)) N.subtract(k0) else k0
        val rBytes = bytes(rPoint.x)
        val e = int(taggedHash("BIP0340/challenge", rBytes, pBytes, message)).mod(N)
        val signature = rBytes + bytes(k.add(e.multiply(d)).mod(N))
        check(verify(pBytes, message, signature)) { "signature failed its own verification" }
        return signature
    }

    /** True only for a valid BIP-340 signature by [publicKey] (32-byte x-only) over [message]. */
    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != 32 || signature.size != 64) return false
        val pPoint = liftX(int(publicKey)) ?: return false
        if (!signatureInRange(signature)) return false
        val r = int(signature.copyOfRange(0, 32))
        val s = int(signature.copyOfRange(32, 64))
        val e = int(taggedHash("BIP0340/challenge", signature.copyOfRange(0, 32), publicKey, message)).mod(N)
        val rPoint = multiplyTwo(G, s, pPoint, N.subtract(e)) ?: return false
        return !rPoint.y.testBit(0) && rPoint.x == r
    }
}
