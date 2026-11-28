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
 * A CHD version 5 file's compressed hunk map (IMP-32.19, INV-804), decoded as libchdr does and checked against the
 * map's own CRC-16 before any entry is trusted: a 16-byte header (compressed length, first hunk's offset, CRC, and the
 * bit widths of lengths, self and parent references), then one MSB-first bit stream holding a 16-symbol Huffman tree
 * (4-bit lengths, 1 escaping a literal 1 or a run of 3 to 18), each hunk's compression type with two run-length
 * symbols, then each hunk's length, CRC or reference. Any length past its bounds, a bit width over 32 or a CRC that
 * does not match gives null, never an exception.
 */
internal object ChdMap {
    const val HEADER = 16
    const val TYPE_NONE = 4
    const val TYPE_SELF = 5
    const val TYPE_PARENT = 6

    /** One hunk: its compression type (0 to 3 name the header's codecs), its length and offset in the file. */
    data class Entry(val type: Int, val length: Long, val offset: Long)

    /** The compressed map's length after its 16-byte header, from the first bytes at the map's offset; null if unusable. */
    fun compressedLength(header: ByteArray): Long? =
        if (header.size < HEADER) null else u32(header, 0).takeIf { it > 0 }

    /**
     * The entries of [hunkCount] hunks of [hunkBytes] from [map] (its 16-byte header and compressed bytes), or null when
     * the map cannot be decoded or its CRC does not match.
     */
    fun decode(map: ByteArray, hunkCount: Int, hunkBytes: Long, unitBytes: Long): List<Entry>? {
        if (map.size < HEADER || hunkCount <= 0 || hunkBytes <= 0 || unitBytes <= 0) return null
        val length = u32(map, 0)
        if (length <= 0 || HEADER + length > map.size) return null
        val firstOffset = u48(map, 4)
        val crc = ((map[10].toInt() and 0xFF) shl 8) or (map[11].toInt() and 0xFF)
        val lengthBits = map[12].toInt() and 0xFF
        val selfBits = map[13].toInt() and 0xFF
        val parentBits = map[14].toInt() and 0xFF
        if (lengthBits > 32 || selfBits > 32 || parentBits > 32) return null
        val bits = Bits(map, HEADER, HEADER + length.toInt())
        val huffman = Huffman.import(bits) ?: return null
        val types = IntArray(hunkCount)
        var repeat = 0
        var last = 0
        for (h in 0 until hunkCount) {
            if (repeat > 0) { types[h] = last; repeat--; continue }
            when (val symbol = huffman.decode(bits)) {
                RLE_SMALL -> { types[h] = last; repeat = 2 + huffman.decode(bits) }
                RLE_LARGE -> { types[h] = last; val high = huffman.decode(bits); repeat = 2 + 16 + (high shl 4) + huffman.decode(bits) }
                else -> { types[h] = symbol; last = symbol }
            }
        }
        val entries = ArrayList<Entry>(hunkCount)
        val raw = ByteArray(hunkCount * 12)
        var current = firstOffset
        var lastSelf = 0L
        var lastParent = 0L
        for (h in 0 until hunkCount) {
            var type = types[h]
            var offset = current
            var size = 0L
            var hunkCrc = 0
            when (type) {
                0, 1, 2, 3 -> { size = bits.read(lengthBits); current += size; hunkCrc = bits.read(16).toInt() }
                TYPE_NONE -> { size = hunkBytes; current += hunkBytes; hunkCrc = bits.read(16).toInt() }
                TYPE_SELF -> { offset = bits.read(selfBits); lastSelf = offset }
                TYPE_PARENT -> { offset = bits.read(parentBits); lastParent = offset }
                SELF_1, SELF_0 -> { if (type == SELF_1) lastSelf++; type = TYPE_SELF; offset = lastSelf }
                PARENT_SELF -> { type = TYPE_PARENT; offset = h.toLong() * hunkBytes / unitBytes; lastParent = offset }
                PARENT_1, PARENT_0 -> { if (type == PARENT_1) lastParent += hunkBytes / unitBytes; type = TYPE_PARENT; offset = lastParent }
                else -> return null
            }
            if (bits.overrun) return null
            val at = h * 12
            raw[at] = type.toByte()
            for (i in 0..2) raw[at + 1 + i] = (size shr (8 * (2 - i))).toByte()
            for (i in 0..5) raw[at + 4 + i] = (offset shr (8 * (5 - i))).toByte()
            raw[at + 10] = (hunkCrc shr 8).toByte(); raw[at + 11] = hunkCrc.toByte()
            entries += Entry(type, size and 0xFFFFFF, offset and 0xFFFFFFFFFFFFL)
        }
        return entries.takeIf { crc16(raw) == crc }
    }

    private const val RLE_SMALL = 7
    private const val RLE_LARGE = 8
    private const val SELF_0 = 9
    private const val SELF_1 = 10
    private const val PARENT_SELF = 11
    private const val PARENT_0 = 12
    private const val PARENT_1 = 13

    /** CRC-16/CCITT-FALSE: polynomial 0x1021, starting at 0xFFFF, most significant bit first. */
    fun crc16(data: ByteArray): Int {
        var crc = 0xFFFF
        for (byte in data) {
            crc = crc xor ((byte.toInt() and 0xFF) shl 8)
            repeat(8) { crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xFFFF else (crc shl 1) and 0xFFFF }
        }
        return crc
    }

    /** Bits read most significant first; reading past the end gives zeros and marks the stream overrun. */
    private class Bits(private val data: ByteArray, start: Int, private val end: Int) {
        private var position = start.toLong() * 8
        var overrun = false
            private set

        fun peek(count: Int): Long {
            var value = 0L
            for (i in 0 until count) {
                val bit = position + i
                val index = (bit ushr 3).toInt()
                val b = if (index < end) (data[index].toInt() shr (7 - (bit and 7).toInt())) and 1 else 0
                value = (value shl 1) or b.toLong()
            }
            return value
        }

        fun skip(count: Int) {
            position += count
            if (position > end.toLong() * 8) overrun = true
        }

        fun read(count: Int): Long = if (count == 0) 0L else peek(count).also { skip(count) }
    }

    /** The map's 16-symbol Huffman code, at most 8 bits a symbol, its lengths imported with runs as libchdr writes them. */
    private class Huffman(private val lookup: IntArray) {
        fun decode(bits: Bits): Int {
            val entry = lookup[bits.peek(MAX_BITS).toInt()]
            val length = entry and 0x1F
            bits.skip(if (length == 0) MAX_BITS else length)
            return entry shr 5
        }

        companion object {
            private const val CODES = 16
            const val MAX_BITS = 8

            fun import(bits: Bits): Huffman? {
                val lengths = IntArray(CODES)
                var node = 0
                while (node < CODES) {
                    val value = bits.read(4).toInt()
                    if (value != 1) { lengths[node++] = value; continue }
                    val repeated = bits.read(4).toInt()
                    if (repeated == 1) { lengths[node++] = 1; continue }
                    val count = bits.read(4).toInt() + 3
                    if (node + count > CODES) return null
                    repeat(count) { lengths[node++] = repeated }
                }
                if (bits.overrun || lengths.any { it > MAX_BITS }) return null
                // Canonical codes, longest first, as libchdr assigns them.
                val counts = IntArray(33)
                for (l in lengths) counts[l]++
                val firstCode = IntArray(33)
                var code = 0
                for (l in 32 downTo 1) {
                    val next = (code + counts[l]) shr 1
                    if (l != 1 && next * 2 != code + counts[l]) return null
                    firstCode[l] = code
                    code = next
                }
                val lookup = IntArray(1 shl MAX_BITS)
                for (symbol in 0 until CODES) {
                    val l = lengths[symbol]
                    if (l == 0) continue
                    val c = firstCode[l]++
                    val from = c shl (MAX_BITS - l)
                    val to = (c + 1) shl (MAX_BITS - l)
                    if (to > lookup.size) return null
                    for (i in from until to) lookup[i] = (symbol shl 5) or l
                }
                return Huffman(lookup)
            }
        }
    }

    private fun u32(b: ByteArray, at: Int): Long =
        ((b[at].toLong() and 0xFF) shl 24) or ((b[at + 1].toLong() and 0xFF) shl 16) or
            ((b[at + 2].toLong() and 0xFF) shl 8) or (b[at + 3].toLong() and 0xFF)

    private fun u48(b: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 0..5) v = (v shl 8) or (b[at + i].toLong() and 0xFF)
        return v
    }
}
