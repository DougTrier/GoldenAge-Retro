/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import java.util.zip.ZipException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-562 (baseline 663): Android 14+ refuses a backup entry named with ".." or a leading "/" inside getNextEntry, before
 * the app sees the name; that refusal is reported as an unsafe name, never as a damaged file. Found by the October 15
 * full run on the API 37 emulator.
 */
class BackupUnsafeNameTest {
    @Test fun androidsOwnPathRefusalIsAnUnsafeName() {
        assertTrue(Backups.unsafeName(ZipException("Invalid zip entry path: ../escape.txt")))
        assertTrue(Backups.unsafeName(ZipException("Invalid zip entry path: /absolute.txt")))
    }

    @Test fun anyOtherZipErrorIsDamage() {
        assertFalse(Backups.unsafeName(ZipException("invalid entry compressed size")))
        assertFalse(Backups.unsafeName(ZipException(null as String?)))
    }
}
