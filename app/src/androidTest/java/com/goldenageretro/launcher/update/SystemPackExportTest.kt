/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in on a disposable emulator. Never run against a daily launcher's Downloads. */
@RunWith(AndroidJUnit4::class)
class SystemPackExportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val downloads = MediaStore.Downloads.EXTERNAL_CONTENT_URI
    private val owner = MediaStore.Downloads.OWNER_PACKAGE_NAME
    private val name = MediaStore.Downloads.DISPLAY_NAME

    private fun exports(): Map<Uri, String> {
        val columns = arrayOf(MediaStore.Downloads._ID, name, MediaStore.Downloads.IS_PENDING)
        val filter = "$owner = ? AND $name LIKE ?"
        val args = arrayOf(context.packageName, ObtainiumPackExporter.FILE_NAME.removeSuffix(".json") + "%.json")
        return checkNotNull(resolver.query(downloads, columns, filter, args, null)).use { cursor ->
            buildMap {
                while (cursor.moveToNext()) {
                    check(cursor.getInt(2) == 0)
                    put(ContentUris.withAppendedId(downloads, cursor.getLong(0)), cursor.getString(1))
                }
            }
        }
    }

    @Test fun duplicateExportsReportDistinctPublishedNamesAndKeepBothContents() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("testDownloads") == "disposable")
        check(context.packageName == "com.goldenageretro.launcher.proof")
        check(exports().isEmpty())
        val (body, count) = ObtainiumPackExporter.buildPackJson()
        try {
            val first = ObtainiumPackExporter.exportToDownloads(context)
            assertTrue(first.saved)
            assertEquals(count, first.appCount)
            val published = exports().entries.single()
            assertEquals(published.value, first.fileName)
            val second = ObtainiumPackExporter.exportToDownloads(context)
            assertTrue(second.saved)
            assertEquals(count, second.appCount)
            val files = exports()
            assertEquals(2, files.size)
            assertEquals(first.fileName, files[published.key])
            assertEquals(files.filterKeys { it != published.key }.values.single(), second.fileName)
            assertTrue(first.fileName != second.fileName)
            for (uri in files.keys) {
                assertEquals(body, checkNotNull(resolver.openInputStream(uri)).bufferedReader().use { it.readText() })
            }
        } finally {
            for ((uri, fileName) in exports()) {
                val contents = checkNotNull(resolver.openInputStream(uri)).bufferedReader().use { it.readText() }
                check(contents == body)
                check(resolver.delete(uri, "$owner = ? AND $name = ?", arrayOf(context.packageName, fileName)) == 1)
            }
            check(exports().isEmpty())
        }
    }
}
