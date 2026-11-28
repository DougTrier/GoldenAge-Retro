/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import java.io.File
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A durable identity seal, distinct from live capture consent or publication acknowledgment. */
internal data class CaptureMediaOwner(
    val uri: Uri,
    val packageName: String,
    val version: String,
    val generation: Long,
    val name: String,
) {
    /** Every target check is read-only. A complete target can only be verified, never opened for writing. */
    fun inspect(context: Context): CaptureMediaRow {
        check(context.packageName == packageName)
        check(MediaStore.getVersion(context, MediaStore.VOLUME_EXTERNAL_PRIMARY) == version)
        val row = query(context, uri)
        check(row.owner == packageName && row.generation == generation && row.name == name)
        return row
    }

    fun emptyTargetPresent(context: Context): Boolean {
        check(packageName == context.packageName)
        check(MediaStore.getVersion(context, MediaStore.VOLUME_EXTERNAL_PRIMARY) == version)
        val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
        return checkNotNull(context.contentResolver.query(uri,
            arrayOf(MediaStore.Video.Media._ID), args, null)).use {
            val found = it.moveToFirst()
            check(!it.moveToNext())
            found
        }
    }

    fun requireEmptyPending(context: Context) {
        check(inspect(context).pending)
        checkNotNull(context.contentResolver.openFileDescriptor(uri, "r")).use { check(it.statSize == 0L) }
    }

    fun save(session: File) = saveOwnerFile(File(session, "owner"))

    fun saveOwnerFile(file: File) = CaptureRecoveryFiles.write(file, ::writeCaptureOwner)

    fun writeCaptureOwner(output: DataOutputStream) {
        output.writeInt(MAGIC)
        output.writeUTF(uri.toString())
        output.writeUTF(packageName)
        output.writeUTF(version)
        output.writeLong(generation)
        output.writeUTF(name)
    }

    companion object {
        private const val MAGIC = 0x47434f31
        private const val DIRECTORY = "Movies/Goldenage/"
        private const val PATH_COLUMN = 3
        private const val MIME_COLUMN = 4
        private const val PENDING_COLUMN = 5
        private val collection: Uri get() = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

        fun create(context: Context, session: File): CaptureMediaOwner {
            val version = checkNotNull(MediaStore.getVersion(context, MediaStore.VOLUME_EXTERNAL_PRIMARY))
            val name = "Goldenage " + SimpleDateFormat("yyyy-MM-dd HH.mm.ss.SSS", Locale.ROOT).format(Date()) + ".mp4"
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, DIRECTORY)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = checkNotNull(context.contentResolver.insert(collection, values))
            val row = query(context, uri)
            check(row.pending && row.owner == context.packageName && row.generation > 0)
            check(MediaStore.getVersion(context, MediaStore.VOLUME_EXTERNAL_PRIMARY) == version)
            return CaptureMediaOwner(uri, context.packageName, version, row.generation, row.name).also {
                it.save(session)
                check(it.inspect(context).pending)
                checkNotNull(context.contentResolver.openFileDescriptor(uri, "rw")).use { descriptor ->
                    check(descriptor.statSize == 0L)
                    descriptor.fileDescriptor.sync()
                }
                CaptureEmpty.seal(session, it)
            }
        }

        fun read(session: File): CaptureMediaOwner = readOwnerFile(File(session, "owner"))

        fun readOwnerFile(file: File): CaptureMediaOwner = CaptureRecoveryFiles.read(file, ::readCaptureOwner)

        fun readCaptureOwner(input: DataInputStream): CaptureMediaOwner {
            require(input.readInt() == MAGIC)
            val uri = Uri.parse(input.readUTF())
            val owner = CaptureMediaOwner(uri, input.readUTF(), input.readUTF(), input.readLong(), input.readUTF())
            checkUri(uri)
            require(owner.generation > 0 && owner.name.isNotEmpty() && owner.packageName.isNotEmpty())
            return owner
        }

        private fun checkUri(uri: Uri) {
            val id = ContentUris.parseId(uri)
            require(id > 0 && ContentUris.withAppendedId(collection, id) == uri)
        }

        private fun query(context: Context, uri: Uri): CaptureMediaRow {
            checkUri(uri)
            val columns = arrayOf(MediaStore.Video.Media.OWNER_PACKAGE_NAME, MediaStore.Video.Media.GENERATION_ADDED,
                MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.RELATIVE_PATH,
                MediaStore.Video.Media.MIME_TYPE, MediaStore.Video.Media.IS_PENDING)
            val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
            return checkNotNull(context.contentResolver.query(uri, columns, args, null)).use { cursor ->
                check(cursor.moveToFirst())
                check(cursor.getString(PATH_COLUMN) == DIRECTORY && cursor.getString(MIME_COLUMN) == "video/mp4")
                val pending = cursor.getInt(PENDING_COLUMN)
                check(pending in 0..1)
                val row = CaptureMediaRow(checkNotNull(cursor.getString(0)), cursor.getLong(1),
                    checkNotNull(cursor.getString(2)), pending == 1)
                check(!cursor.moveToNext())
                row
            }
        }

        /** Read only the bound file, with bounded buffers and cooperative cancellation between reads. */
        fun fingerprint(context: Context, uri: Uri, checkActive: () -> Unit): CaptureReady {
            val digest = MessageDigest.getInstance("SHA-256")
            var count = 0L
            checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkActive()
                    val size = input.read(buffer)
                    if (size < 0) break
                    digest.update(buffer, 0, size)
                    count = Math.addExact(count, size.toLong())
                }
            }
            return CaptureReady(count, digest.digest().joinToString("") { "%02x".format(it) })
        }
    }
}

/** Queried owner identity and visibility; none of these fields grants live capture permission. */
internal data class CaptureMediaRow(val owner: String, val generation: Long, val name: String, val pending: Boolean)

/** Written before publication so recovery can identify a completed output without replacing it. */
internal data class CaptureReady(val bytes: Long, val sha256: String) {
    fun save(session: File) = CaptureRecoveryFiles.write(File(session, "ready")) {
        it.writeLong(bytes)
        it.writeUTF(sha256)
    }

    companion object {
        fun read(session: File): CaptureReady = CaptureRecoveryFiles.read(File(session, "ready")) {
            val result = CaptureReady(it.readLong(), it.readUTF())
            require(result.bytes > 0 && result.sha256.matches(Regex("[0-9a-f]{64}")))
            result
        }
    }
}
