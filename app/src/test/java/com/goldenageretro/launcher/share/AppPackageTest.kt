/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

/** INV-661 and INV-662 (baseline 1062): Share Goldenage passes on only this app's own whole file, read-only. */
class AppPackageTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun onlyReadingIsEverGranted() {
        assertTrue(AppPackage.admitsMode("r"))
        for (mode in listOf("w", "rw", "wt", "wa", "rwt", "", "R")) assertFalse(mode, AppPackage.admitsMode(mode))
    }

    /** F-Droid forum: an app installed in parts, passed on as its base file, fails with INSTALL_FAILED_MISSING_SPLIT. */
    @Test fun aCopyInstalledInPartsIsNotOffered() {
        assertTrue(AppPackage.whole(null))
        assertTrue(AppPackage.whole(emptyArray()))
        assertFalse(AppPackage.whole(arrayOf("/data/app/x/split_config.arm64_v8a.apk")))
    }

    @Test fun theFileNameCarriesTheVersionAndNothingElse() {
        assertEquals("Goldenage-Retro-1.0.0.apk", AppPackage.fileName("1.0.0"))
        assertEquals("Goldenage-Retro-1.2-debug.apk", AppPackage.fileName("1.2-debug"))
        assertEquals("Goldenage-Retro-1.2debug.apk", AppPackage.fileName("1.2 debug"))
        assertEquals("Goldenage-Retro-etcpasswd.apk", AppPackage.fileName("../../etc/passwd"))
        assertEquals("Goldenage-Retro-app.apk", AppPackage.fileName(""))
    }

    @Test fun theFingerprintIsTheFilesSha256() {
        val file = temp.newFile("app.apk").apply { writeBytes(ByteArray(200_000) { (it % 251).toByte() }) }
        val expected = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals(expected, AppPackage.sha256(file))
        assertEquals("0123 4567 89ab", AppPackage.grouped("0123456789ab"))
    }
}
