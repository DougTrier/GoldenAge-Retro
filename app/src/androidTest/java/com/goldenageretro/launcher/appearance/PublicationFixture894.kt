/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse

/** In-process provider control only; it never delegates to a real shared provider. */
internal class PublicationFixture894(
    real: Context, root: File, private val rows: Int, private val throwUpdate: Boolean = false
) {
    val output = File(root, "provider-" + UUID.randomUUID() + ".json")
    val events = ArrayList<String>()
    var deletes = 0
        private set
    private val own = Uri.parse("content://goldenage.proof894/owned")
    private val provider = object : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri) = "application/json"
        // Its own row reads as MediaStore's would: still pending until deleted, since nothing here publishes it
        // (Codex release re-audit 18, finding 18-06: after an uncertain publication only a row read as pending is
        // removed). Any other row cannot be read.
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): Cursor? =
            if (uri != own) null else MatrixCursor(arrayOf(MediaStore.MediaColumns.IS_PENDING)).apply {
                if (deletes == 0) addRow(arrayOf<Any>(1))
            }
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            check(uri == MediaStore.Downloads.EXTERNAL_CONTENT_URI)
            assertEquals(1, checkNotNull(values).getAsInteger(MediaStore.Downloads.IS_PENDING))
            events += "insert"
            return own
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            check(uri == own && mode == "w")
            events += if (output.exists()) "open" else "create"
            return ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_CREATE or
                ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE)
        }
        override fun update(uri: Uri, values: ContentValues?, selection: String?,
            selectionArgs: Array<out String>?): Int {
            check(uri == own)
            if (values?.containsKey(MediaStore.Downloads.DISPLAY_NAME) == true) {
                check(output.isFile && output.length() == 0L)
                check(values.size() == 1 && values.getAsString(MediaStore.Downloads.DISPLAY_NAME).endsWith(".json"))
                events += "name"
                return 1
            }
            assertEquals(0, checkNotNull(values).getAsInteger(MediaStore.Downloads.IS_PENDING))
            events += "publish"
            if (throwUpdate) throw IOException("Synthetic publication refusal894")
            return rows
        }
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            check(uri == own)
            deletes++
            events += "delete"
            check(output.delete())
            return 1
        }
    }
    private val resolver = ContentResolver.wrap(provider.apply {
        attachInfo(real, android.content.pm.ProviderInfo().apply { authority = own.authority })
    })
    val context = object : ContextWrapper(real) {
        override fun getContentResolver(): ContentResolver = resolver
        override fun getApplicationContext(): Context = this
    }
    fun refused() {
        assertEquals(listOf("insert", "create", "name", "open", "publish", "delete"), events)
        assertEquals(1, deletes)
        assertFalse(output.exists())
    }
}
