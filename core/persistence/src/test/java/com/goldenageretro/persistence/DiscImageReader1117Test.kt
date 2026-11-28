/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.AutomaticClassification.ValidatedEvidence.Status
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Deflater
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * IMP-32.19 (INV-785): disc images identified by what is inside them. Doug's own discs (read only, when this machine
 * has them): his Saturn and PlayStation CHDs of one game share a name and a suffix and are told apart by their
 * contents; his Dreamcast CHD is a GD-ROM. Synthetic images check every refusal: nothing is trusted past what was read.
 */
class DiscImageReader1117Test {
    private fun prefix(file: File): Pair<ByteArray, Long> {
        val bytes = file.inputStream().use { it.readNBytes(DiscImageReader.REQUIRED_PREFIX_BYTES) }
        return bytes to file.length()
    }

    private fun real(key: String): Pair<ByteArray, Long> = prefix(PrivateDiscs.file(key))

    @Test fun dougsSaturnDiscIsSaturn() {
        val (bytes, size) = real("saturnChd")
        val evidence = DiscImageReader.readChd(bytes, size)
        assertEquals(Status.Validated, evidence.status)
        assertEquals(listOf("saturn"), evidence.platformIds)
    }

    @Test fun dougsPlayStationDiscIsPlayStationOrPlayStation2() {
        // Its SYSTEM.CNF lies near the end of the disc, past what is read, so PlayStation 2 cannot be ruled out.
        val (bytes, size) = real("psxChd")
        val evidence = DiscImageReader.readChd(bytes, size)
        assertEquals(Status.Validated, evidence.status)
        assertEquals(listOf("playstation", "playstation-2"), evidence.platformIds)
    }

    @Test fun dougsDreamcastDiscIsAGdRom() {
        val (bytes, size) = real("dreamcastChd")
        assertEquals(listOf("dreamcast", "naomi"), DiscImageReader.readChd(bytes, size).platformIds)
    }

    /** A minimal CHD v5 prefix: header, one CHT2 track entry, one cdzl hunk of [frames] sectors made from [sector0]. */
    private fun chd(sector0: ByteArray, mode: String = "MODE1_RAW", frames: Int = 8, baseLengthOverride: Int? = null): ByteArray {
        val out = ByteArrayOutputStream()
        val header = ByteArray(124)
        "MComprHD".toByteArray(Charsets.ISO_8859_1).copyInto(header, 0)
        put32(header, 8, 124); put32(header, 12, 5)
        "cdzl".toByteArray(Charsets.ISO_8859_1).copyInto(header, 16)
        put32(header, 48 + 4, 124) // metaoffset (low word)
        put32(header, 56, frames * 2448); put32(header, 60, 2448)
        out.write(header)
        val text = "TRACK:1 TYPE:$mode SUBTYPE:NONE FRAMES:100 PREGAP:0 PGTYPE:MODE1 PGSUB:NONE POSTGAP:0".toByteArray() + byteArrayOf(0)
        val meta = ByteArray(16)
        "CHT2".toByteArray(Charsets.ISO_8859_1).copyInto(meta, 0)
        put32(meta, 4, text.size)
        out.write(meta); out.write(text)
        val sectors = ByteArray(frames * 2352)
        val user = if (mode.startsWith("MODE2")) 24 else 16
        sector0.copyInto(sectors, user)
        val base = deflate(sectors)
        val bitmap = ByteArray((frames + 7) / 8)
        out.write(bitmap)
        val length = baseLengthOverride ?: base.size
        out.write(byteArrayOf((length ushr 8).toByte(), length.toByte()))
        out.write(base)
        out.write(deflate(ByteArray(frames * 96)))
        return out.toByteArray()
    }

    private fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater(9, true)
        deflater.setInput(data); deflater.finish()
        val buffer = ByteArray(data.size + 1024)
        val n = deflater.deflate(buffer); deflater.end()
        return buffer.copyOf(n)
    }

    private fun put32(b: ByteArray, at: Int, v: Int) { for (i in 0 until 4) b[at + i] = (v ushr (24 - 8 * i)).toByte() }

    private fun mark(text: String) = text.toByteArray(Charsets.ISO_8859_1)

    @Test fun aSyntheticSaturnAndSegaCdAndThreeDoAreToldApart() {
        assertEquals(listOf("saturn"), DiscImageReader.readChd(chd(mark("SEGA SEGASATURN ")), 1L shl 20).platformIds)
        assertEquals(listOf("sega-cd"), DiscImageReader.readChd(chd(mark("SEGADISCSYSTEM  ")), 1L shl 20).platformIds)
        val opera = byteArrayOf(1, 0x5A, 0x5A, 0x5A, 0x5A, 0x5A, 1)
        assertEquals(listOf("3do"), DiscImageReader.readChd(chd(opera), 1L shl 20).platformIds)
    }

    @Test fun aDiscWithNoMarkGivesNoEvidence() {
        assertEquals(Status.Deferred, DiscImageReader.readChd(chd(mark("NOTHING HERE")), 1L shl 20).status)
    }

    /** libchdr #118: a base length from the file larger than what was read must refuse, not overrun. */
    @Test fun aLengthPastTheReadBytesIsRefusedNotTrusted() {
        val image = chd(mark("SEGA SEGASATURN "), baseLengthOverride = 60_000)
        assertEquals(Status.Deferred, DiscImageReader.readChd(image, 1L shl 20).status)
        // Cut anywhere: never an exception, never a platform the bytes do not show.
        val whole = chd(mark("SEGA SEGASATURN "))
        for (cut in listOf(10, 124, 130, 200, whole.size / 2, whole.size - 1)) {
            val evidence = DiscImageReader.readChd(whole.copyOf(cut), whole.size.toLong())
            assertEquals("cut at $cut", true, evidence.platformIds.isEmpty() || evidence.platformIds == listOf("saturn"))
        }
    }

    /** INV-789: not a CHD gives no evidence, so a psx folder's .chd still takes the folder's system. */
    @Test fun notACompressedDiscGivesNoEvidence() {
        assertEquals(Status.Deferred, DiscImageReader.readChd(ByteArray(200), 200).status)
    }

    @Test fun isoMarksAreRead() {
        val gamecube = ByteArray(DiscImageReader.REQUIRED_PREFIX_BYTES)
        byteArrayOf(0xC2.toByte(), 0x33, 0x9F.toByte(), 0x3D).copyInto(gamecube, 0x1C)
        assertEquals(listOf("gamecube"), DiscImageReader.readIso(gamecube, gamecube.size.toLong()).platformIds)
        val psp = ByteArray(DiscImageReader.REQUIRED_PREFIX_BYTES)
        mark("\u0001CD001").copyInto(psp, 16 * 2048)
        mark("PSP GAME").copyInto(psp, 16 * 2048 + 8)
        assertEquals(listOf("psp"), DiscImageReader.readIso(psp, psp.size.toLong()).platformIds)
        assertEquals(Status.Deferred, DiscImageReader.readIso(ByteArray(4096), 4096).status)
    }

    /** INV-791: a cue sheet's first data track, read by its mode; data after audio (PC Engine CD) is not read. */
    @Test fun aCueSheetsFirstDataTrackIsReadByItsMode1121() {
        fun raw(user: Int, mark: String) = ByteArray(2352 * 20).also { mark(mark).copyInto(it, user) }
        assertEquals(listOf("saturn"), DiscImageReader.readTrack(raw(16, "SEGA SEGASATURN "), "MODE1/2352").platformIds)
        assertEquals(listOf("sega-cd"), DiscImageReader.readTrack(mark("SEGADISCSYSTEM  ") + ByteArray(4096), "MODE1/2048").platformIds)
        assertEquals(Status.Deferred, DiscImageReader.readTrack(raw(16, "SEGA SEGASATURN "), "AUDIO").status)
        assertEquals(Status.Deferred, DiscImageReader.readTrack(ByteArray(100), "MODE1/2352").status)
        fun sheet(text: String) = (DescriptorSyntaxReader.read("a.cue", text.toByteArray()) as DescriptorSyntaxReadResult.Parsed).syntax
        val saturn = sheet("FILE \"a.bin\" BINARY\nTRACK 01 MODE1/2352\nINDEX 01 00:00:00\nTRACK 02 AUDIO\nINDEX 01 10:00:00\n")
        assertEquals(1, DiscImageReader.firstDataTrack(saturn)?.number)
        // PC Engine CD: audio first, data later in the same file, so nothing is read for it.
        val pce = sheet("FILE \"a.bin\" BINARY\nTRACK 01 AUDIO\nINDEX 01 00:00:00\nTRACK 02 MODE1/2352\nINDEX 01 00:30:00\n")
        assertEquals(null, DiscImageReader.firstDataTrack(pce))
        // Its data in a file of its own, from that file's start, is read.
        val split = sheet("FILE \"1.bin\" BINARY\nTRACK 01 AUDIO\nINDEX 01 00:00:00\nFILE \"2.bin\" BINARY\nTRACK 02 MODE1/2352\nINDEX 01 00:00:00\n")
        assertEquals(1, DiscImageReader.firstDataTrack(split)?.memberOrdinal)
    }

    /**
     * INV-800: a Saturn disc's own product number, which Yaba Sanshiro 2 finds a game by. Doug's Saturn disc gives
     * T-15906H, the code Yaba's own pinned shortcut for it carries.
     */
    @Test fun aSaturnDiscsProductNumberIsRead1124() {
        val (bytes, size) = real("saturnChd")
        assertEquals("T-15906H", DiscGameCodes.saturn(bytes, size))
    }

    @Test fun onlyAPlainSaturnNumberIsACode1124() {
        fun disc(code: String, mark: String = "SEGA SEGASATURN ") = chd((mark + "SEGA TP T-00    " + code).let { mark(it) })
        assertEquals("T-15906H", DiscGameCodes.saturn(disc("T-15906H  "), 1L shl 20))
        assertEquals("MK-81009", DiscGameCodes.saturn(disc("MK-81009  "), 1L shl 20))
        assertEquals("not a Saturn disc", null, DiscGameCodes.saturn(disc("T-15906H  ", "SEGADISCSYSTEM  "), 1L shl 20))
        assertEquals("not a plain number", null, DiscGameCodes.saturn(disc("t 1;rm *  "), 1L shl 20))
        assertEquals("cut short", null, DiscGameCodes.saturn(ByteArray(100), 100))
    }

    @Test fun lzmaDecodesARealCdlzHunk() {
        // Doug's Saturn disc stores its sectors with LZMA (cdlz): the first sector's mark is only readable if LZMA works.
        val (bytes, size) = real("saturnChd")
        assertEquals("cdlz", String(bytes, 16, 4, Charsets.ISO_8859_1))
        assertEquals(listOf("saturn"), DiscImageReader.readChd(bytes, size).platformIds)
    }
}
