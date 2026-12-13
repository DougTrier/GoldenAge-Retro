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
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.theme.ElementProperty
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * User preference toggling between Polished Neon-Gold buttons/frames (with optional local sprite packs)
 * and Classic minimal text buttons. Persisted immediately with no Save button and live-recomposed.
 */
internal object PlatformButtonStyle {
    private const val PREFS = "platform-button-style"
    private const val KEY_POLISHED = "polished"

    private var cached by mutableStateOf<Boolean?>(null)

    fun isPolished(context: Context): Boolean {
        cached?.let { return it }
        val loaded = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_POLISHED, true)
        cached = loaded
        return loaded
    }

    fun setPolished(context: Context, polished: Boolean): Boolean {
        val kept = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_POLISHED, polished)
            .commit()
        if (kept) cached = polished
        return kept
    }

    internal fun resetForTest() {
        cached = null
    }
}

@Composable
internal fun rememberPolishedButtons(): Boolean = PlatformButtonStyle.isPolished(LocalContext.current)

/** True when the user explicitly customized any style property of [element] via the on-device or Web Theme Editor. */
internal fun Theme.hasElementOverride(element: ThemeElement): Boolean =
    ElementProperty.entries.any { elementValue(element, it) != null }

/**
 * Loads optional user-supplied platform button graphics from app-private external storage
 * (`<externalFilesDir>/platform-buttons/<platform-key>.png`). No third-party artwork is
 * bundled in the APK; when a key has no user file, callers render the built-in procedural bezel.
 */
internal object PlatformButtonSprites {
    private const val FOLDER = "platform-buttons"
    private const val MAX_FILE_BYTES = 2L * 1024L * 1024L
    private const val MAX_DECODE_DIM = 1024
    private const val CACHE_ENTRIES = 160
    private val SAFE_KEY = Regex("^[a-z0-9][a-z0-9_-]{0,47}$")

    private data class CachedEntry(val stamp: Long, val bitmap: ImageBitmap?)

    private val cache = object : LruCache<String, CachedEntry>(CACHE_ENTRIES) {}

    internal fun directory(context: Context): File? =
        context.getExternalFilesDir(null)?.let { File(it, FOLDER) }

    internal fun candidateKeys(accentKey: String?): List<String> {
        val raw = accentKey?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val canonical = SearchLibrary.canonicalSystem(raw).trim().lowercase()
        val out = LinkedHashSet<String>(2)
        if (SAFE_KEY.matches(raw)) out.add(raw)
        if (SAFE_KEY.matches(canonical)) out.add(canonical)
        return out.toList()
    }

    internal fun peekCached(context: Context, accentKey: String?): ImageBitmap? {
        val dir = directory(context) ?: return null
        for (key in candidateKeys(accentKey)) {
            val cacheKey = "${dir.absolutePath}/$key"
            val hit = synchronized(cache) { cache.get(cacheKey) }
            if (hit?.bitmap != null) return hit.bitmap
        }
        return null
    }

    internal suspend fun load(context: Context, accentKey: String?): ImageBitmap? = withContext(Dispatchers.IO) {
        val dir = directory(context) ?: return@withContext null
        if (!dir.isDirectory) return@withContext null
        for (key in candidateKeys(accentKey)) {
            val file = File(dir, "$key.png")
            val cacheKey = "${dir.absolutePath}/$key"
            val exists = file.isFile
            val stamp = if (exists) file.lastModified() else -1L
            val cached = synchronized(cache) { cache.get(cacheKey) }
            if (cached != null && cached.stamp == stamp) {
                if (cached.bitmap != null) return@withContext cached.bitmap
                continue
            }
            val decoded = if (exists) decodeBounded(file) else null
            synchronized(cache) { cache.put(cacheKey, CachedEntry(stamp, decoded)) }
            if (decoded != null) return@withContext decoded
        }
        null
    }

    private fun decodeBounded(file: File): ImageBitmap? {
        val len = file.length()
        if (len <= 0L || len > MAX_FILE_BYTES) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > MAX_DECODE_DIM || bounds.outHeight / sample > MAX_DECODE_DIM) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return runCatching {
            BitmapFactory.decodeFile(file.absolutePath, opts)?.asImageBitmap()
        }.getOrNull()
    }
}

@Composable
internal fun rememberPlatformButtonSprite(accentKey: String?, enabled: Boolean = true): ImageBitmap? {
    val polished = rememberPolishedButtons()
    if (!enabled || !polished || accentKey.isNullOrBlank()) return null
    val context = LocalContext.current
    val initial = PlatformButtonSprites.peekCached(context, accentKey)
    val loaded by produceState(initialValue = initial, key1 = accentKey, key2 = context) {
        value = PlatformButtonSprites.load(context, accentKey)
    }
    return loaded
}
