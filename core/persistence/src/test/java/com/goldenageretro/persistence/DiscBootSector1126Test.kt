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
 * INV-802: RetroAchievements identifies a Saturn or Sega CD disc by the first 512 bytes of its first data sector, so a
 * disc is matched by them rather than by a title written differently. Doug's own discs, read only, where present.
 */
class DiscBootSector1126Test {
    private fun prefix(key: String): Pair<ByteArray, Long> {
        val file = PrivateDiscs.file(key)
        return file.inputStream().use { it.readNBytes(DiscGameCodes.PREFIX_BYTES) } to file.length()
    }

    @Test fun dougsSaturnDiscsBootSectorIsItsFirst512Bytes1126() {
        val (bytes, size) = prefix("saturnChd")
        val boot = DiscGameCodes.bootSector(bytes, size)
        assertNotNull(boot)
        assertEquals(512, boot!!.size)
        assertEquals("SEGA SEGASATURN ", String(boot, 0, 16, Charsets.ISO_8859_1))
    }

    @Test fun aPlayStationDiscOrAnUnmarkedSectorHasNone1126() {
        val (bytes, size) = prefix("psxChd")
        assertNull("PlayStation is identified by its boot program, not a boot sector", DiscGameCodes.bootSector(bytes, size))
        val segaCd = ByteArray(4096).also { "SEGADISCSYSTEM  ".toByteArray().copyInto(it) }
        assertEquals(512, DiscGameCodes.bootSector(segaCd, segaCd.size.toLong())?.size)
        assertNull(DiscGameCodes.bootSector(ByteArray(4096), 4096))
    }
}
