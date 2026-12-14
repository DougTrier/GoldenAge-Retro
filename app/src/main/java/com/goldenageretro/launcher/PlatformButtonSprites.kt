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
import androidx.core.content.edit
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.theme.ElementProperty
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * User preference toggling between Polished Neon-Gold buttons/frames (with optional local sprite packs)
 * and Classic minimal text buttons. Persisted immediately with no Save button and live-recomposed.
 */
internal object PlatformButtonStyle {
    private const val PREFS = "platform-button-style"
    private const val KEY_POLISHED = "polished"

    @Volatile private var initialized = false
    private var state by mutableStateOf(true)

    fun isPolished(context: Context): Boolean {
        if (!initialized) {
            val loaded = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_POLISHED, true)
            initialized = true
            if (state != loaded) state = loaded
        }
        return state
    }

    fun setPolished(context: Context, polished: Boolean): Boolean {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putBoolean(KEY_POLISHED, polished)
        }
        initialized = true
        state = polished
        if (!polished) PlatformButtonSprites.evictAll()
        return true
    }

    internal fun resetForTest() {
        initialized = false
        state = true
    }
}

@Composable
internal fun rememberPolishedButtons(): Boolean =
    PlatformButtonStyle.isPolished(LocalContext.current.applicationContext)

/** Text embedded in an image cannot follow larger Android or theme fonts. */
@Composable
internal fun useButtonArtwork(theme: Theme): Boolean =
    rememberPolishedButtons() && !usesEnlargedLabels(theme)

@Composable
internal fun usesEnlargedLabels(theme: Theme): Boolean =
    LocalDensity.current.fontScale > 1f || theme.metric(MetricRole.BODY) > 18f || theme.metric(MetricRole.CAPTION) > 15f

/** True when the user explicitly customized any style property of [element] via the on-device or Web Theme Editor. */
internal fun Theme.hasElementOverride(element: ThemeElement): Boolean =
    ElementProperty.entries.any { elementValue(element, it) != null }

/**
 * Loads Polished Neon-Gold button sprites for sidebar rows, Title Bar tabs, REC jewel, card actions, and dual-screen
 * Command Center decks. Checks optional local user overrides first (`<externalFilesDir>/platform-buttons/<key>.png` or
 * `.webp`) and falls back to the bundled RGBA WebP sprites in `assets/platform-buttons/<key>.webp`, or the built-in
 * procedural Neon-Gold bezel for keys without a sprite.
 */
internal object PlatformButtonSprites {
    private const val FOLDER = "platform-buttons"
    private const val ASSET_STAMP = 1L
    private const val MAX_FILE_BYTES = 2L * 1024L * 1024L
    private const val MAX_SOURCE_DIM = 4096
    private const val MAX_SOURCE_PIXELS = 16_000_000L
    private const val MAX_DECODE_DIM = 512
    private const val MAX_CACHE_KB = 24 * 1024
    private const val MAX_NEGATIVE_ENTRIES = 256
    private val SAFE_KEY = Regex("^[a-z0-9][a-z0-9_-]{0,47}$")

    private data class CachedBitmap(val stamp: Long, val bitmap: ImageBitmap, val sizeKb: Int)

    private val cache = object : LruCache<String, CachedBitmap>(MAX_CACHE_KB) {
        override fun sizeOf(key: String, value: CachedBitmap): Int = value.sizeKb
    }
    private val negativeStamps = LinkedHashMap<String, Long>(64, 0.75f, true)
    @Volatile private var cachedDirPath: String? = null
    @Volatile private var bundledAssetNames: Set<String>? = null

    internal fun directory(context: Context): File? =
        context.applicationContext.getExternalFilesDir(null)?.let { File(it, FOLDER) }?.also {
            cachedDirPath = it.absolutePath
        }

    internal fun evictAll() {
        synchronized(cache) {
            cache.evictAll()
            negativeStamps.clear()
        }
    }

    internal fun trimMemory(level: Int) {
        synchronized(cache) {
            if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
                cache.evictAll()
                negativeStamps.clear()
            } else {
                cache.trimToSize(MAX_CACHE_KB / 2)
            }
        }
    }

    internal fun candidateKeys(accentKey: String?): List<String> {
        val raw = accentKey?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val canonical = SearchLibrary.canonicalSystem(raw).trim().lowercase()
        val out = LinkedHashSet<String>(2)
        if (SAFE_KEY.matches(raw)) out.add(raw)
        if (SAFE_KEY.matches(canonical)) out.add(canonical)
        return out.toList()
    }

    /** Pure in-memory cache lookup; never performs filesystem or StorageManager IPC on the main thread. */
    internal fun peekCached(accentKey: String?): ImageBitmap? {
        val keys = candidateKeys(accentKey)
        if (keys.isEmpty()) return null
        val dirPath = cachedDirPath
        synchronized(cache) {
            if (dirPath != null) {
                for (key in keys) {
                    cache.get("user/$dirPath/$key")?.let { return it.bitmap }
                }
            }
            for (key in keys) {
                cache.get("asset/$key")?.let { return it.bitmap }
            }
        }
        return null
    }

    internal suspend fun load(context: Context, accentKey: String?): ImageBitmap? = withContext(Dispatchers.IO) {
        val keys = candidateKeys(accentKey)
        if (keys.isEmpty()) return@withContext null
        loadUserOverride(context, keys)?.let { return@withContext it }
        loadBundledAsset(context, keys)
    }

    private fun loadUserOverride(context: Context, keys: List<String>): ImageBitmap? {
        val dir = directory(context) ?: return null
        val dirPath = dir.toPath()
        if (!Files.isDirectory(dirPath, LinkOption.NOFOLLOW_LINKS)) return null
        val canonicalDir = runCatching { dir.canonicalFile }.getOrNull() ?: return null
        for (key in keys) {
            val file = listOf("$key.png", "$key.webp").map { File(dir, it) }.firstOrNull {
                Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS)
            } ?: continue
            val cacheKey = "user/${dir.absolutePath}/$key"
            val attrs = runCatching {
                Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            }.getOrNull() ?: continue
            if (!attrs.isRegularFile || attrs.isSymbolicLink) continue
            val stamp = attrs.lastModifiedTime().toMillis()
            val hit = synchronized(cache) {
                val cached = cache.get(cacheKey)
                when {
                    cached != null && cached.stamp == stamp -> cached.bitmap
                    negativeStamps[cacheKey] == stamp -> null
                    else -> Unit
                }
            }
            if (hit is ImageBitmap) return hit
            if (hit == null) continue
            val decoded = if (isContainedInDir(file, canonicalDir)) decodeBoundedFile(file, attrs.size()) else null
            storeCacheResult(cacheKey, stamp, decoded)
            if (decoded != null) return decoded.first
        }
        return null
    }

    private fun loadBundledAsset(context: Context, keys: List<String>): ImageBitmap? {
        val assets = context.applicationContext.assets
        val available = bundledAssetNames ?: runCatching {
            assets.list(FOLDER)?.toHashSet().orEmpty()
        }.getOrDefault(emptySet()).also { bundledAssetNames = it }
        if (available.isEmpty()) return null
        for (key in keys) {
            val fileName = "$key.webp"
            if (fileName !in available) continue
            val cacheKey = "asset/$key"
            val hit = synchronized(cache) {
                val cached = cache.get(cacheKey)
                when {
                    cached != null -> cached.bitmap
                    negativeStamps[cacheKey] == ASSET_STAMP -> null
                    else -> Unit
                }
            }
            if (hit is ImageBitmap) return hit
            if (hit == null) continue
            val bytes = runCatching {
                assets.open("$FOLDER/$fileName").use { readStreamBounded(it, 64 * 1024) }
            }.getOrNull()
            val decoded = bytes?.let(::decodeBoundedBytes)
            storeCacheResult(cacheKey, ASSET_STAMP, decoded)
            if (decoded != null) return decoded.first
        }
        return null
    }

    private fun storeCacheResult(cacheKey: String, stamp: Long, decoded: Pair<ImageBitmap, Int>?) {
        synchronized(cache) {
            if (decoded != null) {
                negativeStamps.remove(cacheKey)
                cache.put(cacheKey, CachedBitmap(stamp, decoded.first, decoded.second))
            } else {
                cache.remove(cacheKey)
                if (negativeStamps.size >= MAX_NEGATIVE_ENTRIES) {
                    negativeStamps.entries.firstOrNull()?.let { negativeStamps.remove(it.key) }
                }
                negativeStamps[cacheKey] = stamp
            }
        }
    }

    private fun isContainedInDir(file: File, canonicalDir: File): Boolean =
        runCatching { file.canonicalFile.parentFile == canonicalDir }.getOrDefault(false)

    private fun readStreamBounded(input: java.io.InputStream, initialCapacity: Int): ByteArray? {
        val out = ByteArrayOutputStream(initialCapacity.coerceIn(4096, 64 * 1024))
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > MAX_FILE_BYTES) return null
            out.write(buf, 0, read)
        }
        return if (total <= 0L) null else out.toByteArray()
    }

    private fun readBoundedBytes(file: File, expectedSize: Long): ByteArray? {
        if (expectedSize <= 0L || expectedSize > MAX_FILE_BYTES) return null
        return runCatching {
            Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS).use { input ->
                readStreamBounded(input, expectedSize.toInt())
            }
        }.getOrNull()
    }

    private fun decodeBoundedFile(file: File, expectedSize: Long): Pair<ImageBitmap, Int>? =
        readBoundedBytes(file, expectedSize)?.let(::decodeBoundedBytes)

    private fun decodeBoundedBytes(bytes: ByteArray): Pair<ImageBitmap, Int>? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0 || width > MAX_SOURCE_DIM || height > MAX_SOURCE_DIM ||
            width.toLong() * height.toLong() > MAX_SOURCE_PIXELS) {
            null
        } else {
            var sample = 1
            while (width / sample > MAX_DECODE_DIM || height / sample > MAX_DECODE_DIM) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (bmp == null) null else bmp.asImageBitmap() to (bmp.allocationByteCount / 1024).coerceAtLeast(1)
        }
    } catch (_: OutOfMemoryError) {
        synchronized(cache) { cache.trimToSize(MAX_CACHE_KB / 2) }
        null
    } catch (_: Throwable) {
        null
    }
}

@Composable
internal fun rememberPlatformButtonSprite(accentKey: String?, enabled: Boolean = true): ImageBitmap? {
    val polished = rememberPolishedButtons()
    if (!enabled || !polished || accentKey.isNullOrBlank()) return null
    val context = LocalContext.current.applicationContext
    // A reused control (such as Record becoming Stop) must drop the previous action's image immediately.
    var loaded by remember(accentKey, context) { mutableStateOf(PlatformButtonSprites.peekCached(accentKey)) }
    LaunchedEffect(accentKey, context) {
        loaded = PlatformButtonSprites.load(context, accentKey)
    }
    return loaded
}
