/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A write-ahead log left large by earlier work is no pressure (IMPLEMENTATION-BASELINE-517, INV-430): SQLite keeps the WAL
 * file's size after a checkpoint, so Add all is refused for capacity only while a reader really holds the log
 * (`LibraryBulkRefusalTest.aCaptureUnderRealWalPressureIsRecordedAsCapacityAndNeverSealed` keeps that half).
 */
@RunWith(AndroidJUnit4::class)
class LibraryCaptureWalReclaimTest {
    /**
     * INV-430, INV-90: after 72 MiB of earlier writes with no reader holding the log, the capture reclaims the WAL and seals
     * every match (found 2026-10-10 on API 37: refused for Capacity with the file still 152 MB after a full checkpoint).
     */
    @Test fun aWalLeftLargeByEarlierWorkIsReclaimedAndTheCaptureSeals() = runBlocking {
        withBulkLibrary(11) { b ->
            val limit = 64L * 1024 * 1024
            b.store.assetTransaction {
                execSQL("CREATE TABLE wal_fixture_517 (bytes BLOB NOT NULL)")
                usePrepared("INSERT INTO wal_fixture_517 VALUES (zeroblob(1048576))") { insert ->
                    repeat(72) { insert.step(); insert.reset() }
                }
            }
            b.store.assetTransaction { execSQL("DROP TABLE wal_fixture_517") }
            assertTrue("prerequisite: earlier work left the WAL file over 64 MiB (${b.wal.length()})", b.wal.length() > limit)
            val sealed = b.sealed(b.allMatches())
            assertEquals("no reader holds the log: it is reclaimed and every match captured", 12L, sealed.capturedCount)
            assertTrue("the WAL was reclaimed (${b.wal.length()})", b.wal.length() <= limit)
        }
    }
}
