/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.FileNotFoundException

/**
 * Hands out Goldenage's own installed file, read-only, to the app the person chose in Android's share menu (IMP-32.17,
 * baseline 1062, INV-662). Not exported: only an app given a one-time read grant with the share can open it.
 *
 * Every address it is asked for gives that one file: the path is never read, so no address can name another file
 * (Oversecured: decoded path segments led to path traversal), and no folder is exposed (Android: a broad FileProvider
 * path exposes app data). Nothing is copied: the installed file itself is opened. Nothing can be written, created or
 * removed. A copy installed in parts is refused, since its base file alone does not install.
 */
internal class AppPackageProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = AppPackage.MIME

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
        sortOrder: String?): Cursor? {
        val facts = AppPackage.facts(context ?: return null)?.takeUnless { it.split } ?: return null
        val asked = projection?.toList() ?: listOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val columns = asked.filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
        return MatrixCursor(columns.toTypedArray(), 1).apply {
            addRow(columns.map { if (it == OpenableColumns.DISPLAY_NAME) AppPackage.fileName(facts.versionName) else facts.bytes })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (!AppPackage.admitsMode(mode)) throw SecurityException("Goldenage's app file is read-only")
        val facts = AppPackage.facts(context ?: throw FileNotFoundException()) ?: throw FileNotFoundException()
        if (facts.split) throw FileNotFoundException("installed in parts")
        return ParcelFileDescriptor.open(facts.file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}
