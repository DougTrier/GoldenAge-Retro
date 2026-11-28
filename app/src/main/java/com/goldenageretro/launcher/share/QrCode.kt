/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

/** A QR symbol's modules: true is dark. Row-major, [size] by [size], without the quiet zone. */
internal class QrMatrix(val size: Int, val version: Int, val mask: Int, private val dark: BooleanArray) {
    operator fun get(x: Int, y: Int): Boolean = dark[y * size + x]
}

/**
 * A QR code encoder for the nearby page's address (IMP-32.17, baseline 1063, INV-664): byte mode, error correction
 * level M, versions 1 to 10 (up to 213 bytes), written in-project from the published algorithm (ISO/IEC 18004).
 *
 * Every trial mask is scored with its own format bits drawn, and the chosen one is drawn again last (Pascal-QRCode #1:
 * codes with stale format bits did not scan). A symbol is drawn dark on light with a four-module quiet zone, whatever
 * the theme ([QrImage]).
 */
internal object QrCode {
    /** The symbol for [text] as UTF-8, or null when it does not fit version 10. */
    fun encode(text: String): QrMatrix? {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val version = (1..MAX_VERSION).firstOrNull { dataCapacityBits(it) >= headerBits(it) + bytes.size * 8 } ?: return null
        val codewords = interleave(version, dataCodewords(version, bytes))
        val size = version * 4 + 17
        val modules = BooleanArray(size * size)
        val function = BooleanArray(size * size)
        drawFunctionPatterns(version, size, modules, function)
        placeData(size, codewords, modules, function)
        var best = 0
        var bestPenalty = Int.MAX_VALUE
        for (mask in 0 until 8) {
            val trial = modules.copyOf()
            applyMask(mask, size, trial, function)
            drawFormat(mask, size, trial)
            val penalty = penalty(size, trial)
            if (penalty < bestPenalty) { best = mask; bestPenalty = penalty }
        }
        applyMask(best, size, modules, function)
        drawFormat(best, size, modules)
        return QrMatrix(size, version, best, modules)
    }

    // --- Capacity (level M) ---

    internal fun eccPerBlock(version: Int) = ECC_PER_BLOCK_M[version - 1]
    internal fun blocks(version: Int) = BLOCKS_M[version - 1]

    /** Data and error correction modules, less every function pattern and the version and format areas. */
    internal fun rawModules(version: Int): Int {
        var result = (16 * version + 128) * version + 64
        if (version >= 2) {
            val alignments = version / 7 + 2
            result -= (25 * alignments - 10) * alignments - 55
            if (version >= 7) result -= 36
        }
        return result
    }

    internal fun dataCodewordCount(version: Int) = rawModules(version) / 8 - eccPerBlock(version) * blocks(version)
    private fun dataCapacityBits(version: Int) = dataCodewordCount(version) * 8
    private fun headerBits(version: Int) = 4 + if (version < 10) 8 else 16

    // --- Data ---

    internal fun dataCodewords(version: Int, bytes: ByteArray): IntArray {
        val bits = BitBuffer()
        bits.append(0b0100, 4)
        bits.append(bytes.size, if (version < 10) 8 else 16)
        for (b in bytes) bits.append(b.toInt() and 0xFF, 8)
        val capacity = dataCapacityBits(version)
        bits.append(0, minOf(4, capacity - bits.length))
        bits.append(0, (8 - bits.length % 8) % 8)
        var pad = 0xEC
        while (bits.length < capacity) { bits.append(pad, 8); pad = pad xor 0xEC xor 0x11 }
        return bits.bytes()
    }

    internal fun interleave(version: Int, data: IntArray): IntArray {
        val count = blocks(version)
        val ecc = eccPerBlock(version)
        val total = rawModules(version) / 8
        val shortCount = count - total % count
        val shortData = total / count - ecc
        val divisor = generator(ecc)
        val dataBlocks = ArrayList<IntArray>()
        val eccBlocks = ArrayList<IntArray>()
        var k = 0
        for (i in 0 until count) {
            val length = shortData + if (i < shortCount) 0 else 1
            val block = data.copyOfRange(k, k + length)
            k += length
            dataBlocks += block
            eccBlocks += remainder(block, divisor)
        }
        val out = ArrayList<Int>(total)
        for (i in 0..shortData) for (block in dataBlocks) if (i < block.size) out += block[i]
        for (i in 0 until ecc) for (block in eccBlocks) out += block[i]
        check(out.size == total)
        return out.toIntArray()
    }

    // --- Reed-Solomon over GF(256), polynomial 0x11D ---

    internal fun multiply(a: Int, b: Int): Int {
        var x = a
        var y = b
        var result = 0
        while (y != 0) {
            if (y and 1 != 0) result = result xor x
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
            y = y ushr 1
        }
        return result
    }

    /** Coefficients of the product of (x - 2^i) for i below [degree], highest power first, leading 1 dropped. */
    internal fun generator(degree: Int): IntArray {
        val result = IntArray(degree)
        result[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in 0 until degree) {
                result[j] = multiply(result[j], root)
                if (j + 1 < degree) result[j] = result[j] xor result[j + 1]
            }
            root = multiply(root, 2)
        }
        return result
    }

    internal fun remainder(data: IntArray, divisor: IntArray): IntArray {
        val result = IntArray(divisor.size)
        for (b in data) {
            val factor = b xor result[0]
            System.arraycopy(result, 1, result, 0, result.size - 1)
            result[result.size - 1] = 0
            for (i in result.indices) result[i] = result[i] xor multiply(divisor[i], factor)
        }
        return result
    }

    // --- Function patterns ---

    internal fun alignmentCentres(version: Int): IntArray = ALIGNMENT[version - 1]

    private fun drawFunctionPatterns(version: Int, size: Int, modules: BooleanArray, function: BooleanArray) {
        fun set(x: Int, y: Int, dark: Boolean) { modules[y * size + x] = dark; function[y * size + x] = true }
        for (i in 0 until size) { set(6, i, i % 2 == 0); set(i, 6, i % 2 == 0) }
        for ((cx, cy) in listOf(3 to 3, size - 4 to 3, 3 to size - 4)) {
            for (dy in -4..4) for (dx in -4..4) {
                val x = cx + dx
                val y = cy + dy
                if (x in 0 until size && y in 0 until size) {
                    val d = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    set(x, y, d != 2 && d != 4)
                }
            }
        }
        val centres = alignmentCentres(version)
        for (cy in centres) for (cx in centres) {
            val corner = (cx == 6 && cy == 6) || (cx == 6 && cy == centres.last()) || (cx == centres.last() && cy == 6)
            if (corner) continue
            for (dy in -2..2) for (dx in -2..2) set(cx + dx, cy + dy, maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1)
        }
        // Reserve the format areas (drawn per mask) and the dark module.
        drawFormat(0, size, modules, function)
        if (version >= 7) {
            val bits = versionBits(version)
            for (i in 0 until 18) {
                val dark = (bits ushr i) and 1 != 0
                val a = size - 11 + i % 3
                val b = i / 3
                set(a, b, dark)
                set(b, a, dark)
            }
        }
    }

    /** 15 format bits for level M and [mask]: BCH(15,5) with 0x537, then XOR 0x5412. */
    internal fun formatBits(mask: Int): Int {
        val data = (0b00 shl 3) or mask
        var rem = data
        repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * 0x537) }
        return ((data shl 10) or rem) xor 0x5412
    }

    /** 18 version bits: BCH(18,6) with 0x1F25. */
    internal fun versionBits(version: Int): Int {
        var rem = version
        repeat(12) { rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25) }
        return (version shl 12) or rem
    }

    private fun drawFormat(mask: Int, size: Int, modules: BooleanArray, function: BooleanArray? = null) {
        val bits = formatBits(mask)
        fun set(x: Int, y: Int, dark: Boolean) { modules[y * size + x] = dark; function?.set(y * size + x, true) }
        fun bit(i: Int) = (bits ushr i) and 1 != 0
        for (i in 0..5) set(8, i, bit(i))
        set(8, 7, bit(6))
        set(8, 8, bit(7))
        set(7, 8, bit(8))
        for (i in 9 until 15) set(14 - i, 8, bit(i))
        for (i in 0 until 8) set(size - 1 - i, 8, bit(i))
        for (i in 8 until 15) set(8, size - 15 + i, bit(i))
        set(8, size - 8, true)
    }

    // --- Data placement and masking ---

    private fun placeData(size: Int, codewords: IntArray, modules: BooleanArray, function: BooleanArray) {
        var i = 0
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                for (j in 0..1) {
                    val x = right - j
                    val upward = (right + 1) and 2 == 0
                    val y = if (upward) size - 1 - vert else vert
                    if (!function[y * size + x] && i < codewords.size * 8) {
                        modules[y * size + x] = (codewords[i ushr 3] ushr (7 - (i and 7))) and 1 != 0
                        i++
                    }
                }
            }
            right -= 2
        }
    }

    internal fun masked(mask: Int, x: Int, y: Int): Boolean = when (mask) {
        0 -> (x + y) % 2 == 0
        1 -> y % 2 == 0
        2 -> x % 3 == 0
        3 -> (x + y) % 3 == 0
        4 -> (x / 3 + y / 2) % 2 == 0
        5 -> x * y % 2 + x * y % 3 == 0
        6 -> (x * y % 2 + x * y % 3) % 2 == 0
        else -> ((x + y) % 2 + x * y % 3) % 2 == 0
    }

    private fun applyMask(mask: Int, size: Int, modules: BooleanArray, function: BooleanArray) {
        for (y in 0 until size) for (x in 0 until size) {
            if (!function[y * size + x] && masked(mask, x, y)) modules[y * size + x] = !modules[y * size + x]
        }
    }

    /** ISO/IEC 18004's four penalty rules; the lowest total chooses the mask. */
    internal fun penalty(size: Int, modules: BooleanArray): Int {
        fun at(x: Int, y: Int) = modules[y * size + x]
        var total = 0
        for (horizontal in listOf(true, false)) {
            for (a in 0 until size) {
                var run = 1
                for (b in 1 until size) {
                    val same = if (horizontal) at(b, a) == at(b - 1, a) else at(a, b) == at(a, b - 1)
                    if (same) { run++; if (run == 5) total += 3 else if (run > 5) total += 1 } else run = 1
                }
                for (b in 0..size - 11) {
                    val line = BooleanArray(11) { if (horizontal) at(b + it, a) else at(a, b + it) }
                    if (line.contentEquals(FINDER_LIKE) || line.contentEquals(FINDER_LIKE.reversedArray())) total += 40
                }
            }
        }
        for (y in 0 until size - 1) for (x in 0 until size - 1) {
            val c = at(x, y)
            if (c == at(x + 1, y) && c == at(x, y + 1) && c == at(x + 1, y + 1)) total += 3
        }
        val dark = modules.count { it }
        total += kotlin.math.abs(dark * 100 / modules.size - 50) / 5 * 10
        return total
    }

    private class BitBuffer {
        private val bits = ArrayList<Boolean>()
        val length get() = bits.size
        fun append(value: Int, count: Int) { for (i in count - 1 downTo 0) bits += (value ushr i) and 1 != 0 }
        fun bytes(): IntArray = IntArray(bits.size / 8) { n -> (0 until 8).fold(0) { acc, i -> (acc shl 1) or if (bits[n * 8 + i]) 1 else 0 } }
    }

    const val MAX_VERSION = 10
    private val ECC_PER_BLOCK_M = intArrayOf(10, 16, 26, 18, 24, 16, 18, 22, 22, 26)
    private val BLOCKS_M = intArrayOf(1, 1, 1, 2, 2, 4, 4, 4, 5, 5)
    private val ALIGNMENT = arrayOf(intArrayOf(), intArrayOf(6, 18), intArrayOf(6, 22), intArrayOf(6, 26),
        intArrayOf(6, 30), intArrayOf(6, 34), intArrayOf(6, 22, 38), intArrayOf(6, 24, 42), intArrayOf(6, 26, 46),
        intArrayOf(6, 28, 50))
    private val FINDER_LIKE = booleanArrayOf(true, false, true, true, true, false, true, false, false, false, false)
}
