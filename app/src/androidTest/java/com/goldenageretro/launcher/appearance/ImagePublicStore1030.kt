/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.storage.StorageManager
import android.provider.MediaStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Queries exact generated names and removes only fully reverified newly published fixture items. */
internal class ImagePublicStore1030(private val context: Context) {
    private val resolver = context.contentResolver
    private val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val primary = checkNotNull(context.getSystemService(StorageManager::class.java)
        .primaryStorageVolume.directory)
    private val columns = arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME,
        MediaStore.Downloads.MIME_TYPE, MediaStore.Downloads.OWNER_PACKAGE_NAME,
        MediaStore.Downloads.RELATIVE_PATH, MediaStore.Downloads.IS_PENDING,
        MediaStore.Downloads.SIZE, MediaStore.Downloads.DATA)

    fun absent(name: String): Boolean = query(collection,
        columns[1] + " = ? AND " + columns[4] + " = ?", arrayOf(name, IMAGE_FOLDER1008)).isEmpty()

    fun operationUris(token: String): Set<Uri> {
        require(token.matches(Regex("GAR1030-[0-9a-f]{24}")))
        return query(collection, columns[1] + " LIKE ? AND " + columns[3] + " = ? AND " + columns[4] + " = ?",
            arrayOf("$token-%", context.packageName, IMAGE_FOLDER1008), 2).map { it.uri }.toSet()
    }

    fun row(uri: Uri): ImagePublicRow1030 {
        require(imageItem1008(uri.toString()))
        return query(uri, null, null).single()
    }

    fun bytes(uri: Uri, artifact: ImageJournalArtifact1007): ByteArray {
        val before = row(uri)
        val file = imagePublicPath1030(before, uri, artifact, primary, context.packageName)
        val bytes = imagePublicBytes1030(file, artifact)
        assertEquals(before, row(uri))
        return bytes
    }

    fun remove(uri: Uri, artifact: ImageJournalArtifact1007) {
        bytes(uri, artifact)
        val before = row(uri)
        val file = imagePublicPath1030(before, uri, artifact, primary, context.packageName)
        imagePublicBytes1030(file, artifact)
        assertEquals(before, row(uri))
        val selection = columns.drop(1).joinToString(" AND ") { "$it = ?" }
        val values = arrayOf(before.name, before.mime, before.owner, before.folder,
            "0", before.bytes.toString(), before.path)
        assertEquals(1, resolver.delete(uri, options(selection, values)))
        assertTrue(query(uri, null, null).isEmpty())
        assertTrue(absent(artifact.name))
    }

    private fun query(uri: Uri, selection: String?, args: Array<String>?, maximum: Int = 1): List<ImagePublicRow1030> =
        checkNotNull(resolver.query(uri, columns, options(selection, args), null)).use { cursor ->
            require(cursor.count <= maximum)
            buildList {
                while (cursor.moveToNext()) add(ImagePublicRow1030(
                    ContentUris.withAppendedId(collection, cursor.getLong(0)), cursor.getString(1),
                    cursor.getString(2), cursor.getString(3), cursor.getString(4), cursor.getInt(5),
                    cursor.getLong(6), cursor.getString(7)))
            }
        }

    private fun options(selection: String?, args: Array<String>?): Bundle = Bundle().apply {
        putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        if (selection != null) {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
        }
    }
}
