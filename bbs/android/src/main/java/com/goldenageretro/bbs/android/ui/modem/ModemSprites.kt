/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android.ui.modem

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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Normalized LED center point on a modem base sprite (fractions of width and height). */
internal data class ModemLedAnchor(val label: String, val cx: Float, val cy: Float)

/** Asset keys and sub-pixel measured LED coordinates from `assets/modem/manifest.json`. */
internal object ModemAssetManifest {
    const val HOUSING_FULL_DARK = "modem/housing_full_dark.webp"
    const val FACEPLATE_COMPACT_DARK = "modem/faceplate_compact_dark.webp"
    const val LED_RED_LIT = "modem/led_red_lit.webp"
    const val LED_RED_GLOW = "modem/led_red_glow.webp"
    const val BTN_SPEAKER = "modem/btn_speaker.webp"
    const val BTN_CONNECT = "modem/btn_connect.webp"
    const val BTN_HANGUP = "modem/btn_hangup.webp"
    const val BTN_MINIMIZE = "modem/btn_minimize.webp"
    const val BTN_EXPAND = "modem/btn_expand.webp"
    const val STATUS_BLANK = "modem/status_display_blank.webp"
    const val ICON_PHONE = "modem/icon_phone.webp"
    const val ICON_WAVEFORM = "modem/icon_waveform.webp"
    const val ICON_CONNECTED = "modem/icon_connected.webp"
    const val ICON_DISCONNECTED = "modem/icon_disconnected.webp"

    const val FULL_ASPECT_RATIO = 545f / 226f
    const val FULL_LED_W_FRAC = 0.05872f
    const val FULL_LED_H_FRAC = 0.12832f

    val FULL_LEDS: List<ModemLedAnchor> = listOf(
        ModemLedAnchor("AA", 0.42830f, 0.60190f),
        ModemLedAnchor("CD", 0.50410f, 0.60190f),
        ModemLedAnchor("OH", 0.57970f, 0.60190f),
        ModemLedAnchor("RD", 0.65140f, 0.60190f),
        ModemLedAnchor("SD", 0.72640f, 0.60190f),
        ModemLedAnchor("TR", 0.79820f, 0.60190f),
        ModemLedAnchor("MR", 0.87180f, 0.60190f),
    )

    const val COMPACT_ASPECT_RATIO = 475f / 106f
    const val COMPACT_LED_W_FRAC = 0.08842f
    const val COMPACT_LED_H_FRAC = 0.36792f

    val COMPACT_LEDS: List<ModemLedAnchor> = listOf(
        ModemLedAnchor("AA", 0.11520f, 0.41060f),
        ModemLedAnchor("CD", 0.24720f, 0.41060f),
        ModemLedAnchor("OH", 0.37920f, 0.41060f),
        ModemLedAnchor("RD", 0.51130f, 0.41060f),
        ModemLedAnchor("SD", 0.64330f, 0.41060f),
        ModemLedAnchor("TR", 0.77530f, 0.41060f),
        ModemLedAnchor("MR", 0.90730f, 0.41060f),
    )
}

/** Byte-bounded 8 MiB async LRU cache for vintage Smartmodem RGBA WebP sprites. */
internal object ModemSprites {
    private const val MAX_BYTES = 8 * 1024 * 1024

    private val cache = object : LruCache<String, ImageBitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            (value.width * value.height * 4).coerceAtLeast(1)
    }

    fun getCached(path: String): ImageBitmap? = cache.get(path)

    suspend fun load(context: Context, path: String): ImageBitmap? {
        cache.get(path)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open(path).use { stream ->
                    BitmapFactory.decodeStream(stream)?.asImageBitmap()
                }
            }.getOrNull()?.also { cache.put(path, it) }
        }
    }

    fun evictAll() {
        cache.evictAll()
    }
}

@Composable
internal fun rememberModemSprite(path: String): ImageBitmap? {
    val context = LocalContext.current.applicationContext
    var bitmap by remember(path) { mutableStateOf(ModemSprites.getCached(path)) }
    LaunchedEffect(path) {
        if (bitmap == null) {
            bitmap = ModemSprites.load(context, path)
        }
    }
    return bitmap
}
