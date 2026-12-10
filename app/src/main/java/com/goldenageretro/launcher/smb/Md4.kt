/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.smb

/**
 * MD4 (RFC 1320), INV-214's second named exception (Doug, 2026-11-05: "Yes, approved, build the in-app SMB client").
 * Android has no MD4, and NTLMv2 needs it for one step only: turning the share's password into the NT hash that keys
 * NTOWFv2's HMAC-MD5. It is never used to protect, identify or check data. Checked against RFC 1320's own test suite.
 */
internal object Md4 {
    fun digest(input: ByteArray): ByteArray {
        val bits = input.size.toLong() * 8
        val padding = ((55 - input.size) % 64 + 64) % 64
        val message = ByteArray(input.size + 1 + padding + 8)
        input.copyInto(message)
        message[input.size] = 0x80.toByte()
        for (i in 0 until 8) message[message.size - 8 + i] = (bits ushr (8 * i)).toByte()
        var a = 0x67452301
        var b = 0xefcdab89.toInt()
        var c = 0x98badcfe.toInt()
        var d = 0x10325476
        val x = IntArray(16)
        try {
            for (block in message.indices step 64) {
                for (i in 0 until 16) {
                    val at = block + 4 * i
                    x[i] = (message[at].toInt() and 0xff) or ((message[at + 1].toInt() and 0xff) shl 8) or
                        ((message[at + 2].toInt() and 0xff) shl 16) or ((message[at + 3].toInt() and 0xff) shl 24)
                }
                val aa = a; val bb = b; val cc = c; val dd = d
                for (i in 0 until 16 step 4) {
                    a = (a + f(b, c, d) + x[i]).rotateLeft(3)
                    d = (d + f(a, b, c) + x[i + 1]).rotateLeft(7)
                    c = (c + f(d, a, b) + x[i + 2]).rotateLeft(11)
                    b = (b + f(c, d, a) + x[i + 3]).rotateLeft(19)
                }
                for (i in 0 until 4) {
                    a = (a + g(b, c, d) + x[i] + ROUND_2).rotateLeft(3)
                    d = (d + g(a, b, c) + x[i + 4] + ROUND_2).rotateLeft(5)
                    c = (c + g(d, a, b) + x[i + 8] + ROUND_2).rotateLeft(9)
                    b = (b + g(c, d, a) + x[i + 12] + ROUND_2).rotateLeft(13)
                }
                for (i in intArrayOf(0, 2, 1, 3)) {
                    a = (a + h(b, c, d) + x[i] + ROUND_3).rotateLeft(3)
                    d = (d + h(a, b, c) + x[i + 8] + ROUND_3).rotateLeft(9)
                    c = (c + h(d, a, b) + x[i + 4] + ROUND_3).rotateLeft(11)
                    b = (b + h(c, d, a) + x[i + 12] + ROUND_3).rotateLeft(15)
                }
                a += aa; b += bb; c += cc; d += dd
            }
        } finally {
            message.fill(0)
            x.fill(0)
        }
        val out = ByteArray(16)
        for ((n, word) in intArrayOf(a, b, c, d).withIndex()) for (i in 0 until 4) out[4 * n + i] = (word ushr (8 * i)).toByte()
        return out
    }

    private fun f(x: Int, y: Int, z: Int) = (x and y) or (x.inv() and z)
    private fun g(x: Int, y: Int, z: Int) = (x and y) or (x and z) or (y and z)
    private fun h(x: Int, y: Int, z: Int) = x xor y xor z

    private const val ROUND_2 = 0x5A827999
    private const val ROUND_3 = 0x6ED9EBA1
}
