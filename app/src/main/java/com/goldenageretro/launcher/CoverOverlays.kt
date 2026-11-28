/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.goldenageretro.launcher.appearance.AppearancePictures
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.GameEdits
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Cartridge and case overlays (IMP-32.09): the picture drawn over a game's cover, the game's own before its platform's
 * (INV-695). Decoded at the cover's width and kept in a small memory cache, so a grid of one platform decodes its frame
 * once (INV-696).
 */
internal object CoverOverlays {
    private val cache = android.util.LruCache<String, ImageBitmap>(CACHE)

    /** The overlay for [game] at [widthPx]: its own, else its platform's in [theme], else none. */
    suspend fun picture(context: Context, game: LibraryGamePreview, theme: Theme, widthPx: Int, version: Long): ImageBitmap? =
        withContext(Dispatchers.IO) {
            val id = game.gameId.toString()
            val own = GameEdits(context).overlayFile(id)
            val hash = if (own == null) theme.overlay(game.platformId) ?: return@withContext null else null
            val key = if (own != null) "game:$id:$widthPx:$version" else "platform:$hash:$widthPx"
            cache.get(key) ?: run {
                val bitmap = if (own != null) decode(own, widthPx) else AppearancePictures.derived(context, checkNotNull(hash), widthPx)
                bitmap?.asImageBitmap()?.also { cache.put(key, it) }
            }
        }

    /** Which overlay [game] takes: "game", "platform" or null; the order drawn (INV-695). */
    fun source(context: Context, game: LibraryGamePreview, theme: Theme): String? = when {
        GameEdits(context).overlayFile(game.gameId.toString()) != null -> "game"
        theme.overlay(game.platformId) != null -> "platform"
        else -> null
    }

    private fun decode(file: java.io.File, widthPx: Int): android.graphics.Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= widthPx.coerceAtLeast(1)) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (_: Exception) { null }

    private const val CACHE = 24
}

/** [game]'s overlay drawn over its cover, filling the cover's box; nothing when it has none (INV-696). */
@Composable
internal fun CoverOverlay(theme: Theme, game: LibraryGamePreview, art: GameArt, widthPx: Int) {
    val context = LocalContext.current.applicationContext
    val id = game.gameId.toString()
    val version = art.version(id)
    val picture by produceState<ImageBitmap?>(null, id, widthPx, version, theme.overlay(game.platformId)) {
        value = if (widthPx > 0) CoverOverlays.picture(context, game, theme, widthPx, version) else null
    }
    picture?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
}
