/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.keys

import java.io.InputStream
import java.security.MessageDigest

/**
 * The hash RetroAchievements identifies a cartridge game by (INV-802), as its own game-identification page describes
 * (docs.retroachievements.org, developer docs, Game Identification): the whole file for most consoles; the file
 * without its header for NES and Famicom Disk ("NES\x1a", "FDS\x1a": 16 bytes), Atari 7800 ("\x01ATARI7800": 128),
 * Atari Lynx ("LYNX\0": 64), SNES (512 bytes when the size is 512 more than a multiple of 8 KiB) and PC Engine (512
 * when it is 512 more than a multiple of 128 KiB); a Nintendo 64 file in its big-endian (.z64) byte order, whatever
 * order it is stored in; a DS game's header, ARM9 and ARM7 code and icon block; an arcade game's file name without its
 * extension. A file larger than [MAX_BYTES], cut short or not in its console's form gives null, so the game is matched
 * by title rather than by a wrong hash. Files are only read.
 */
internal object RaHash {
    /** The largest cartridge file hashed: a 64 MiB Nintendo 64 game is the largest cartridge RetroAchievements lists. */
    const val MAX_BYTES = 64L * 1024 * 1024
    private const val NDS_PART_MAX = 16 * 1024 * 1024
    const val ARCADE = 27

    private val WHOLE = setOf(1, 4, 5, 6, 10, 11, 14, 15, 17, 25, 28, 33, 53)
    private const val N64 = 2
    private const val SNES = 3
    private const val NES = 7
    private const val PC_ENGINE = 8
    private const val LYNX = 13
    private const val NDS = 18
    private const val ATARI_7800 = 51
    private const val FDS = 81

    /** Whether RetroAchievements identifies [console]'s games by a hash this reader computes. */
    fun supports(console: Int): Boolean =
        console in WHOLE || console in setOf(N64, SNES, NES, PC_ENGINE, LYNX, NDS, ATARI_7800, FDS, ARCADE)

    /** Saturn and Sega CD: RetroAchievements hashes a disc's first 512 bytes of its first data sector. */
    val BOOT_SECTOR_CONSOLES = setOf(9, 39)

    /** A Saturn or Sega CD disc's hash from the start of its image ([prefix] of a file of [size]), or null. */
    fun bootSector(prefix: ByteArray, size: Long): String? =
        com.goldenageretro.persistence.DiscGameCodes.bootSector(prefix, size)?.let { hex(md5().digest(it)) }

    /** At most [count] bytes from the start of [input], fewer at its end (Android 11 has no readNBytes). */
    fun prefix(input: InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var total = 0
        while (total < count) {
            val n = input.read(buffer, total, count - total)
            if (n < 0) break
            total += n
        }
        return buffer.copyOf(total)
    }

    /** An arcade game's hash: the MD5 of its file name without the extension, as written (case kept). */
    fun arcade(fileName: String): String = hex(md5().apply { update(fileName.substringBeforeLast('.').toByteArray(Charsets.UTF_8)) }.digest())

    /**
     * [console]'s hash of a file of [size] bytes. [open] opens the file from its start and may be called more than once
     * (a DS game's parts are read in RetroAchievements' order). Null when the console has no such hash, the file is
     * too large, cut short or not in the console's form.
     */
    fun of(console: Int, size: Long, open: () -> InputStream?): String? {
        if (size <= 0 || size > MAX_BYTES || !supports(console) || console == ARCADE) return null
        return when (console) {
            NDS -> nds(size, open)
            else -> open()?.use { stream(console, size, it) }
        }
    }

    private fun stream(console: Int, size: Long, input: InputStream): String? {
        val digest = md5()
        val head = ByteArray(minOf(size, 128L).toInt())
        if (!readFully(input, head, head.size)) return null
        var skip = when (console) {
            NES -> if (starts(head, byteArrayOf(0x4E, 0x45, 0x53, 0x1A))) 16 else 0
            FDS -> if (starts(head, byteArrayOf(0x46, 0x44, 0x53, 0x1A))) 16 else 0
            ATARI_7800 -> if (starts(head, byteArrayOf(0x01) + "ATARI7800".toByteArray(Charsets.US_ASCII))) 128 else 0
            LYNX -> if (starts(head, "LYNX".toByteArray(Charsets.US_ASCII) + byteArrayOf(0))) 64 else 0
            SNES -> if (size % 8192 == 512L) 512 else 0
            PC_ENGINE -> if (size % 131072 == 512L) 512 else 0
            else -> 0
        }
        val order = if (console == N64) n64Order(head) ?: return null else Order.AS_IS
        // The bytes after the header, in RetroAchievements' order. The first 128 are already read.
        var total = 0L
        fun take(bytes: ByteArray, count: Int) {
            var from = 0
            if (skip > 0) { val dropped = minOf(skip, count); skip -= dropped; from = dropped }
            if (from < count) { order.apply(bytes, from, count); digest.update(bytes, from, count - from) }
            total += count
        }
        take(head, head.size)
        // Chunks a multiple of 4 bytes long keep a Nintendo 64 word inside one chunk.
        val chunk = ByteArray(64 * 1024)
        while (total < size) {
            val want = minOf(chunk.size.toLong(), size - total).toInt()
            if (!readFully(input, chunk, want)) return null
            take(chunk, want)
        }
        if (input.read() != -1) return null
        return hex(digest.digest())
    }

    /** RetroAchievements' DS hash: the 0x160-byte header, then the ARM9 code, the ARM7 code and the 0xA00-byte icon block. */
    private fun nds(size: Long, open: () -> InputStream?): String? {
        val header = ByteArray(0x160)
        if (open()?.use { readFully(it, header, header.size) } != true) return null
        fun word(at: Int) = (header[at].toLong() and 0xFF) or ((header[at + 1].toLong() and 0xFF) shl 8) or
            ((header[at + 2].toLong() and 0xFF) shl 16) or ((header[at + 3].toLong() and 0xFF) shl 24)
        val parts = listOf(word(0x20) to word(0x2C), word(0x30) to word(0x3C), word(0x68) to 0xA00L)
        if (parts.any { (offset, length) -> length < 0 || length > NDS_PART_MAX || offset < 0 || offset + length > size }) return null
        val digest = md5().apply { update(header) }
        for ((offset, length) in parts) {
            val part = ByteArray(length.toInt())
            val read = open()?.use { skipFully(it, offset) && readFully(it, part, part.size) } ?: return null
            if (!read) return null
            digest.update(part)
        }
        return hex(digest.digest())
    }

    /** How a Nintendo 64 file's bytes are stored, read from its first word (0x80371240 in big-endian order). */
    private enum class Order {
        AS_IS, SWAP_PAIRS, REVERSE_WORDS;

        fun apply(bytes: ByteArray, from: Int, to: Int) {
            when (this) {
                AS_IS -> Unit
                SWAP_PAIRS -> { var i = from; while (i + 1 < to) { val b = bytes[i]; bytes[i] = bytes[i + 1]; bytes[i + 1] = b; i += 2 } }
                REVERSE_WORDS -> {
                    var i = from
                    while (i + 3 < to) {
                        var b = bytes[i]; bytes[i] = bytes[i + 3]; bytes[i + 3] = b
                        b = bytes[i + 1]; bytes[i + 1] = bytes[i + 2]; bytes[i + 2] = b
                        i += 4
                    }
                }
            }
        }
    }

    private fun n64Order(head: ByteArray): Order? = when {
        head.size < 4 -> null
        starts(head, bytes(0x80, 0x37, 0x12, 0x40)) -> Order.AS_IS
        starts(head, bytes(0x37, 0x80, 0x40, 0x12)) -> Order.SWAP_PAIRS
        starts(head, bytes(0x40, 0x12, 0x37, 0x80)) -> Order.REVERSE_WORDS
        else -> null
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun starts(head: ByteArray, prefix: ByteArray) =
        head.size >= prefix.size && prefix.indices.all { head[it] == prefix[it] }

    private fun readFully(input: InputStream, into: ByteArray, count: Int): Boolean {
        var done = 0
        while (done < count) {
            val n = input.read(into, done, count - done)
            if (n < 0) return false
            done += n
        }
        return true
    }

    private fun skipFully(input: InputStream, count: Long): Boolean {
        var left = count
        val scratch = ByteArray(8192)
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped > 0) { left -= skipped; continue }
            val n = input.read(scratch, 0, minOf(scratch.size.toLong(), left).toInt())
            if (n < 0) return false
            left -= n
        }
        return true
    }

    private fun md5() = MessageDigest.getInstance("MD5")

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}
