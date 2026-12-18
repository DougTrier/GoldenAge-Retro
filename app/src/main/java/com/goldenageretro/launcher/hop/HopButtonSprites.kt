/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Bounded in-memory cache of The Hop's machined brushed-brass and brushed-obsidian button sprites
 * (`assets/the-hop/buttons/<name>.webp`). Decoded once per asset key and reused across all controls with zero
 * per-frame allocations (`INV-HOP-PERF-002`).
 */
internal object HopButtonSprites {
    private val cache = ConcurrentHashMap<String, ImageBitmap>()
    private val missing = ConcurrentHashMap.newKeySet<String>()

    fun load(context: Context, key: String): ImageBitmap? {
        cache[key]?.let { return it }
        if (key in missing) return null
        val bmp = runCatching {
            context.applicationContext.assets.open("the-hop/buttons/$key.webp").use { stream ->
                BitmapFactory.decodeStream(stream)?.asImageBitmap()
            }
        }.getOrNull()
        if (bmp != null) {
            cache[key] = bmp
            return bmp
        }
        missing.add(key)
        return null
    }

    /** Maps a Hop UI control label to its exact pre-labeled brushed-brass / obsidian sprite key, or null for blank cap. */
    fun spriteKeyForLabel(rawLabel: String): String? {
        val norm = rawLabel.lowercase(Locale.US)
            .replace("▶", "")
            .replace("❚❚", "")
            .replace("■", "")
            .replace("▲", "")
            .replace("▼", "")
            .replace("↻", "")
            .replace("◎", "")
            .replace("⏏", "")
            .replace("🎨", "")
            .replace("✦", "")
            .replace("▣", "")
            .replace("⤢", "")
            .replace("←", "")
            .replace("◀", "")
            .trim()
        return when {
            norm == "play" -> "play"
            norm == "pause" -> "pause"
            norm == "stop" -> "stop"
            norm == "load" -> "load"
            norm == "unload" -> "unload"
            norm == "eject" || norm == "open" -> "eject"
            norm == "prev" || norm == "⏮" -> "prev"
            norm == "next" || norm == "⏭" -> "next"
            norm == "rew" || norm == "rewind" -> "rew"
            norm == "ff" -> "ff"
            norm == "reverse" -> "reverse"
            norm == "cue" -> "cue"
            norm == "flip" || norm.startsWith("flip ") -> "flip"
            norm == "vinyl" -> "vinyl"
            norm == "cd" -> "cd"
            norm == "tape" || norm == "cassette" -> "cassette"
            norm == "33⅓" || norm == "33 1/3" -> "rpm-33"
            norm == "45" -> "rpm-45"
            rawLabel.contains("▲") && norm == "arm" -> "arm-up"
            rawLabel.contains("▼") && norm == "arm" -> "arm-down"
            norm == "crate" || norm == "3d crate" -> "crate"
            norm == "album art" || norm == "media art" -> "album-art"
            norm == "scrape art" -> "scrape-art"
            norm == "overhead" -> "overhead"
            norm == "close-up" || norm == "close up" -> "close-up"
            norm == "showcase" -> "showcase"
            norm == "controls" -> "controls"
            norm == "light" -> "light"
            norm == "zoom" -> "zoom"
            norm == "reset view" -> "reset-view"
            norm == "back" || norm == "back to shelf" -> "back"
            norm == "full screen" || norm == "fullscreen" -> "full-screen"
            else -> null
        }
    }

    fun clear() {
        cache.clear()
        missing.clear()
    }
}

private val ActiveBrassGlowFilter = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            1.14f, 0f, 0f, 0f, 10f,
            0f, 1.12f, 0f, 0f, 8f,
            0f, 0f, 1.02f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ),
    ),
)

/** Renders one machined brushed-brass / obsidian button cap at crisp natural aspect ratio with active gold highlight. */
@Composable
internal fun HopBrassButton(
    text: String,
    active: Boolean,
    height: Dp,
    modifier: Modifier = Modifier,
    fillWidth: Boolean = false,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val labeledKey = remember(text) { HopButtonSprites.spriteKeyForLabel(text) }
    val labeledBmp = remember(labeledKey) { labeledKey?.let { HopButtonSprites.load(context, it) } }
    val shape = RoundedCornerShape(6.dp)
    if (labeledBmp != null) {
        val ratio = (labeledBmp.width.toFloat() / labeledBmp.height.toFloat()).coerceIn(1.3f, 3.8f)
        val sizeMod = if (fillWidth) modifier.height(height) else modifier.height(height).aspectRatio(ratio)
        Box(
            sizeMod
                .clip(shape)
                .then(if (active) Modifier.border(2.dp, Color(0xFFFFDE7A), shape) else Modifier)
                .hopRemoteFocus().clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap = labeledBmp,
                contentDescription = text,
                modifier = Modifier.fillMaxSize(),
                contentScale = if (fillWidth) ContentScale.Fit else ContentScale.FillBounds,
                colorFilter = if (active) ActiveBrassGlowFilter else null,
            )
        }
        return
    }
    val blankKey = if (active) "blank-focus" else "blank-normal"
    val blankBmp = remember(blankKey) { HopButtonSprites.load(context, blankKey) }
    Box(
        modifier
            .height(height)
            .clip(shape)
            .then(if (active) Modifier.border(1.5.dp, Color(0xFFFFDE7A), shape) else Modifier)
            .hopRemoteFocus().clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (blankBmp != null) {
            Image(
                bitmap = blankBmp,
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.FillBounds,
            )
        }
        BasicText(
            text = text,
            modifier = Modifier.padding(horizontal = if (height >= 36.dp) 12.dp else 9.dp),
            maxLines = 1,
            style = TextStyle(
                color = if (active) Color(0xFFFFE49E) else Color(0xFFEDE2CE),
                fontSize = if (height >= 36.dp) 12.sp else 10.5.sp,
                fontWeight = FontWeight.ExtraBold,
            ),
        )
    }
}
