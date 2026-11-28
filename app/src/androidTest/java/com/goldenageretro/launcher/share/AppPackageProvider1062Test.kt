/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/**
 * INV-662 (baseline 1062): Goldenage's app file through Android's own content resolver, as the share menu's receiving
 * app reads it. The installed file is only read; Save a copy's case removes the one entry it makes (INV-661).
 */
@RunWith(AndroidJUnit4::class)
class AppPackageProvider1062Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val facts = checkNotNull(AppPackage.facts(context)) { "prerequisite: this copy's facts" }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    private fun read(uri: Uri): ByteArray = checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    @Test fun theFileReadIsExactlyTheInstalledFile() {
        assertFalse("prerequisite: a copy installed whole", facts.split)
        val uri = AppPackage.uri(context, facts)
        assertEquals(AppPackage.MIME, resolver.getType(uri))
        assertArrayEquals(sha(File(context.applicationInfo.sourceDir).readBytes()), sha(read(uri)))
        resolver.query(uri, null, null, null, null).use { cursor ->
            assertNotNull(cursor); cursor!!
            assertTrue(cursor.moveToFirst())
            assertEquals(AppPackage.fileName(facts.versionName), cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
            assertEquals(facts.bytes, cursor.getLong(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE)))
        }
    }

    /** Oversecured: decoded path segments led to path traversal. The path is never read: every address is the one file. */
    @Test fun anyAddressGivesTheSameOneFile() {
        val authority = AppPackage.authority(context)
        val expected = sha(read(AppPackage.uri(context, facts)))
        for (path in listOf("..%2F..%2Fdatabases%2Fgoldenage-retro.db", "files/../shared_prefs/x.xml", "", "other.apk")) {
            val uri = Uri.parse("content://$authority/$path")
            assertArrayEquals(path, expected, sha(read(uri)))
        }
    }

    @Test fun writingIsRefused() {
        val uri = AppPackage.uri(context, facts)
        for (mode in listOf("w", "rw", "wt", "wa")) {
            val refused = runCatching { resolver.openFileDescriptor(uri, mode)?.close() }.exceptionOrNull()
            assertTrue("$mode: ${refused?.javaClass}", refused is SecurityException)
        }
        assertTrue(runCatching { resolver.insert(uri, ContentValues()) }.exceptionOrNull() is UnsupportedOperationException)
        assertTrue(runCatching { resolver.delete(uri, null, null) }.exceptionOrNull() is UnsupportedOperationException)
        // The installed file is unchanged.
        assertEquals(facts.bytes, File(context.applicationInfo.sourceDir).length())
    }

    /** INV-661: Save a copy is a new, published Download/Goldenage entry with the installed file's exact bytes. */
    @Test fun saveACopyIsANewPublishedEntryWithTheSameBytes() {
        val saved = checkNotNull(AppPackage.saveCopy(context, facts)) { "the copy was not saved" }
        try {
            assertArrayEquals(sha(File(context.applicationInfo.sourceDir).readBytes()), sha(read(saved)))
            resolver.query(saved, arrayOf(MediaStore.Downloads.RELATIVE_PATH, MediaStore.Downloads.IS_PENDING,
                MediaStore.Downloads.DISPLAY_NAME), null, null, null).use { cursor ->
                assertNotNull(cursor); cursor!!
                assertTrue(cursor.moveToFirst())
                assertEquals("Download/Goldenage/", cursor.getString(0))
                assertEquals("published, not pending", 0, cursor.getInt(1))
                assertTrue(cursor.getString(2), cursor.getString(2).startsWith("Goldenage-Retro-"))
            }
        } finally {
            // Only the entry this test just made is removed.
            resolver.delete(saved, null, null)
        }
    }
}
