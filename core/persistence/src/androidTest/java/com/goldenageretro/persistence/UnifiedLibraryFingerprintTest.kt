/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.nio.ByteBuffer
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Schema65 binary keys: real SQLite reads preserve NUL suffixes and refuse an oversized key. Authored, not run. */
@RunWith(AndroidJUnit4::class)
class UnifiedLibraryFingerprintTest {
    @Test fun binaryNulSuffixAndNullAreDistinctWithIndependentByteFraming() {
        val keys = listOf(byteArrayOf(0x61, 0, 0x62), byteArrayOf(0x61, 0, 0x63), byteArrayOf(0x61), null)
        val hashes = keys.map { key ->
            BundledSQLiteDriver().open(":memory:").use { db ->
                db.execSQL("CREATE TABLE unified_library_entry (gameId TEXT,sortKey BLOB)")
                db.prepare("INSERT INTO unified_library_entry VALUES ('one',?)").use {
                    if (key == null) it.bindNull(1) else it.bindBlob(1, key)
                    it.step()
                }
                val actual = MessageDigest.getInstance("SHA-256")
                GenerationFingerprintEncoding.table(db, actual, "unified_library_entry", listOf("sortKey") to "gameId")
                val expected = MessageDigest.getInstance("SHA-256")
                frame(expected, "unified_library_entry")
                expected.update(1.toByte())
                frame(expected, key?.joinToString("") { "%02X".format(it.toInt() and 255) })
                expected.update(0.toByte())
                val result = actual.digest().toList()
                assertEquals(expected.digest().toList(), result)
                result
            }
        }
        assertEquals(4, hashes.toSet().size)
        assertNotEquals(hashes[0], hashes[1])
    }

    @Test fun completeSixteenKibBlobIsAcceptedAndOneMoreByteIsRefused() {
        for (size in listOf(16 * 1024, 16 * 1024 + 1)) {
            BundledSQLiteDriver().open(":memory:").use { db ->
                db.execSQL("CREATE TABLE unified_library_entry (gameId TEXT,sortKey BLOB)")
                val key = ByteArray(size) { if (it == 0) 0 else 0xff.toByte() }
                db.prepare("INSERT INTO unified_library_entry VALUES ('one',?)").use {
                    it.bindBlob(1, key); it.step()
                }
                val digest = MessageDigest.getInstance("SHA-256")
                val failure = runCatching {
                    GenerationFingerprintEncoding.table(db, digest, "unified_library_entry", listOf("sortKey") to "gameId")
                }.exceptionOrNull()
                if (size == 16 * 1024) {
                    assertEquals(null, failure)
                    val expected = MessageDigest.getInstance("SHA-256")
                    frame(expected, "unified_library_entry"); expected.update(1.toByte())
                    frame(expected, "00" + "FF".repeat(size - 1)); expected.update(0.toByte())
                    assertEquals(expected.digest().toList(), digest.digest().toList())
                } else {
                    assertTrue("$failure", failure is DatabaseRecoveryRequired)
                    assertEquals("Unbounded field in migration source", failure?.message)
                }
            }
        }
    }

    private fun frame(digest: MessageDigest, text: String?) {
        val bytes = text?.toByteArray(Charsets.UTF_8)
        digest.update(ByteBuffer.allocate(4).putInt(bytes?.size ?: -1).array())
        if (bytes != null) digest.update(bytes)
    }
}
