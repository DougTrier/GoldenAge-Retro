/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.system.Os
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_CREATE
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The store-identity reader's own guards (baseline 181C2), each proven on an isolated, test-owned directory in the
 * instrumentation package's own cache, deleted after every case: never the live pointer, roots or library. A valid
 * GARDB2 pointer is read exactly and a real test-owned database read end to end; an oversized pointer, an extra
 * record, a missing trailing newline, a checksum mismatch, a non-canonical active id or fence, and a linked pointer,
 * generation directory or database are each refused with their own reason, before any database is opened.
 */
@RunWith(AndroidJUnit4::class)
class StoreRootIdentityTest {
    private val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
        "store-identity-${UUID.randomUUID()}").apply { mkdirs() }
    private val active = UUID.fromString("abcdef01-2345-6789-abcd-0123456789ab")
    private val fence = UUID.randomUUID()

    @After fun erase() {
        root.deleteRecursively()
    }

    private val pointer get() = File(root, "active.record")

    /** An exact GARDB2 record for [activeId], [previous] and [fenceId], with its own checksum. */
    private fun record(activeId: String = active.toString(), previous: String = "-",
        fenceId: String = fence.toString()): String {
        val body = "GARDB2\n$activeId\n$previous\n$fenceId\n"
        return body + StoreRootIdentity.sha256(body.toByteArray(Charsets.US_ASCII)) + "\n"
    }

    private fun write(text: String, file: File = pointer) = file.writeBytes(text.toByteArray(Charsets.US_ASCII))

    /** The reader refuses [file]'s pointer, for a reason naming [why]. */
    private fun assertPointerRefused(why: String, file: File = pointer) {
        val refused = assertThrows(IllegalStateException::class.java) { StoreRootIdentity.readPointer(file) }
        assertTrue("refused for '$why' (${refused.message})", refused.message.orEmpty().contains(why))
    }

    /** A real test-owned generation for [active]: one database with one root row. */
    private fun generation(): File {
        val directory = File(root, "g-$active").apply { mkdirs() }
        val file = File(directory, "database.db")
        // Only the fixture's new plain path: Android's trusted data alias otherwise trips SQLite NOFOLLOW.
        BundledSQLiteDriver().open(
            file.canonicalPath, SQLITE_OPEN_READWRITE or SQLITE_OPEN_CREATE or SQLITE_OPEN_NOFOLLOW,
        ).use { db ->
                db.execSQL("CREATE TABLE library_root (rootId TEXT NOT NULL PRIMARY KEY, providerAuthority TEXT, " +
                    "treeDocumentId TEXT, grantUri TEXT, availability TEXT NOT NULL)")
                db.execSQL("INSERT INTO library_root VALUES ('root-1', '$AUTHORITY', '$TREE', '$GRANT', 'available')")
            }
        return file
    }

    // 01
    @Test fun aValidPointerIsReadExactly() {
        val previous = UUID.randomUUID()
        write(record(previous = previous.toString()))
        assertEquals("the exact ids", StorePointer(active, previous, fence), StoreRootIdentity.readPointer(pointer))
    }

    // 02
    @Test fun aPointerOverTheBoundIsRefused() {
        write(record() + "x".repeat(OVERSIZE))
        assertPointerRefused("oversized")
    }

    // 03
    @Test fun anExtraRecordIsRefused() {
        write(record() + "extra\n")
        assertPointerRefused("not exactly six elements")
    }

    // 04
    @Test fun aPointerWithoutItsTrailingNewlineIsRefused() {
        write(record().removeSuffix("\n") + "\nx")
        assertPointerRefused("no trailing newline")
    }

    // 05
    @Test fun aChecksumMismatchIsRefused() {
        val body = "GARDB2\n$active\n-\n$fence\n"
        write(body + "0".repeat(HASH_LENGTH) + "\n")
        assertPointerRefused("checksum mismatch")
    }

    // 06
    @Test fun aNonCanonicalActiveIdIsRefused() {
        write(record(activeId = active.toString().uppercase()))
        assertPointerRefused("is not canonical")
    }

    // 07
    @Test fun aNonCanonicalFenceIsRefused() {
        write(record(fenceId = "1-1-1-1-1"))
        assertPointerRefused("is not canonical")
    }

    // 08
    @Test fun aLinkedPointerIsRefused() {
        val real = File(root, "real.record")
        write(record(), real)
        Os.symlink(real.path, pointer.path)
        assertPointerRefused("generation pointer refused")
    }

    // 09
    @Test fun aLinkedGenerationDirectoryIsRefused() {
        val elsewhere = File(root, "elsewhere").apply { mkdirs() }
        val real = File(elsewhere, "database.db")
        generation().copyTo(real)
        File(root, "g-$active").deleteRecursively()
        Os.symlink(elsewhere.path, File(root, "g-$active").path)
        val refused = assertThrows(IllegalStateException::class.java) {
            StoreRootIdentity.generationFile(root, StorePointer(active, null, fence))
        }
        assertTrue("refused as a linked directory (${refused.message})",
            refused.message.orEmpty().contains("generation directory is not a plain directory"))
    }

    // 10
    @Test fun aLinkedDatabaseIsRefused() {
        val real = File(root, "real.db")
        generation().renameTo(real)
        Os.symlink(real.path, File(File(root, "g-$active"), "database.db").path)
        val refused = assertThrows(IllegalStateException::class.java) {
            StoreRootIdentity.generationFile(root, StorePointer(active, null, fence))
        }
        assertTrue("refused as a linked database (${refused.message})",
            refused.message.orEmpty().contains("the database is not a plain regular file"))
    }

    // 11
    @Test fun aRealTestOwnedStoreIsReadEndToEnd() {
        generation()
        write(record())
        assertEquals("the one stored root, exactly",
            mapOf("root-1" to StoredRoot("root-1", AUTHORITY, TREE, GRANT, "available")),
            StoreRootIdentity.rootsIn(root))
    }

    private companion object {
        const val OVERSIZE = 200
        const val HASH_LENGTH = 64
        val AUTHORITY = ScanFixtureProvider.AUTHORITY
        const val TREE = "scan-fixture/System 0"
        val GRANT = "content://" + AUTHORITY + "/tree/scan-fixture%2FSystem%200"
    }
}
