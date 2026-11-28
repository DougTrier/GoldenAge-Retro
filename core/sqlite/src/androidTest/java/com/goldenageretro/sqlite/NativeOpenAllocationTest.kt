/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.sqlite

import androidx.sqlite.SQLiteException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Run alone in a fresh process, before any connection initializes SQLite. */
class NativeOpenAllocationTest {
    @Test fun repeatedFailedOpensReleaseEveryNativeHandle() {
        System.loadLibrary("sqliteJni")
        System.loadLibrary("sqliteAllocationTest")
        assertEquals("MEMSTATUS requires an uninitialized isolated engine", 0, NativeAllocation.enable())
        val driver = BundledSQLiteDriver()
        driver.open(":memory:").close()
        val root = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val missing = File(root, "allocation-${UUID.randomUUID()}.sqlite")
        assertFalse(missing.exists())
        val before = NativeAllocation.used()
        var exceptions = 0
        repeat(128) {
            try {
                driver.open(missing.absolutePath, SQLITE_OPEN_READONLY).use {
                    throw AssertionError("A missing read-only database opened")
                }
            } catch (error: SQLiteException) {
                assertEquals("Error code: 14", error.message)
                exceptions++
            }
        }
        assertEquals(128, exceptions)
        assertFalse(missing.exists())
        assertEquals("failed_open_native_allocation_balance", before, NativeAllocation.used())
    }
}

internal object NativeAllocation {
    external fun enable(): Int
    external fun used(): Long
}
