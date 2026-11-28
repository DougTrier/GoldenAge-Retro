/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.faulty.emulator

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import java.io.File

/**
 * Every receipt the fixture's entry points have written so far, one row per line, read-only (baseline 529).
 *
 * The launcher test reads receipts here rather than through a shell: a provider that cannot be reached answers null
 * and the test fails as a prerequisite, so an unreadable receipt is never mistaken for a game that never arrived. It
 * runs in the fixture's main process, apart from the crashing and the hanging entry points.
 */
class ReceiptsProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
        sortOrder: String?): Cursor {
        val rows = MatrixCursor(arrayOf(COLUMN))
        val file = File(checkNotNull(context).filesDir, FaultyActivity.RECEIPTS)
        if (file.exists()) file.readLines().forEach { rows.addRow(arrayOf(it)) }
        return rows
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("read-only")

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("read-only")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("read-only")

    private companion object {
        const val COLUMN = "receipt"
    }
}
