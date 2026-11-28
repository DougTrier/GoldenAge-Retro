/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/**
 * A raw LZMA (LZMA1) stream decoded into a buffer of known size (IMP-32.19, INV-783): written for Goldenage from the
 * published LZMA format (Igor Pavlov's public-domain specification), the way MAME's CHD codec "cdlz" stores a disc's
 * sectors (lc 3, lp 0, pb 2, no header, no end marker). Read only, bounded: every input byte is read inside [end],
 * every match is checked against what was already written, and anything else stops the decode with [LzmaBroken]. The
 * whole output is the dictionary, so its size is the only window.
 */
internal class LzmaRaw private constructor(private val input: ByteArray, start: Int, private val end: Int,
    private val out: ByteArray, lc: Int, lp: Int, pb: Int) {
    private var inPos = start
    private var range = 0xFFFFFFFFL
    private var code = 0L
    private val lc = lc
    private val lpMask = (1 shl lp) - 1
    private val pbMask = (1 shl pb) - 1
    private val literal = ShortArray(0x300 shl (lc + lp)) { INIT }
    private val isMatch = ShortArray(STATES shl POS_BITS_MAX) { INIT }
    private val isRep = ShortArray(STATES) { INIT }
    private val isRepG0 = ShortArray(STATES) { INIT }
    private val isRepG1 = ShortArray(STATES) { INIT }
    private val isRepG2 = ShortArray(STATES) { INIT }
    private val isRep0Long = ShortArray(STATES shl POS_BITS_MAX) { INIT }
    private val posSlot = Array(LEN_TO_POS_STATES) { ShortArray(1 shl 6) { INIT } }
    private val posSpecial = ShortArray(1 + FULL_DISTANCES - END_POS_MODEL) { INIT }
    private val align = ShortArray(1 shl ALIGN_BITS) { INIT }
    private val lengths = Length()
    private val repLengths = Length()

    /** The bytes read from [input] so far, counted from its start offset; valid once [decode] returns. */
    var consumed = 0
        private set
    private val first = start

    private fun byte(): Int {
        if (inPos >= end) throw LzmaBroken()
        return input[inPos++].toInt() and 0xFF
    }

    private fun normalize() {
        if (range < TOP) { range = (range shl 8) and MASK32; code = ((code shl 8) or byte().toLong()) and MASK32 }
    }

    private fun bit(probs: ShortArray, index: Int): Int {
        val p = probs[index].toInt()
        val bound = (range ushr MODEL_BITS) * p
        return if (code < bound) {
            range = bound
            probs[index] = (p + ((MODEL_TOTAL - p) ushr MOVE_BITS)).toShort()
            normalize(); 0
        } else {
            range -= bound; code -= bound
            probs[index] = (p - (p ushr MOVE_BITS)).toShort()
            normalize(); 1
        }
    }

    private fun direct(count: Int): Int {
        var result = 0
        repeat(count) {
            range = range ushr 1
            val b = if (code >= range) { code -= range; 1 } else 0
            result = (result shl 1) or b
            normalize()
        }
        return result
    }

    private fun tree(probs: ShortArray, bits: Int, base: Int = 0): Int {
        var m = 1
        repeat(bits) { m = (m shl 1) or bit(probs, base + m) }
        return m - (1 shl bits)
    }

    private fun reverse(probs: ShortArray, bits: Int, base: Int = 0): Int {
        var m = 1
        var symbol = 0
        for (i in 0 until bits) {
            val b = bit(probs, base + m)
            m = (m shl 1) or b
            symbol = symbol or (b shl i)
        }
        return symbol
    }

    private inner class Length {
        private val choice = ShortArray(2) { INIT }
        private val low = Array(1 shl POS_BITS_MAX) { ShortArray(1 shl 3) { INIT } }
        private val mid = Array(1 shl POS_BITS_MAX) { ShortArray(1 shl 3) { INIT } }
        private val high = ShortArray(1 shl 8) { INIT }
        fun decode(posState: Int): Int = when {
            bit(choice, 0) == 0 -> tree(low[posState], 3)
            bit(choice, 1) == 0 -> 8 + tree(mid[posState], 3)
            else -> 16 + tree(high, 8)
        }
    }

    private fun distance(length: Int): Long {
        val slot = tree(posSlot[minOf(length, LEN_TO_POS_STATES - 1)], 6)
        if (slot < 4) return slot.toLong()
        val directBits = (slot ushr 1) - 1
        var dist = ((2 or (slot and 1)).toLong() shl directBits)
        if (slot < END_POS_MODEL) {
            dist += reverse(posSpecial, directBits, (dist - slot).toInt())
        } else {
            dist += direct(directBits - ALIGN_BITS).toLong() shl ALIGN_BITS
            dist += reverse(align, ALIGN_BITS)
        }
        return dist
    }

    private fun decode() {
        if (byte() != 0) throw LzmaBroken()
        repeat(4) { code = ((code shl 8) or byte().toLong()) and MASK32 }
        if (code >= range) throw LzmaBroken()
        var state = 0
        var rep0 = 0L; var rep1 = 0L; var rep2 = 0L; var rep3 = 0L
        var outPos = 0
        while (outPos < out.size) {
            val posState = outPos and pbMask
            if (bit(isMatch, (state shl POS_BITS_MAX) + posState) == 0) {
                val previous = if (outPos > 0) out[outPos - 1].toInt() and 0xFF else 0
                val base = 0x300 * (((outPos and lpMask) shl lc) + (previous ushr (8 - lc)))
                var symbol = 1
                if (state >= 7) {
                    if (rep0 >= outPos) throw LzmaBroken()
                    var matchByte = out[outPos - rep0.toInt() - 1].toInt() and 0xFF
                    while (symbol < 0x100) {
                        val matchBit = (matchByte ushr 7) and 1
                        matchByte = matchByte shl 1
                        val b = bit(literal, base + ((1 + matchBit) shl 8) + symbol)
                        symbol = (symbol shl 1) or b
                        if (matchBit != b) break
                    }
                }
                while (symbol < 0x100) symbol = (symbol shl 1) or bit(literal, base + symbol)
                out[outPos++] = symbol.toByte()
                state = if (state < 4) 0 else if (state < 10) state - 3 else state - 6
                continue
            }
            var length: Int
            if (bit(isRep, state) != 0) {
                if (outPos == 0) throw LzmaBroken()
                if (bit(isRepG0, state) == 0) {
                    if (bit(isRep0Long, (state shl POS_BITS_MAX) + posState) == 0) {
                        state = if (state < 7) 9 else 11
                        if (rep0 >= outPos) throw LzmaBroken()
                        out[outPos] = out[outPos - rep0.toInt() - 1]
                        outPos++
                        continue
                    }
                } else {
                    val dist: Long
                    if (bit(isRepG1, state) == 0) dist = rep1 else {
                        if (bit(isRepG2, state) == 0) dist = rep2 else { dist = rep3; rep3 = rep2 }
                        rep2 = rep1
                    }
                    rep1 = rep0; rep0 = dist
                }
                length = repLengths.decode(posState)
                state = if (state < 7) 8 else 11
            } else {
                rep3 = rep2; rep2 = rep1; rep1 = rep0
                length = lengths.decode(posState)
                state = if (state < 7) 7 else 10
                rep0 = distance(length)
                if (rep0 == MASK32) break // The end marker; MAME writes none, a decoder may meet one.
            }
            if (rep0 >= outPos) throw LzmaBroken()
            var count = length + MIN_MATCH
            val from = outPos - rep0.toInt() - 1
            var i = 0
            while (count > 0 && outPos < out.size) { out[outPos++] = out[from + i]; i++; count-- }
        }
        if (outPos != out.size) throw LzmaBroken()
        consumed = inPos - first
    }

    companion object {
        private const val INIT: Short = 1024
        private const val MODEL_BITS = 11
        private const val MODEL_TOTAL = 1 shl MODEL_BITS
        private const val MOVE_BITS = 5
        private const val TOP = 1L shl 24
        private const val MASK32 = 0xFFFFFFFFL
        private const val STATES = 12
        private const val POS_BITS_MAX = 4
        private const val LEN_TO_POS_STATES = 4
        private const val ALIGN_BITS = 4
        private const val END_POS_MODEL = 14
        private const val FULL_DISTANCES = 1 shl (END_POS_MODEL ushr 1)
        private const val MIN_MATCH = 2

        /**
         * [size] bytes decoded from [input] between [start] and [end] with literal context [lc], literal position [lp]
         * and position bits [pb], with how many input bytes the stream took; null when the stream is not a whole,
         * well-formed LZMA stream of that size within those bounds.
         */
        fun decode(input: ByteArray, start: Int, end: Int, size: Int, lc: Int = 3, lp: Int = 0, pb: Int = 2): Pair<ByteArray, Int>? {
            if (start < 0 || end > input.size || start > end || size !in 1..MAX_OUTPUT || lc !in 0..8 || lp !in 0..4 ||
                pb !in 0..4) return null
            val out = ByteArray(size)
            val decoder = LzmaRaw(input, start, end, out, lc, lp, pb)
            return try { decoder.decode(); out to decoder.consumed } catch (_: LzmaBroken) { null }
                catch (_: IndexOutOfBoundsException) { null }
        }

        /** CHD hunks are at most 512 KiB (MAME chd.h). */
        const val MAX_OUTPUT = 512 * 1024
    }
}

internal class LzmaBroken : RuntimeException()
