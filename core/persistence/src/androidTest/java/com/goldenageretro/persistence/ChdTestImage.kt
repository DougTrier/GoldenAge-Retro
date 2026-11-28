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
 * A small CHD version 5 CD image built for the scan tests (the JVM PcEngineCd1126Test builds the same one): two
 * tracks (150 audio frames, then a 300-frame MODE1 track with a 150-frame pregap), uncompressed hunks of 8 frames, and
 * a compressed hunk map as libchdr reads it: every symbol 4 bits.
 */
internal class ChdTestImage(val bytes: ByteArray, private val mapOffset: Int) {
    fun prefix(): ByteArray = bytes.copyOf(minOf(bytes.size, DiscImageReader.REQUIRED_PREFIX_BYTES))
    fun map(): ByteArray = bytes.copyOfRange(mapOffset, bytes.size)

    companion object {
        private const val FRAME = 2448
        private const val HUNK_FRAMES = 8

        fun pcEngineCd(mark: String, pregapStored: Boolean = true, audioFirst: Boolean = true): ByteArray =
            image(pregapStored, mark, audioFirst).bytes

        fun image(pregapStored: Boolean, mark: String, audioFirst: Boolean = true): ChdTestImage {
            val tracks = if (audioFirst) listOf("TRACK:1 TYPE:AUDIO SUBTYPE:NONE FRAMES:150 PREGAP:0 PGTYPE:MODE1 PGSUB:RW POSTGAP:0",
                "TRACK:2 TYPE:MODE1_RAW SUBTYPE:NONE FRAMES:300 PREGAP:150 PGTYPE:MODE1 PGSUB:RW POSTGAP:0")
            else listOf("TRACK:1 TYPE:MODE1_RAW SUBTYPE:NONE FRAMES:300 PREGAP:0 PGTYPE:MODE1 PGSUB:RW POSTGAP:0")
            val totalFrames = 456
            val hunks = totalFrames / HUNK_FRAMES
            val hunkBytes = HUNK_FRAMES * FRAME
            val meta = java.io.ByteArrayOutputStream()
            var metaAt = 124
            val entries = tracks.map { (it + "\u0000").toByteArray() }
            entries.forEachIndexed { i, text ->
                val next = if (i == entries.lastIndex) 0L else (metaAt + 16 + text.size).toLong()
                meta.write("CHT2".toByteArray()); meta.write(byteArrayOf(1, 0, (text.size shr 8).toByte(), text.size.toByte()))
                for (s in 7 downTo 0) meta.write((next shr (8 * s)).toInt())
                meta.write(text)
                metaAt += 16 + text.size
            }
            val dataStart = metaAt
            val data = ByteArray(hunks * hunkBytes)
            // Sector 1 of the data track: after the pregap when it is stored, else right after the padded audio track.
            val sectorFrame = if (pregapStored) 152 + 150 + 1 else 152 + 1
            mark.toByteArray(Charsets.ISO_8859_1).copyInto(data, sectorFrame * FRAME + 16 + 32)
            val mapOffset = dataStart + data.size
            val map = mapOf(hunks, hunkBytes, dataStart.toLong())
            val out = ByteArray(mapOffset + map.size)
            "MComprHD".toByteArray().copyInto(out, 0)
            put32(out, 8, 124); put32(out, 12, 5)
            "cdlz".toByteArray().copyInto(out, 16)
            put64(out, 32, data.size.toLong()); put64(out, 40, mapOffset.toLong()); put64(out, 48, 124)
            put32(out, 56, hunkBytes.toLong()); put32(out, 60, FRAME.toLong())
            meta.toByteArray().copyInto(out, 124)
            data.copyInto(out, dataStart)
            map.copyInto(out, mapOffset)
            return ChdTestImage(out, mapOffset)
        }

        /** Every hunk stored uncompressed (type 4), the Huffman code giving each of the 16 symbols 4 bits. */
        private fun mapOf(hunks: Int, hunkBytes: Int, first: Long): ByteArray {
            val bits = BitWriter()
            repeat(16) { bits.write(4, 4) }          // every symbol's length is 4
            repeat(hunks) { bits.write(4, 4) }       // each hunk's type: NONE
            repeat(hunks) { bits.write(0, 16) }      // each hunk's CRC
            val body = bits.bytes()
            val raw = ByteArray(hunks * 12)
            for (h in 0 until hunks) {
                val at = h * 12
                raw[at] = 4
                val length = hunkBytes.toLong()
                for (i in 0..2) raw[at + 1 + i] = (length shr (8 * (2 - i))).toByte()
                val offset = first + h.toLong() * hunkBytes
                for (i in 0..5) raw[at + 4 + i] = (offset shr (8 * (5 - i))).toByte()
            }
            val crc = ChdMap.crc16(raw)
            val header = ByteArray(16)
            put32(header, 0, body.size.toLong())
            for (i in 0..5) header[4 + i] = (first shr (8 * (5 - i))).toByte()
            header[10] = (crc shr 8).toByte(); header[11] = crc.toByte()
            header[12] = 24; header[13] = 16; header[14] = 16
            return header + body
        }

        private fun put32(b: ByteArray, at: Int, v: Long) { for (i in 0..3) b[at + i] = (v shr (8 * (3 - i))).toByte() }
        private fun put64(b: ByteArray, at: Int, v: Long) { for (i in 0..7) b[at + i] = (v shr (8 * (7 - i))).toByte() }
    }

    private class BitWriter {
        private val out = java.io.ByteArrayOutputStream()
        private var current = 0
        private var count = 0
        fun write(value: Int, bits: Int) {
            for (i in bits - 1 downTo 0) {
                current = (current shl 1) or ((value shr i) and 1)
                if (++count == 8) { out.write(current); current = 0; count = 0 }
            }
        }
        fun bytes(): ByteArray { if (count > 0) { out.write(current shl (8 - count)); current = 0; count = 0 }; return out.toByteArray() }
    }
}
