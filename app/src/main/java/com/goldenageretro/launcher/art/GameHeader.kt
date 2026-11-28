/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

/**
 * A game's own code, read from a few bytes of its file (IMP-32.16, baseline 1057, INV-651): the code every copy of that
 * game carries whatever the file is called, so a whole disc is never read to recognise it. [code] is upper-case letters
 * and digits only; [revision] is the header's version number where the format keeps one (0 is the first release);
 * [disc] counts from 1 where the format keeps one.
 */
internal data class HeaderId(val code: String, val revision: Int = 0, val disc: Int = 1)

/**
 * The header readers, one per file layout, each from its published description (sources in baseline 1057). [read] gives
 * up to `length` bytes at `offset`, fewer at the end of the file, or null when the file cannot be read. Nothing is
 * decompressed or decrypted: a layout whose code is hidden that way (an encrypted CIA, a 7z or CHD archive, a CSO) is
 * not recognised here and falls back to the checksum or the name.
 */
internal object GameHeader {
    fun interface Reader { fun read(offset: Long, length: Int): ByteArray? }

    fun of(platformId: String, fileName: String, reader: Reader): HeaderId? {
        val extension = fileName.substringAfterLast('.', "").lowercase()
        return try {
            when (platformId) {
                "nintendo-3ds" -> threeDs(extension, reader)
                "gamecube", "wii" -> nintendoDisc(extension, reader)
                "nintendo-64" -> n64(reader)
                "nintendo-ds" -> if (extension == "nds") ds(reader) else null
                "playstation" -> if (extension == "pbp") pbp(reader) else null
                "psp" -> if (extension == "iso") psp(reader) else null
                "saturn" -> if (extension in setOf("bin", "img", "iso")) saturn(reader) else null
                else -> null
            }
        } catch (_: IndexOutOfBoundsException) { null } catch (_: IllegalArgumentException) { null }
    }

    /**
     * A code written in the file's name (INV-652): "(CTR-P-AYME)", "[GALE01]", "SLUS_005.94", "ULUS-10041", "T-4305G".
     * It reads the many files named by their code, and the ones whose header is encrypted (a retail CIA).
     */
    fun fromName(platformId: String, fileName: String): HeaderId? {
        val name = fileName.uppercase()
        val found = when (platformId) {
            "gamecube", "wii" -> NINTENDO.find(name)?.groupValues?.get(1) ?: DISC_ID.find(name)?.groupValues?.get(1)
            "nintendo-3ds", "nintendo-ds", "nintendo-64", "gameboy", "gameboy-color", "gameboy-advance" ->
                NINTENDO.find(name)?.groupValues?.get(1)
            "playstation", "playstation-2", "playstation-3", "psp", "ps-vita" ->
                SONY.find(name)?.let { it.groupValues[1] + it.groupValues[2] + it.groupValues[3] }
            "saturn" -> SATURN.find(name)?.value
            else -> null
        }
        return found?.let(::code)?.let { HeaderId(it) }
    }

    private val NINTENDO = Regex("\\b(?:CTR|KTR|NTR|TWL|AGB|DMG|CGB|RVL|DOL|NUS)-(?:[A-Z0-9]{1,3}-)?([A-Z0-9]{4})\\b")
    private val DISC_ID = Regex("\\[([A-Z0-9]{4})[A-Z0-9]{2}]")
    private val SONY = Regex("\\b([A-Z]{4})[-_ ]?(\\d{3})\\.?(\\d{2})\\b")
    private val SATURN = Regex("\\b(?:T-\\d{4,5}[A-Z]?|MK-\\d{5,6}|GS-\\d{4})\\b")

    /** 3dbrew NCSD/NCCH/CIA: the product code at 0x150 of the game's NCCH header, behind the 'NCCH' magic at 0x100. */
    private fun threeDs(extension: String, reader: Reader): HeaderId? {
        val ncch: Long = when (extension) {
            "3ds", "cci" -> {
                val head = reader.read(0x100, 0x28) ?: return null
                if (ascii(head, 0, 4) != "NCSD") return null
                le32(head, 0x20) * MEDIA_UNIT // partition 0's offset, in media units, at 0x120
            }
            "cxi" -> 0L
            "cia" -> {
                val head = reader.read(0, 0x20) ?: return null
                var at = align64(le32(head, 0)) // archive header, usually 0x2020
                at = align64(at + le32(head, 0x08)) // certificate chain
                at = align64(at + le32(head, 0x0C)) // ticket
                align64(at + le32(head, 0x10)) // title metadata; the first content follows
            }
            else -> return null
        }
        val header = reader.read(ncch + 0x100, 0x60) ?: return null
        if (ascii(header, 0, 4) != "NCCH") return null // an encrypted CIA's content shows no magic
        val product = ascii(header, 0x50, 0x10).trim() // "CTR-P-ANDE"
        return product.substringAfterLast('-').let(::code)?.takeIf { it.length == 4 }?.let { HeaderId(it) }
    }

    /** GameCube/Wii disc header: game code at 0, disc number at 6, version at 7; WIA/RVZ keep it at 0x58 uncompressed. */
    private fun nintendoDisc(extension: String, reader: Reader): HeaderId? {
        val start = if (extension == "rvz" || extension == "wia") {
            val magic = reader.read(0, 4) ?: return null
            if (ascii(magic, 0, 3) != "RVZ" && ascii(magic, 0, 3) != "WIA") return null
            WIA_DISC_HEADER
        } else 0L
        val head = reader.read(start, 8) ?: return null
        if (head.size < 8) return null
        val id = code(ascii(head, 0, 4)) ?: return null
        return HeaderId(id, revision = head[7].toInt() and 0xFF, disc = (head[6].toInt() and 0xFF) + 1).takeIf { id.length == 4 }
    }

    /**
     * N64 (n64brew ROM Header): the game code at 0x3B and the version at 0x3F of the big-endian image. A byte-swapped
     * (.v64) or little-endian (.n64) dump is put back in order first; the first word tells which, and anything else is
     * read as big-endian, since homebrew may use other values there.
     */
    private fun n64(reader: Reader): HeaderId? {
        val raw = reader.read(0, 0x40) ?: return null
        if (raw.size < 0x40) return null
        val head = when (be32(raw, 0)) {
            0x37804012L -> ByteArray(raw.size) { raw[it xor 1] }
            0x40123780L -> ByteArray(raw.size) { raw[(it and 3.inv()) + 3 - (it and 3)] }
            else -> raw
        }
        val id = code(ascii(head, 0x3B, 4))?.takeIf { it.length == 4 } ?: return null
        return HeaderId(id, revision = head[0x3F].toInt() and 0xFF)
    }

    /** Nintendo DS cartridge header: the game code at 0x0C, the version at 0x1E. */
    private fun ds(reader: Reader): HeaderId? {
        val head = reader.read(0, 0x20) ?: return null
        val id = code(ascii(head, 0x0C, 4))?.takeIf { it.length == 4 } ?: return null
        return HeaderId(id, revision = head[0x1E].toInt() and 0xFF)
    }

    /** PlayStation PBP (PSP eboot of a PS1 game): its PARAM.SFO, at the offset in 0x08, names the disc ID. */
    private fun pbp(reader: Reader): HeaderId? {
        val head = reader.read(0, 0x0C) ?: return null
        if (head.size < 0x0C || ascii(head, 1, 3) != "PBP") return null
        return sfo(reader, le32(head, 0x08), "DISC_ID")?.let(::code)?.let { HeaderId(it) }
    }

    /** PSP ISO: UMD_DATA.BIN in the root directory starts with the disc ID ("ULUS-10041|..."). */
    private fun psp(reader: Reader): HeaderId? {
        val file = Iso9660.find(reader, "UMD_DATA.BIN") ?: return null
        val data = reader.read(file, 0x20) ?: return null
        return code(ascii(data, 0, data.size).substringBefore('|'))?.let { HeaderId(it) }
    }

    /** Saturn system area: "SEGA SEGASATURN " then the product number at 0x20, at the start or after a raw sector's 16 bytes. */
    private fun saturn(reader: Reader): HeaderId? {
        for (start in longArrayOf(0L, 16L)) {
            val head = reader.read(start, 0x30) ?: return null
            if (head.size >= 0x30 && ascii(head, 0, 15) == "SEGA SEGASATURN") {
                return code(ascii(head, 0x20, 10).trim())?.let { HeaderId(it) }
            }
        }
        return null
    }

    /** A PARAM.SFO string entry by key (little-endian table: key table at 0x08, data table at 0x0C, count at 0x10). */
    private fun sfo(reader: Reader, at: Long, key: String): String? {
        val head = reader.read(at, 0x14) ?: return null
        if (head.size < 0x14 || ascii(head, 1, 3) != "PSF") return null
        val keys = le32(head, 0x08)
        val data = le32(head, 0x0C)
        val count = le32(head, 0x10).toInt().coerceIn(0, MAX_SFO_ENTRIES)
        val table = reader.read(at + 0x14, count * 16) ?: return null
        for (i in 0 until count) {
            if (table.size < i * 16 + 16) return null
            val keyOffset = le16(table, i * 16)
            val length = le32(table, i * 16 + 4).toInt().coerceIn(0, MAX_SFO_VALUE)
            val dataOffset = le32(table, i * 16 + 12)
            val name = reader.read(at + keys + keyOffset, key.length + 1) ?: continue
            if (ascii(name, 0, name.size).substringBefore('\u0000') != key) continue
            val value = reader.read(at + data + dataOffset, length) ?: return null
            return ascii(value, 0, value.size).substringBefore('\u0000')
        }
        return null
    }

    private fun code(text: String): String? = text.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }.takeIf { it.isNotEmpty() }

    internal fun ascii(bytes: ByteArray, at: Int, length: Int): String {
        val end = minOf(bytes.size, at + length)
        if (at >= end) return ""
        return String(bytes, at, end - at, Charsets.ISO_8859_1)
    }

    internal fun le16(b: ByteArray, at: Int): Long = (b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8)
    internal fun le32(b: ByteArray, at: Int): Long = le16(b, at) or (le16(b, at + 2) shl 16)
    private fun be32(b: ByteArray, at: Int): Long =
        ((b[at].toLong() and 0xFF) shl 24) or ((b[at + 1].toLong() and 0xFF) shl 16) or
            ((b[at + 2].toLong() and 0xFF) shl 8) or (b[at + 3].toLong() and 0xFF)
    private fun align64(value: Long) = (value + 63) and 63L.inv()

    private const val MEDIA_UNIT = 0x200L
    private const val WIA_DISC_HEADER = 0x58L
    private const val MAX_SFO_ENTRIES = 64
    private const val MAX_SFO_VALUE = 256
}

/** The smallest part of ISO 9660 needed: one file in the root directory, by name, from the primary volume descriptor. */
internal object Iso9660 {
    private const val SECTOR = 2048L

    /** The byte offset of [name] in the root directory, or null. */
    fun find(reader: GameHeader.Reader, name: String): Long? {
        val pvd = reader.read(16 * SECTOR, 0xA0 + 34) ?: return null
        if (pvd.size < 0xA0 + 34 || pvd[0].toInt() != 1 || GameHeader.ascii(pvd, 1, 5) != "CD001") return null
        val rootLba = GameHeader.le32(pvd, 0x9C + 2)
        val rootSize = GameHeader.le32(pvd, 0x9C + 10).coerceIn(0, 64 * SECTOR).toInt()
        val dir = reader.read(rootLba * SECTOR, rootSize) ?: return null
        var at = 0
        while (at < dir.size) {
            val length = dir[at].toInt() and 0xFF
            if (length == 0) { at = ((at / SECTOR.toInt()) + 1) * SECTOR.toInt(); continue }
            if (at + 33 > dir.size) return null
            val nameLength = dir[at + 32].toInt() and 0xFF
            val entry = GameHeader.ascii(dir, at + 33, nameLength).substringBefore(';')
            if (entry.equals(name, ignoreCase = true)) return GameHeader.le32(dir, at + 2) * SECTOR
            at += length
        }
        return null
    }
}
