/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.noise.Dh
import com.goldenageretro.peer.noise.DhKeyPair
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.KeyAgreement

/** A minimal JSON reader for the published test vectors (test code only; the product has no JSON in this module). */
object Json {
    fun parse(text: String): Any? = Parser(text).run { value().also { skip(); check(at == text.length) { "trailing data" } } }

    private class Parser(val s: String) {
        var at = 0
        fun skip() { while (at < s.length && s[at].isWhitespace()) at++ }
        fun value(): Any? {
            skip()
            return when (s[at]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> { at += 4; true }
                'f' -> { at += 5; false }
                'n' -> { at += 4; null }
                else -> num()
            }
        }
        fun obj(): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>(); at++; skip()
            if (s[at] == '}') { at++; return m }
            while (true) {
                skip(); val k = str(); skip(); check(s[at] == ':'); at++
                m[k] = value(); skip()
                if (s[at] == ',') { at++; continue }
                check(s[at] == '}'); at++; return m
            }
        }
        fun arr(): List<Any?> {
            val l = ArrayList<Any?>(); at++; skip()
            if (s[at] == ']') { at++; return l }
            while (true) {
                l += value(); skip()
                if (s[at] == ',') { at++; continue }
                check(s[at] == ']'); at++; return l
            }
        }
        fun str(): String {
            check(s[at] == '"'); at++
            val b = StringBuilder()
            while (s[at] != '"') {
                if (s[at] == '\\') {
                    at++
                    when (val c = s[at]) {
                        'n' -> b.append('\n'); 't' -> b.append('\t'); 'r' -> b.append('\r'); 'b' -> b.append('\b'); 'f' -> b.append('\u000c')
                        'u' -> { b.append(s.substring(at + 1, at + 5).toInt(16).toChar()); at += 4 }
                        else -> b.append(c)
                    }
                    at++
                } else b.append(s[at++])
            }
            at++
            return b.toString()
        }
        fun num(): Any {
            val start = at
            while (at < s.length && (s[at].isDigit() || s[at] in "+-.eE")) at++
            return s.substring(start, at).toBigDecimal()
        }
    }
}

fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

fun resource(path: String): String =
    requireNotNull(Json::class.java.getResourceAsStream("/$path")) { "missing $path" }.use { it.readBytes().toString(Charsets.UTF_8) }

/** A software identity for tests; on devices it is an Android Keystore key. */
class SoftwareIdentity : IdentityKey {
    private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    override val publicKey: ByteArray = pair.public.encoded
    override fun sign(data: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run { initSign(pair.private); update(data); sign() }
}

/**
 * X25519 from the JDK, only to run the official Noise vectors (Android 11 lacks it; the product uses P-256). Keys are
 * little-endian as RFC 7748 and Noise specify.
 */
object X25519TestDh : Dh {
    override val name = "25519"
    override val dhLen = 32
    override val publicLen = 32

    class Pair internal constructor(public: ByteArray, internal val private: PrivateKey) : DhKeyPair(public)

    fun fromPrivate(scalar: ByteArray): DhKeyPair {
        // PKCS#8 and X.509 encodings (RFC 8410) work on the JDK and on Android's Conscrypt, which refuses the raw XEC specs
        // (found on the Flip 2, Android 13, 2026-09-28).
        val private = KeyFactory.getInstance("XDH").generatePrivate(PKCS8EncodedKeySpec(hex("302e020100300506032b656e04220420") + scalar))
        val basePoint = ByteArray(32).also { it[0] = 9 }
        return Pair(agreeWith(private, basePoint), private)
    }

    override fun generateKeyPair(): DhKeyPair {
        val scalar = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        return fromPrivate(scalar)
    }

    override fun agree(own: DhKeyPair, peerPublic: ByteArray): ByteArray = agreeWith((own as Pair).private, peerPublic)

    private fun agreeWith(private: PrivateKey, peerPublic: ByteArray): ByteArray {
        val peer = KeyFactory.getInstance("XDH").generatePublic(X509EncodedKeySpec(hex("302a300506032b656e032100") + peerPublic))
        return KeyAgreement.getInstance("XDH").run { init(private); doPhase(peer, true); generateSecret() }
    }
}
