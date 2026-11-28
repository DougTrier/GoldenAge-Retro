/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * INV-804: a CHD's compressed hunk map is decoded as libchdr does and trusted only when its own CRC-16 matches. Doug's
 * own discs (read only, where this machine has his library) are the proof the decoder is libchdr's.
 */
class ChdMap1126Test {
    private fun u32(b: ByteArray, at: Int) = ((b[at].toLong() and 0xFF) shl 24) or ((b[at + 1].toLong() and 0xFF) shl 16) or
        ((b[at + 2].toLong() and 0xFF) shl 8) or (b[at + 3].toLong() and 0xFF)
    private fun u64(b: ByteArray, at: Int) = (u32(b, at) shl 32) or u32(b, at + 4)

    /** Doug's disc's map: its header fields, then the decoded entries. */
    private fun dougsMap(key: String): Pair<List<ChdMap.Entry>?, Long>? {
        val file = PrivateDiscs.file(key)
        RandomAccessFile(file, "r").use { raf ->
            val header = ByteArray(124).also { raf.readFully(it) }
            val logical = u64(header, 32); val mapOffset = u64(header, 40)
            val hunkBytes = u32(header, 56); val unitBytes = u32(header, 60)
            val count = ((logical + hunkBytes - 1) / hunkBytes).toInt()
            raf.seek(mapOffset)
            val head = ByteArray(16).also { raf.readFully(it) }
            val length = ChdMap.compressedLength(head)!!
            val map = ByteArray(16 + length.toInt())
            raf.seek(mapOffset); raf.readFully(map)
            return ChdMap.decode(map, count, hunkBytes, unitBytes) to file.length()
        }
    }

    @Test fun dougsSaturnDiscsMapDecodesWithItsOwnCrc1126() {
        val (entries, size) = dougsMap("saturnChd") ?: return
        assertNotNull("the map's CRC matches only when every entry is decoded as libchdr does", entries)
        // Every stored hunk lies inside the file.
        for (e in entries!!) if (e.type <= ChdMap.TYPE_NONE) assert(e.offset + e.length <= size) { "hunk past the file: $e" }
    }

    @Test fun dougsPlayStationAndDreamcastMapsDecodeToo1126() {
        for (path in listOf("psxChd", "dreamcastChd")) {
            val (entries, _) = dougsMap(path) ?: return
            assertNotNull(path, entries)
        }
    }

    @Test fun aDamagedMapIsRefused1126() {
        val file = PrivateDiscs.file("saturnChd")
        RandomAccessFile(file, "r").use { raf ->
            val header = ByteArray(124).also { raf.readFully(it) }
            val logical = u64(header, 32); val mapOffset = u64(header, 40)
            val hunkBytes = u32(header, 56); val unitBytes = u32(header, 60)
            val count = ((logical + hunkBytes - 1) / hunkBytes).toInt()
            raf.seek(mapOffset)
            val head = ByteArray(16).also { raf.readFully(it) }
            val map = ByteArray(16 + ChdMap.compressedLength(head)!!.toInt())
            raf.seek(mapOffset); raf.readFully(map)
            map[map.size / 2] = (map[map.size / 2].toInt() xor 0x10).toByte()
            assertNull("one flipped bit fails the CRC", ChdMap.decode(map, count, hunkBytes, unitBytes))
            assertNull("a map cut short is refused", ChdMap.decode(map.copyOf(40), count, hunkBytes, unitBytes))
        }
    }

    @Test fun crc16IsCcittFalse1126() {
        // The standard check value of CRC-16/CCITT-FALSE over "123456789".
        assertEquals(0x29B1, ChdMap.crc16("123456789".toByteArray()))
    }
}
