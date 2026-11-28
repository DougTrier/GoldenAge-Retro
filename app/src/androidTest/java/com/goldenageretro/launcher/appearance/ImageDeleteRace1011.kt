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
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal

/** Test-only boundary: preserve production query/delete arguments and mutate the generated row at deletion. */
internal class ImageDeleteRace1011(private val actual: ContentResolver, private val target: Uri,
    private val beforeDelete1011: () -> Unit) : ContentProvider() {
    val resolver: ContentResolver = ContentResolver.wrap(this)
    var calls = 0
        private set

    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null
    override fun query(uri: Uri, projection: Array<out String>?, queryArgs: Bundle?,
        cancellationSignal: CancellationSignal?): Cursor? = actual.query(uri, projection, queryArgs, cancellationSignal)

    override fun delete(uri: Uri, extras: Bundle?): Int {
        require(uri == target)
        calls++
        beforeDelete1011()
        return actual.delete(uri, extras)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = unsupported1011()
    override fun insert(uri: Uri, values: ContentValues?): Uri? = unsupported1011()
    override fun update(uri: Uri, values: ContentValues?, selection: String?,
        selectionArgs: Array<out String>?): Int = unsupported1011()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = unsupported1011()
    private fun unsupported1011(): Nothing = throw UnsupportedOperationException("Unsupported proof boundary1011")
}
