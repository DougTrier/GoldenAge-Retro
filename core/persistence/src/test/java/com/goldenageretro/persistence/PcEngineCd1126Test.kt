/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * INV-804: a PC Engine CD, whose data track follows audio, is told by its boot sector ("PC Engine CD-ROM SYSTEM" at
 * byte 32 of the data track's sector 1): in a cue sheet's single file at the track's INDEX 01, and in a CHD through its
 * hunk map, read only where the track lies.
 */
class PcEngineCd1126Test {
    private val mark = "PC Engine CD-ROM SYSTEM"

    private fun cue(text: String) =
        (DescriptorSyntaxReader.read("game.cue", text.toByteArray()) as DescriptorSyntaxReadResult.Parsed).syntax

    @Test fun aSingleFileSheetsDataTrackIsReadWhereItStarts1126() {
        val syntax = cue("FILE \"game.bin\" BINARY\n TRACK 01 AUDIO\n  INDEX 01 00:00:00\n TRACK 02 MODE1/2352\n" +
            "  INDEX 00 00:30:00\n  INDEX 01 00:32:00\n")
        val (track, offset) = DiscImageReader.dataTrack(syntax)!!
        assertEquals("MODE1/2352", track.mode)
        assertEquals("INDEX 01 at 32 seconds of 75 frames, 2352 bytes each", 32L * 75 * 2352, offset)
        assertNull("only a track at its file's start counts as the first-sector read", DiscImageReader.firstDataTrack(syntax))
        val data = ByteArray(2 * 2352).also { mark.toByteArray().copyInto(it, 2352 + 16 + 32) }
        assertEquals(listOf("pc-engine-cd"), DiscImageReader.readTrack(data, "MODE1/2352").platformIds)
        val plain = ByteArray(2 * 2352)
        assertEquals(AutomaticClassification.ValidatedEvidence.Status.Deferred, DiscImageReader.readTrack(plain, "MODE1/2352").status)
    }

    @Test fun aSplitSheetsDataTrackIsItsOwnFileAndAFarTrackIsNotRead1126() {
        val split = cue("FILE \"t1.bin\" BINARY\n TRACK 01 AUDIO\n  INDEX 01 00:00:00\nFILE \"t2.bin\" BINARY\n" +
            " TRACK 02 MODE1/2352\n  INDEX 01 00:00:00\n")
        assertEquals(0L, DiscImageReader.dataTrack(split)!!.second)
        val far = cue("FILE \"game.bin\" BINARY\n TRACK 01 AUDIO\n  INDEX 01 00:00:00\n TRACK 02 MODE1/2352\n  INDEX 01 08:00:00\n")
        assertNull("past 64 MiB into the file nothing is read", DiscImageReader.dataTrack(far))
        val mixed = cue("FILE \"game.bin\" BINARY\n TRACK 01 AUDIO\n  INDEX 01 00:00:00\n TRACK 02 MODE1/2048\n  INDEX 01 00:02:00\n")
        assertNull("a cooked track after audio in one file has no single sector size", DiscImageReader.dataTrack(mixed))
    }

    @Test fun aChdPcEngineCdIsReadThroughItsMap1126() {
        for (stored in listOf(true, false)) {
            val image = ChdImage.pcEngineCd(pregapStored = stored, mark = mark)
            val plan = DiscImageReader.chdTrackPlan(image.prefix(), image.bytes.size.toLong())
            assertNotNull(plan)
            assertEquals("the first data hunk follows the audio track, padded to 4 frames", listOf(153L, 303L), plan!!.sectorFrames)
            val reads = DiscImageReader.chdTrackHunks(plan, image.map(), image.bytes.size.toLong())!!
            val hunks = reads.associate { it.index to image.bytes.copyOfRange(it.offset.toInt(), it.offset.toInt() + it.length) }
            assertEquals("pregap stored: $stored", listOf("pc-engine-cd"), DiscImageReader.readChdTrack(plan, reads, hunks).platformIds)
            assertEquals("the prefix alone gives no evidence", AutomaticClassification.ValidatedEvidence.Status.Deferred,
                DiscImageReader.readChd(image.prefix(), image.bytes.size.toLong()).status)
        }
    }

    @Test fun aChdWithoutTheMarkOrWithADamagedMapGivesNoEvidence1126() {
        val plain = ChdImage.pcEngineCd(pregapStored = true, mark = "NOT A PC ENGINE DISC!!!")
        val plan = DiscImageReader.chdTrackPlan(plain.prefix(), plain.bytes.size.toLong())!!
        val reads = DiscImageReader.chdTrackHunks(plan, plain.map(), plain.bytes.size.toLong())!!
        val hunks = reads.associate { it.index to plain.bytes.copyOfRange(it.offset.toInt(), it.offset.toInt() + it.length) }
        assertEquals(AutomaticClassification.ValidatedEvidence.Status.Deferred, DiscImageReader.readChdTrack(plan, reads, hunks).status)
        val damaged = ChdImage.pcEngineCd(pregapStored = true, mark = mark).map().also { it[16 + 12] = (it[16 + 12].toInt() xor 0x80).toByte() } // a bit inside the hunks' types
        assertNull("a map whose CRC fails is not trusted", DiscImageReader.chdTrackHunks(plan, damaged, plain.bytes.size.toLong()))
        assertNull("a data-first disc needs no plan", DiscImageReader.chdTrackPlan(ChdImage.pcEngineCd(true, mark, audioFirst = false).prefix(), 1 shl 20))
    }
}

/**
 * A small CHD version 5 CD image built for tests: two tracks (150 audio frames, then a 300-frame MODE1 track with a
 * 150-frame pregap), uncompressed hunks of 8 frames, and a compressed hunk map as libchdr reads it: every symbol 4 bits.
 */
internal class ChdImage(val bytes: ByteArray, private val mapOffset: Int) {
    fun prefix(): ByteArray = bytes.copyOf(minOf(bytes.size, DiscImageReader.REQUIRED_PREFIX_BYTES))
    fun map(): ByteArray = bytes.copyOfRange(mapOffset, bytes.size)

    companion object {
        private const val FRAME = 2448
        private const val HUNK_FRAMES = 8

        fun pcEngineCd(pregapStored: Boolean, mark: String, audioFirst: Boolean = true): ChdImage {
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
            return ChdImage(out, mapOffset)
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
