/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.relay.Bip340
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** BIP-340 against its official vectors (bitcoin/bips `bip-0340/test-vectors.csv`), and INV-214's source scan. */
class Bip340Test {
    private data class Vector(val index: Int, val secretKey: String, val publicKey: String, val aux: String, val message: String,
                              val signature: String, val valid: Boolean, val comment: String)

    private val vectors: List<Vector> = resource("vectors/bip340/test-vectors.csv").lines()
        .drop(1).filter { it.isNotBlank() }.map { line ->
            val f = line.split(",", limit = 8)
            Vector(f[0].toInt(), f[1], f[2], f[3], f[4], f[5], f[6] == "TRUE", f.getOrElse(7) { "" })
        }

    @Test fun everyOfficialVectorPasses() {
        assertEquals("all vectors read", 19, vectors.size)
        for (v in vectors) {
            val pk = hex(v.publicKey.lowercase())
            if (v.secretKey.isNotEmpty()) {
                val sk = hex(v.secretKey.lowercase())
                assertArrayEquals("vector ${v.index}: public key", pk, Bip340.publicKey(sk))
                assertArrayEquals("vector ${v.index}: signature", hex(v.signature.lowercase()),
                    Bip340.sign(sk, hex(v.message.lowercase()), hex(v.aux.lowercase())))
            }
            assertEquals("vector ${v.index} (${v.comment})", v.valid, Bip340.verify(pk, hex(v.message.lowercase()), hex(v.signature.lowercase())))
        }
    }

    @Test fun throwawayKeysSignAndVerifyAndNeverReuseANonce() {
        val sk = Bip340.newSecretKey()
        val pk = Bip340.publicKey(sk)
        val message = "goldenage".toByteArray()
        val a = Bip340.sign(sk, message)
        val b = Bip340.sign(sk, message)
        assertTrue(Bip340.verify(pk, message, a))
        assertTrue("fresh randomness each time: a different nonce, so a different R", !a.copyOfRange(0, 32).contentEquals(b.copyOfRange(0, 32)))
        assertTrue("another message", !Bip340.verify(pk, "goldenagf".toByteArray(), a))
        assertTrue("another key", !Bip340.verify(Bip340.publicKey(Bip340.newSecretKey()), message, a))
        assertTrue("wrong sizes", !Bip340.verify(pk.copyOf(31), message, a) && !Bip340.verify(pk, message, a.copyOf(63)))
    }

    /**
     * The specification's range and curve checks, each on its own: whole-signature tests cannot see them, because the
     * verification equation also fails for these inputs (found by forced red, INV-243).
     */
    @Test fun rangeAndCurveChecksHoldOnTheirOwn() {
        val p = java.math.BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F", 16)
        val n = hex("fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141")
        val good = Bip340.sign(Bip340.newSecretKey(), byteArrayOf(1))
        assertTrue(Bip340.signatureInRange(good))
        assertTrue("r = p", !Bip340.signatureInRange(hex("fffffffffffffffffffffffffffffffffffffffffffffffffffffffefffffc2f") + good.copyOfRange(32, 64)))
        assertTrue("s = n", !Bip340.signatureInRange(good.copyOfRange(0, 32) + n))
        assertTrue("x = p", !Bip340.liftXOk(p))
        // A 32-byte x of p + t, where t is a valid x, must not be read as t (forced red found x = p alone did not show it).
        val t = (1..1000).map { java.math.BigInteger.valueOf(it.toLong()) }.first { Bip340.liftXOk(it) }
        assertTrue("x = p + $t", !Bip340.liftXOk(p.add(t)) && p.add(t).bitLength() <= 256)
        // Vector 5's key: an x with no point on the curve.
        assertTrue("x off the curve", !Bip340.liftXOk(java.math.BigInteger("EEFDEA4CDB677750A420FEE807EACF21EB9898AE79B9768766E4FAA04A2D4A34", 16)))
        assertTrue("x on the curve", Bip340.liftXOk(java.math.BigInteger("79BE667EF9DCBBAC55A06295CE870B07029BFCDB2DCE28D959F2815B16F81798", 16)))
        assertTrue("zero key", Bip340.secretKeyOrNull(ByteArray(32)) == null)
        assertTrue("key = n", Bip340.secretKeyOrNull(n) == null)
        assertTrue("key = 1", Bip340.secretKeyOrNull(ByteArray(31) + byteArrayOf(1)) != null)
    }

    /**
     * INV-214: curve and field arithmetic (modular exponentiation and inversion), home-made crypto providers and the
     * MD-family round constants appear only in the named exceptions: BIP-340, and MD4 for NTLMv2's NT hash (Doug,
     * 2026-11-05). Scans the first-party sources of the modules that hold transport code.
     */
    @Test fun noOtherFileImplementsCryptoMaths() {
        // A source scan: it runs where the sources are (the PC), and is skipped on a device, which has none.
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.firstOrNull { File(it, "settings.gradle.kts").exists() }
        org.junit.Assume.assumeTrue("no source tree on this machine", root != null)
        root!!
        val allowed = setOf("Bip340.kt", "Md4.kt")
        val markers = listOf(".modPow(", ".modInverse(", "CipherSpi", "MessageDigestSpi", "SignatureSpi", "KeyAgreementSpi", "MacSpi",
            "0x67452301", "0x5A827999", "0x6ED9EBA1")
        val offenders = listOf("core/peer/src/main", "app/src/main", "core/persistence/src/main", "core/security/src/main")
            .map { File(root, it) }.filter { it.exists() }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList() }
            .filter { it.name !in allowed && markers.any { m -> m in it.readText() } }
            .map { it.relativeTo(root).path }
        assertTrue("crypto maths outside the named exception: $offenders", offenders.isEmpty())
    }
}
