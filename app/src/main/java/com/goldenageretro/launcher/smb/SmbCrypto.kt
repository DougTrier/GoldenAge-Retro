/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.smb

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The SMB 3.1.1 constructions, each composed from Android's own primitives (INV-214): HMAC-MD5 and HMAC-SHA256 from
 * javax.crypto.Mac, SHA-512 from MessageDigest, AES and AES-GCM from javax.crypto.Cipher. AES-CMAC (RFC 4493) is a
 * mode built on Android's AES block, as the RFC specifies it; no cipher or hash is implemented here.
 */
internal object SmbCrypto {
    fun hmacMd5(key: ByteArray, vararg parts: ByteArray): ByteArray = hmac("HmacMD5", key, *parts)
    fun hmacSha256(key: ByteArray, vararg parts: ByteArray): ByteArray = hmac("HmacSHA256", key, *parts)

    private fun hmac(algorithm: String, key: ByteArray, vararg parts: ByteArray): ByteArray {
        val mac = Mac.getInstance(algorithm)
        mac.init(SecretKeySpec(key, algorithm))
        for (part in parts) mac.update(part)
        return mac.doFinal()
    }

    /** One step of SMB 3.1.1's pre-authentication integrity hash: SHA-512(previous || message) (MS-SMB2 3.2.5.2). */
    fun preauth(previous: ByteArray, message: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-512").run { update(previous); update(message); digest() }

    /**
     * SMB3KDF: SP800-108 counter mode with HMAC-SHA256, r = 32, L = 128 (MS-SMB2 3.1.4.2). [label] includes its
     * terminating NUL, as MS-SMB2 writes it ("SMBSigningKey\0"); the KDF's own 0x00 separator follows it.
     */
    fun kdf(key: ByteArray, label: String, context: ByteArray): ByteArray =
        hmacSha256(key, byteArrayOf(0, 0, 0, 1), label.toByteArray(Charsets.US_ASCII), byteArrayOf(0), context,
            byteArrayOf(0, 0, 0, 128.toByte())).copyOf(16)

    /**
     * AES-CMAC (RFC 4493) of [message] under the 16-byte [key], composed from Android's AES: CMAC is the last block of
     * AES-CBC with a zero IV over the message, its last block first folded with a subkey, and L is that same CBC of one
     * zero block. No mode or block is computed here.
     */
    fun aesCmac(key: ByteArray, message: ByteArray): ByteArray {
        fun cbc(input: ByteArray): ByteArray = Cipher.getInstance("AES/CBC/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), javax.crypto.spec.IvParameterSpec(ByteArray(16)))
            doFinal(input)
        }
        val l = cbc(ByteArray(16))
        val k1 = doubled(l)
        val k2 = doubled(k1)
        val blocks = maxOf(1, (message.size + 15) / 16)
        val complete = message.isNotEmpty() && message.size % 16 == 0
        val tail = (blocks - 1) * 16
        val input = ByteArray(blocks * 16)
        message.copyInto(input, 0, 0, tail)
        if (complete) {
            for (i in 0 until 16) input[tail + i] = (message[tail + i].toInt() xor k1[i].toInt()).toByte()
        } else {
            val remaining = message.size - tail
            message.copyInto(input, tail, tail, message.size)
            input[tail + remaining] = 0x80.toByte()
            for (i in 0 until 16) input[tail + i] = (input[tail + i].toInt() xor k2[i].toInt()).toByte()
        }
        return cbc(input).copyOfRange(tail, tail + 16)
    }

    /** RFC 4493's subkey step: shift left one bit, and fold in Rb = 0x87 when the top bit was set. */
    private fun doubled(input: ByteArray): ByteArray {
        val out = ByteArray(16)
        for (i in 0 until 16) {
            val next = if (i < 15) (input[i + 1].toInt() and 0xff) ushr 7 else 0
            out[i] = (((input[i].toInt() and 0xff) shl 1) or next).toByte()
        }
        val carryMask = -((input[0].toInt() and 0x80) ushr 7)
        out[15] = (out[15].toInt() xor (0x87 and carryMask)).toByte()
        return out
    }

    /** AES-128-GCM sealing: ciphertext followed by the 16-byte tag. */
    fun gcmSeal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(aad)
            doFinal(plaintext)
        }

    /** AES-128-GCM opening; a wrong tag throws javax.crypto.AEADBadTagException, never returns bytes. */
    fun gcmOpen(key: ByteArray, nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(aad)
            doFinal(sealed)
        }
}
