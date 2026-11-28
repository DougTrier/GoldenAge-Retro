/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.content.Context
import android.graphics.Bitmap
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.AppearancePictures
import com.goldenageretro.launcher.appearance.ThemePictureCatalog
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection

/** An authorized target/revision readout, never an arbitrary stored hash, source-file download or live screen view. */
internal object ThemePictureThumbnail {
    fun read(context: Context, generation: Long, request: Request,
        state: () -> com.goldenageretro.launcher.appearance.ThemeWorkspaceState? = {
            Appearance.workspaceState(generation)
        }): Response {
        val key = request.query("key") ?: return refused()
        val revision = request.query("revision")?.takeIf { it.matches(Regex("[0-9]{1,19}")) }?.toLongOrNull()
        val before = state()
        val hash = before?.takeIf { it.revision == revision }?.let { ThemePictureCatalog.hash(it.look, key) }
        return if (hash == null) refused() else make(context, key, checkNotNull(revision), hash, state)
    }

    private fun make(context: Context, key: String, revision: Long, hash: String,
        state: () -> com.goldenageretro.launcher.appearance.ThemeWorkspaceState?): Response {
        val bitmap = if (AppearancePictures.original(context, hash) != null)
            AppearancePictures.derived(context, hash, THUMBNAIL_SIDE) else null
        if (bitmap == null) return refused()
        val png = try { ByteArrayOutputStream().also {
            check(bitmap.width <= THUMBNAIL_SIDE && bitmap.height <= THUMBNAIL_SIDE)
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }.toByteArray() } finally { bitmap.recycle() }
        val after = state()
        val current = after?.takeIf { it.revision == revision }?.let {
            ThemePictureCatalog.hash(it.look, key) == hash
        } == true
        return if (current && png.size <= MAX_THUMBNAIL_BYTES) Response(HttpURLConnection.HTTP_OK, "image/png", png)
            else refused()
    }

    private fun refused(): Response = Response.text(HttpURLConnection.HTTP_CONFLICT, "Picture preview unavailable")
    private const val THUMBNAIL_SIDE = 256
    private const val MAX_THUMBNAIL_BYTES = 1024 * 1024
}
