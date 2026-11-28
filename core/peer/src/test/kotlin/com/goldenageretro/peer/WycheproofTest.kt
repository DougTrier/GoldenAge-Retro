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
import java.math.BigInteger
import java.security.KeyFactory
import java.security.interfaces.ECPublicKey
import java.security.spec.ECPrivateKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Google's Wycheproof vectors (Apache-2.0; test/resources/vectors/wycheproof) against our P-256 key agreement, our strict
 * signature checks and the platform's AES-GCM. They include the attacks the failure research found: points off the curve
 * (CVE-2015-2613, CVE-2015-7940) and r = s = 0 signatures (CVE-2022-21449). Every "valid" case must succeed with the right
 * result and every "invalid" case must be refused; "acceptable" cases may go either way.
 */
@Suppress("UNCHECKED_CAST")
class WycheproofTest {
    private fun groups(file: String) =
        (Json.parse(resource("vectors/wycheproof/$file")) as Map<String, Any?>)["testGroups"] as List<Map<String, Any?>>

    private fun tests(group: Map<String, Any?>) = group["tests"] as List<Map<String, Any?>>

    @Test fun ecdhP256() {
        var checked = 0
        for (group in groups("ecdh_secp256r1_test.json")) for (t in tests(group)) {
            val result = t["result"] as String
            if (result == "acceptable") continue
            val shared = try { agree(hex(t["public"] as String), hex(t["private"] as String)) } catch (_: Exception) { null }
            when (result) {
                "valid" -> assertEquals("tcId ${t["tcId"]}: ${t["comment"]}", t["shared"], shared?.hex())
                "invalid" -> assertTrue("tcId ${t["tcId"]} must be refused: ${t["comment"]}", shared == null)
            }
            checked++
        }
        assertTrue(checked > 300)
    }

    /** The path a received key takes: X.509 → must be P-256 on the curve → our P256Dh with its own point check. */
    private fun agree(spki: ByteArray, privateScalar: ByteArray): ByteArray {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki)) as ECPublicKey
        Signatures.publicKey(spki) // curve, order and the curve equation
        val raw = P256Dh.encode(key.w)
        val params = (Signatures.publicKey(spki) as ECPublicKey).params
        val private = KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(BigInteger(1, privateScalar), params))
        return P256Dh.agree(P256Dh.keyPairOf(private), raw)
    }

    /**
     * Every invalid signature is refused, always. A valid one must verify unless the platform itself refuses it (a safe
     * refusal, never an acceptance): the PC's JetBrains runtime refuses tcId 350, a valid signature from a k·G whose
     * x-coordinate exceeds the order (found 2026-09-28). Such cases are listed, and our own checks must never be the reason.
     */
    @Test fun ecdsaP256Sha256() {
        var checked = 0
        val platformOnly = mutableListOf<Any?>()
        for (group in groups("ecdsa_secp256r1_sha256_test.json")) {
            val spki = hex(group["publicKeyDer"] as String)
            for (t in tests(group)) {
                val msg = hex(t["msg"] as String)
                val sig = hex(t["sig"] as String)
                val ok = Signatures.verify(spki, msg, sig)
                when (t["result"]) {
                    "valid" -> if (!ok) {
                        assertTrue("tcId ${t["tcId"]} refused by our checks: ${t["comment"]}", !platformVerifies(spki, msg, sig))
                        platformOnly += t["tcId"]
                    }
                    "invalid" -> assertTrue("tcId ${t["tcId"]} must be refused: ${t["comment"]}", !ok)
                }
                checked++
            }
        }
        if (platformOnly.isNotEmpty()) println("ECDSA valid cases refused by this platform itself: $platformOnly")
        assertTrue("at most a few platform-only refusals", platformOnly.size <= 3)
        assertTrue(checked > 400)
    }

    private fun platformVerifies(spki: ByteArray, msg: ByteArray, sig: ByteArray): Boolean = try {
        java.security.Signature.getInstance("SHA256withECDSA").run {
            initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki))); update(msg); verify(sig)
        }
    } catch (_: Exception) { false }

    @Test fun psychicSignatureIsRefused() {
        // r = 0, s = 0 (CVE-2022-21449), for any key and message.
        val zero = hex("3006020100020100")
        val key = SoftwareIdentity().publicKey
        assertTrue(!Signatures.verify(key, "anything".toByteArray(), zero))
        // Even on a platform with the bug (here one that accepts everything), our own checks refuse it, r = n and s = n,
        // and a signature with bytes after the DER.
        val acceptsAll: (java.security.PublicKey, ByteArray, ByteArray) -> Boolean = { _, _, _ -> true }
        val n = "00ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551"
        for (bad in listOf("3006020100020100", "3006020101020100", "3026020101022100" + n.substring(2),
            "302602210" + n.substring(1) + "020101", "3006020101020101" + "00")) {
            assertTrue("refused: $bad", !Signatures.verifyWith(key, "anything".toByteArray(), hex(bad), acceptsAll))
        }
        assertTrue("a well-formed signature reaches the platform", Signatures.verifyWith(key, "x".toByteArray(), hex("3006020101020101"), acceptsAll))
    }

    @Test fun aesGcm256() {
        var checked = 0
        for (group in groups("aes_gcm_test.json")) {
            if ((group["keySize"] as java.math.BigDecimal).toInt() != 256 || (group["ivSize"] as java.math.BigDecimal).toInt() != 96 ||
                (group["tagSize"] as java.math.BigDecimal).toInt() != 128) continue
            for (t in tests(group)) {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(hex(t["key"] as String), "AES"), GCMParameterSpec(128, hex(t["iv"] as String)))
                cipher.updateAAD(hex(t["aad"] as String))
                val plain = try { cipher.doFinal(hex(t["ct"] as String) + hex(t["tag"] as String)) } catch (_: Exception) { null }
                when (t["result"]) {
                    "valid" -> assertArrayEquals("tcId ${t["tcId"]}", hex(t["msg"] as String), plain)
                    "invalid" -> assertTrue("tcId ${t["tcId"]} must be refused: ${t["comment"]}", plain == null)
                }
                checked++
            }
        }
        assertTrue(checked > 20)
    }

    @Test fun offCurvePointIsRefusedBeforeThePlatform() {
        val good = P256Dh.generateKeyPair().public
        val bad = good.copyOf().also { it[64] = (it[64].toInt() xor 1).toByte() }
        try { P256Dh.decode(bad); throw AssertionError("an off-curve point was accepted") } catch (_: NoiseException) { }
    }
}
