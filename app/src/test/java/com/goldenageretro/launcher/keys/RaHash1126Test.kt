/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.keys

import java.io.ByteArrayInputStream
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-802: a cartridge game is matched by the hash RetroAchievements gives it, not the raw file's MD5 (Doug's
 * "007 - GoldenEye (USA).n64" on the Thor showed "RetroAchievements does not know this game", matched by title only).
 */
class RaHash1126Test {
    private fun md5(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    private fun hash(console: Int, bytes: ByteArray) = RaHash.of(console, bytes.size.toLong()) { ByteArrayInputStream(bytes) }
    private fun body(size: Int, seed: Int = 7) = ByteArray(size) { ((it * 31 + seed) and 0xFF).toByte() }

    /** A big-endian Nintendo 64 image: the first word is 0x80371240. */
    private fun z64(size: Int) = body(size).also { it[0] = 0x80.toByte(); it[1] = 0x37; it[2] = 0x12; it[3] = 0x40 }

    @Test fun nintendo64HashesTheBigEndianOrderWhateverTheFileIsStoredIn1126() {
        val z = z64(256 * 1024 + 4)
        val v = ByteArray(z.size) { z[it xor 1] }
        val n = ByteArray(z.size) { z[(it and 3.inv()) + (3 - (it and 3))] }
        val expected = md5(z)
        assertEquals(expected, hash(2, z))
        assertEquals("a byte-swapped .v64 hashes as its .z64", expected, hash(2, v))
        assertEquals("a little-endian .n64 hashes as its .z64", expected, hash(2, n))
        assertNull("a file that is no Nintendo 64 image gives no hash", hash(2, body(4096)))
    }

    @Test fun headersAreLeftOutAsRetroAchievementsDescribes1126() {
        val nes = body(16 + 40960).also { "NES".toByteArray().copyInto(it); it[3] = 0x1A }
        assertEquals(md5(nes.copyOfRange(16, nes.size)), hash(7, nes))
        val bareNes = body(40960)
        assertEquals(md5(bareNes), hash(7, bareNes))
        val fds = body(16 + 65500).also { "FDS".toByteArray().copyInto(it); it[3] = 0x1A }
        assertEquals(md5(fds.copyOfRange(16, fds.size)), hash(81, fds))
        val snes = body(512 + 8192 * 64)
        assertEquals(md5(snes.copyOfRange(512, snes.size)), hash(3, snes))
        val snesBare = body(8192 * 64)
        assertEquals(md5(snesBare), hash(3, snesBare))
        val pce = body(512 + 131072 * 2)
        assertEquals(md5(pce.copyOfRange(512, pce.size)), hash(8, pce))
        val lynx = body(64 + 131072).also { "LYNX".toByteArray().copyInto(it); it[4] = 0 }
        assertEquals(md5(lynx.copyOfRange(64, lynx.size)), hash(13, lynx))
        val a7800 = body(128 + 32768).also { it[0] = 1; "ATARI7800".toByteArray().copyInto(it, 1) }
        assertEquals(md5(a7800.copyOfRange(128, a7800.size)), hash(51, a7800))
        val genesis = body(1 shl 20)
        assertEquals("a whole-file console hashes the file as it is", md5(genesis), hash(1, genesis))
    }

    @Test fun aDsGameHashesItsHeaderCodeAndIconBlock1126() {
        val rom = body(0x8000)
        fun put(at: Int, value: Int) { for (i in 0..3) rom[at + i] = (value shr (8 * i)).toByte() }
        put(0x20, 0x4000); put(0x2C, 0x800); put(0x30, 0x5000); put(0x3C, 0x400); put(0x68, 0x6000)
        val expected = md5(rom.copyOfRange(0, 0x160) + rom.copyOfRange(0x4000, 0x4800) + rom.copyOfRange(0x5000, 0x5400) +
            rom.copyOfRange(0x6000, 0x6A00))
        assertEquals(expected, hash(18, rom))
        put(0x3C, 0x7FFF0)
        assertNull("a part past the file's end gives no hash", hash(18, rom))
    }

    @Test fun anArcadeGameIsHashedByItsNameAndOddFilesGiveNoHash1126() {
        assertEquals(md5("galaga".toByteArray()), RaHash.arcade("galaga.zip"))
        assertNull("a disc console is matched by title, never a wrong hash", hash(12, body(4096)))
        assertNull("a file cut short gives no hash", RaHash.of(1, 8192) { ByteArrayInputStream(body(100)) })
        assertNull("an unreadable file gives no hash", RaHash.of(1, 8192) { null })
        assertTrue(RaHash.supports(2) && !RaHash.supports(12))
    }
}
