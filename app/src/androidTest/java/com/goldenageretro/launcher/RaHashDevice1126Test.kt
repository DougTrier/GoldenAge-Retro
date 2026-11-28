/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.keys.RaHash
import java.io.ByteArrayInputStream
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-802, attack vector AV-01 (hostile file input) on the device: a game file cut short, unreadable, larger than the
 * bound, or a DS game whose parts point past its end gives no hash and never throws.
 */
@RunWith(AndroidJUnit4::class)
class RaHashDevice1126Test {
    @Test fun hostileGameFilesGiveNoHashAndNeverThrow1126() {
        assertNull("cut short", RaHash.of(1, 8192) { ByteArrayInputStream(ByteArray(100)) })
        assertNull("unreadable", RaHash.of(2, 8192) { null })
        assertNull("over the bound", RaHash.of(1, RaHash.MAX_BYTES + 1) { ByteArrayInputStream(ByteArray(0)) })
        val ds = ByteArray(0x8000).also { for (i in 0..3) it[0x3C + i] = (0x7FFF0 shr (8 * i)).toByte() }
        assertNull("a DS part past the end", RaHash.of(18, ds.size.toLong()) { ByteArrayInputStream(ds) })
        assertNull("a Nintendo 64 file of no known order", RaHash.of(2, 4096) { ByteArrayInputStream(ByteArray(4096)) })
    }
}
