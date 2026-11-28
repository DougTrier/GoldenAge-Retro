/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An encrypted 3DS file is told apart from a decrypted one by its header, as Azahar reads it (INV-742), so the player
 * hears from Goldenage that Azahar cannot open it rather than meeting Azahar's error. Synthetic headers only: the
 * layout of the Thor's real files on 2026-11-03 (Detective Pikachu .cxi flags 0x24, Frogger 3D .3ds partition at
 * 0x4000 with flags 0x00), never a game's bytes.
 */
class ThreeDsCryptoTest {
    private fun ncch(flags: Int) = ByteArray(0x200).also {
        "NCCH".toByteArray().copyInto(it, 0x100)
        it[0x18F] = flags.toByte()
    }

    /** A `.3ds` whose main partition starts [units] 0x200-byte units in. */
    private fun ncsd(units: Long, flags: Int): ByteArray {
        val file = ByteArray((units * 0x200).toInt().coerceAtLeast(0x200) + 0x200)
        "NCSD".toByteArray().copyInto(file, 0x100)
        for (i in 0 until 4) file[0x120 + i] = (units shr (8 * i)).toByte()
        if (units > 0 && units * 0x200 + 0x200 <= file.size) ncch(flags).copyInto(file, (units * 0x200).toInt())
        return file
    }

    private fun reader(file: ByteArray): (Long, Int) -> ByteArray? = { offset, length ->
        if (offset >= file.size) null else file.copyOfRange(offset.toInt(), minOf(file.size, offset.toInt() + length))
    }

    @Test fun aDecryptedCxiIsNotEncrypted() {
        assertEquals(false, ThreeDsCrypto.encrypted(reader(ncch(0x24))))
    }

    @Test fun aCxiWithoutTheNoCryptoFlagIsEncrypted() {
        assertEquals(true, ThreeDsCrypto.encrypted(reader(ncch(0x20))))
        assertEquals(true, ThreeDsCrypto.encrypted(reader(ncch(0x00))))
    }

    @Test fun aThreeDsIsReadAtItsMainPartition() {
        assertEquals(true, ThreeDsCrypto.encrypted(reader(ncsd(0x20, 0x00))))
        assertEquals(false, ThreeDsCrypto.encrypted(reader(ncsd(0x20, 0x04))))
    }

    @Test fun anythingElseIsUnknownAndNeverAGuess() {
        assertNull("not a 3DS container", ThreeDsCrypto.encrypted(reader(ByteArray(0x200))))
        assertNull("too short", ThreeDsCrypto.encrypted(reader(ByteArray(0x100))))
        assertNull("unreadable", ThreeDsCrypto.encrypted { _, _ -> null })
        assertNull("partition inside the header", ThreeDsCrypto.encrypted(reader(ncsd(0, 0x00))))
        val noNcch = ncsd(0x20, 0x00).also { it.fill(0, 0x20 * 0x200, 0x20 * 0x200 + 0x200) }
        assertNull("no NCCH at the partition", ThreeDsCrypto.encrypted(reader(noNcch)))
    }

    @Test fun aHostilePartitionOffsetIsNeverRead() {
        val reads = mutableListOf<Long>()
        val file = ncsd(0x20, 0x00)
        for (i in 0 until 4) file[0x120 + i] = 0xFF.toByte()
        assertNull(ThreeDsCrypto.encrypted { offset, length -> reads += offset; reader(file)(offset, length) })
        assertEquals("only the first header was read", listOf(0L), reads)
        assertTrue(ThreeDsCrypto.MAX_PARTITION_OFFSET <= 1L shl 20)
    }

    @Test fun onlyAzaharsContainerTypesAreChecked() {
        assertTrue(ThreeDsCrypto.CONTAINERS.containsAll(listOf("3ds", "cci", "cxi", "app")))
        assertFalse("homebrew is not an NCCH", "3dsx" in ThreeDsCrypto.CONTAINERS)
    }
}
