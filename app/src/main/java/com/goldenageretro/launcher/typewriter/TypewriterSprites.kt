/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.typewriter

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Deterministic relative asset paths inside `assets/typewriter/`. */
internal object TypewriterAssetKeys {
    const val CHASSIS_FULL = "housing/chassis_full.webp"
    const val COMPACT_BEZEL = "housing/compact_bezel.webp"
    const val CARRIAGE_PAPER_FULL = "housing/carriage_paper_full.webp"
    const val BASKET_OPEN = "housing/basket_open.webp"

    const val ROUND_NORMAL = "keycaps/round_normal.webp"
    const val ROUND_FOCUSED = "keycaps/round_focused.webp"
    const val ROUND_PRESSED = "keycaps/round_pressed.webp"
    const val ROUND_STEM = "keycaps/round_stem.webp"

    const val NARROW_NORMAL = "keycaps/narrow_normal.webp"
    const val NARROW_FOCUSED = "keycaps/narrow_focused.webp"
    const val NARROW_PRESSED = "keycaps/narrow_pressed.webp"

    const val WIDE_NORMAL = "keycaps/wide_normal.webp"
    const val WIDE_FOCUSED = "keycaps/wide_focused.webp"
    const val WIDE_PRESSED = "keycaps/wide_pressed.webp"

    const val SEARCH_NORMAL = "keycaps/search_normal.webp"
    const val SEARCH_FOCUSED = "keycaps/search_focused.webp"
    const val SEARCH_PRESSED = "keycaps/search_pressed.webp"

    const val SPACE_NORMAL = "keycaps/space_normal.webp"
    const val SPACE_FOCUSED = "keycaps/space_focused.webp"
    const val SPACE_PRESSED = "keycaps/space_pressed.webp"

    const val UTILITY_NORMAL = "keycaps/utility_normal.webp"
    const val UTILITY_FOCUSED = "keycaps/utility_focused.webp"
    const val UTILITY_PRESSED = "keycaps/utility_pressed.webp"

    const val TYPEBAR_CURVED = "mechanisms/typebar_curved.webp"
    const val TYPEBAR_STRAIGHT = "mechanisms/typebar_straight.webp"
    const val RETURN_LEVER = "mechanisms/return_lever.webp"
    const val BELL_REST = "mechanisms/bell_rest.webp"
    const val BELL_RING = "mechanisms/bell_ring.webp"
    const val BELL_HAMMER = "mechanisms/bell_hammer.webp"
    const val RIBBON_BLACK_RED = "mechanisms/ribbon_black_red.webp"
    const val RIBBON_GUIDE_REST = "mechanisms/ribbon_guide_rest.webp"
    const val RIBBON_GUIDE_LIFT = "mechanisms/ribbon_guide_lift.webp"

    const val PAPER_STRIP = "paper/paper_strip.webp"
    const val ICON_RETURN = "controls/icon_return.webp"
    const val ICON_KEYBOARD = "controls/icon_keyboard.webp"

    val ESSENTIAL_PRELOAD = listOf(
        CARRIAGE_PAPER_FULL,
        COMPACT_BEZEL,
        BASKET_OPEN,
        ROUND_NORMAL,
        ROUND_FOCUSED,
        ROUND_PRESSED,
        NARROW_NORMAL,
        NARROW_FOCUSED,
        NARROW_PRESSED,
        WIDE_NORMAL,
        WIDE_FOCUSED,
        WIDE_PRESSED,
        SEARCH_NORMAL,
        SEARCH_FOCUSED,
        SEARCH_PRESSED,
        SPACE_NORMAL,
        SPACE_FOCUSED,
        SPACE_PRESSED,
        UTILITY_NORMAL,
        UTILITY_FOCUSED,
        UTILITY_PRESSED,
        TYPEBAR_CURVED,
        TYPEBAR_STRAIGHT,
        RETURN_LEVER,
        BELL_REST,
        BELL_RING,
        RIBBON_BLACK_RED,
        RIBBON_GUIDE_REST,
        RIBBON_GUIDE_LIFT,
    )
}

/**
 * Memory-bounded cache of decoded mechanical typewriter sprites.
 * Never performs disk I/O on the main thread; corrupt or missing assets cleanly yield null
 * so procedural seafoam/ivory fallback rendering keeps the keyboard 100% functional.
 */
internal object TypewriterSprites {
    private const val ASSET_ROOT = "typewriter"
    private const val CACHE_MAX_BYTES = 12 * 1024 * 1024
    private const val MAX_FILE_BYTES = 2 * 1024 * 1024
    private const val MAX_DECODE_DIM = 768

    private class Entry(val bitmap: ImageBitmap?, val byteCount: Int)

    private val cache = object : LruCache<String, Entry>(CACHE_MAX_BYTES) {
        override fun sizeOf(key: String, value: Entry): Int = value.byteCount.coerceAtLeast(1)
    }

    fun peekCached(relativePath: String): ImageBitmap? = synchronized(cache) {
        cache.get(relativePath)?.bitmap
    }

    fun evictAll() {
        synchronized(cache) { cache.evictAll() }
    }

    suspend fun preloadEssential(context: Context) {
        val app = context.applicationContext
        withContext(Dispatchers.IO) {
            for (key in TypewriterAssetKeys.ESSENTIAL_PRELOAD) {
                if (peekCached(key) == null) loadInternal(app, key)
            }
        }
    }

    suspend fun load(context: Context, relativePath: String): ImageBitmap? {
        synchronized(cache) {
            cache.get(relativePath)?.let { return it.bitmap }
        }
        return withContext(Dispatchers.IO) { loadInternal(context.applicationContext, relativePath) }
    }

    private fun loadInternal(context: Context, relativePath: String): ImageBitmap? {
        val decoded = runCatching {
            context.assets.open("$ASSET_ROOT/$relativePath").use { decodeBounded(it) }
        }.getOrNull()
        val img = decoded?.asImageBitmap()
        val bytes = decoded?.allocationByteCount ?: 1
        synchronized(cache) { cache.put(relativePath, Entry(img, bytes)) }
        return img
    }

    private fun decodeBounded(stream: InputStream): android.graphics.Bitmap? {
        val raw = readBounded(stream) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0 || w > 2048 || h > 2048) return null
        var sample = 1
        while (w / sample > MAX_DECODE_DIM || h / sample > MAX_DECODE_DIM) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
        }
        return try {
            BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
        } catch (_: OutOfMemoryError) {
            evictAll()
            null
        }
    }

    private fun readBounded(stream: InputStream): ByteArray? {
        val out = ByteArrayOutputStream(32 * 1024)
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            total += n
            if (total > MAX_FILE_BYTES) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}

@Composable
internal fun rememberTypewriterSprite(relativePath: String): ImageBitmap? {
    val context = LocalContext.current.applicationContext
    var bitmap by remember(relativePath, context) { mutableStateOf(TypewriterSprites.peekCached(relativePath)) }
    LaunchedEffect(relativePath, context) {
        if (bitmap == null) {
            bitmap = TypewriterSprites.load(context, relativePath)
        }
    }
    return bitmap
}
