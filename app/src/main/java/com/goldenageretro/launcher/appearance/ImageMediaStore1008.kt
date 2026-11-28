/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import java.io.FileNotFoundException
import java.security.MessageDigest

/** Writes only newly admitted pending Downloads items, and never silently deletes a refused/partial row. */
internal class ImageMediaStore1008(context: Context) : ImagePublicStore1008 {
    private val resolver = context.contentResolver
    override val owner = context.packageName
    private val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    override fun find(name: String): List<ImagePublicRow1008> = query1008(collection,
        "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
        arrayOf(name, IMAGE_FOLDER1008))

    override fun insert(artifact: ImageJournalArtifact1007): String? {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, artifact.name)
            put(MediaStore.Downloads.MIME_TYPE, artifact.mime)
            put(MediaStore.Downloads.RELATIVE_PATH, IMAGE_FOLDER1008)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        return resolver.insert(collection, values)?.toString()
    }

    override fun row(uri: String): ImagePublicRow1008? {
        require(imageItem1008(uri))
        return query1008(uri.toUri(), null, null).singleOrNull()?.takeIf { it.uri == uri }
    }

    override fun write(uri: String, artifact: ImageJournalArtifact1007, blob: ImageBlob1006) {
        val row = row(uri)
        if (!imageOwned1008(row, artifact, owner) || row?.pending != true)
            imageFailure1008("Image destination changed")
        resolver.openFileDescriptor(uri.toUri(), "rwt")?.use { descriptor ->
            Os.ftruncate(descriptor.fileDescriptor, 0)
            Os.lseek(descriptor.fileDescriptor, 0, OsConstants.SEEK_SET)
            ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
                blob.copyVerifiedTo(output)
                descriptor.fileDescriptor.sync()
            }
        } ?: imageFailure1008("Image destination unavailable")
        if (!imageOwned1008(row(uri), artifact, owner) || !verified(uri, artifact))
            imageFailure1008("Image destination verification failed")
    }

    override fun verified(uri: String, artifact: ImageJournalArtifact1007): Boolean {
        return imageOwned1008(row(uri), artifact, owner) && bytes1008(uri, artifact) &&
            imageOwned1008(row(uri), artifact, owner)
    }

    private fun bytes1008(uri: String, artifact: ImageJournalArtifact1007): Boolean {
        val descriptor = try { resolver.openFileDescriptor(uri.toUri(), "r") }
            catch (_: FileNotFoundException) { null } ?: return false
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        descriptor.use { handle ->
            ParcelFileDescriptor.AutoCloseInputStream(handle).use { input ->
                val buffer = ByteArray(COPY1008)
                while (count <= artifact.bytes) {
                    val size = input.read(buffer)
                    if (size < 0) break
                    count += size
                    digest.update(buffer, 0, size)
                }
            }
        }
        return count == artifact.bytes && imageHex1006(digest.digest()) == artifact.sha256
    }

    override fun publish(uri: String, artifact: ImageJournalArtifact1007): Boolean {
        val row = row(uri)
        return when {
            !imageOwned1008(row, artifact, owner) || !verified(uri, artifact) -> false
            row?.pending == false -> true
            else -> {
                val changed = resolver.update(uri.toUri(), ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }, null, null)
                val after = row(uri)
                changed == 1 && imageOwned1008(after, artifact, owner) && after?.pending == false &&
                    verified(uri, artifact)
            }
        }
    }

    override fun removePending1011(uri: String, artifact: ImageJournalArtifact1007): Boolean {
        val before = row(uri) ?: return true
        return if (!imageOwned1008(before, artifact, owner) || !before.pending) false else {
            val options = Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                    "${MediaStore.Downloads.OWNER_PACKAGE_NAME} = ? AND ${MediaStore.Downloads.DISPLAY_NAME} = ? AND " +
                        "${MediaStore.Downloads.MIME_TYPE} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ? AND " +
                        "${MediaStore.Downloads.IS_PENDING} = 1")
                putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                    arrayOf(owner, artifact.name, artifact.mime, IMAGE_FOLDER1008))
            }
            resolver.delete(uri.toUri(), options) == 1 && row(uri) == null
        }
    }

    private fun query1008(uri: Uri, selection: String?, arguments: Array<String>?): List<ImagePublicRow1008> {
        val options = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            if (selection != null) {
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arguments)
            }
        }
        return resolver.query(uri, COLUMNS1008, options, null)?.use { cursor ->
            val result = ArrayList<ImagePublicRow1008>()
            while (cursor.moveToNext()) {
                if (result.size >= ROW_LIMIT1008) imageFailure1008("Ambiguous image destination")
                if (cursor.isNull(PENDING1008) || cursor.getInt(PENDING1008) !in 0..1)
                    imageFailure1008("Unknown image publication state")
                result += ImagePublicRow1008(ContentUris.withAppendedId(collection, cursor.getLong(0)).toString(),
                    cursor.getString(1).orEmpty(), cursor.getString(2).orEmpty(),
                    cursor.getString(FOLDER1008).orEmpty(),
                    cursor.getString(OWNER1008).orEmpty(), cursor.getInt(PENDING1008) == 1)
            }
            result
        } ?: imageFailure1008("Image destination query unavailable")
    }

    companion object {
        private const val COPY1008 = 8_192
        private const val ROW_LIMIT1008 = 2
        private const val FOLDER1008 = 3
        private const val OWNER1008 = 4
        private const val PENDING1008 = 5
        private val COLUMNS1008 = arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME,
            MediaStore.Downloads.MIME_TYPE, MediaStore.Downloads.RELATIVE_PATH,
            MediaStore.Downloads.OWNER_PACKAGE_NAME, MediaStore.Downloads.IS_PENDING)
    }
}
