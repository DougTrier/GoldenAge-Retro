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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException

/**
 * Batch 3 (docs/evidence/BATCH-CLOSE-2026-11-01.md): IMP-31.04's platform algorithm probe on the device. Network shares
 * come through Android's storage providers, not an in-app SMB client, because SMB's NTLMv2 needs MD4, which Android's
 * documented digests leave out and INV-214 forbids writing (baseline 608). This proves that on the device it runs on.
 */
@RunWith(AndroidJUnit4::class)
class BatchLeaves1079Test {
    @Test fun thisDeviceOffersNoMd4SoNoInAppSmbClientIsPossible() {
        val md4 = runCatching { MessageDigest.getInstance("MD4") }
        assertTrue("MD4 is not offered by the platform: ${md4.getOrNull()?.provider}", md4.exceptionOrNull() is NoSuchAlgorithmException)
        // The digests the app does use are there, so the probe is not a broken provider.
        assertEquals(16, MessageDigest.getInstance("MD5").digest(byteArrayOf(1)).size)
        assertEquals(32, MessageDigest.getInstance("SHA-256").digest(byteArrayOf(1)).size)
    }
}
