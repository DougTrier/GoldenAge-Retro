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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

/**
 * The second screen's game wall (IMP-32.06, baseline 1088): off by default, chosen on the Panels page. While nothing
 * else is open on the second screen, it shows a still wall of covers, the most recently played first, then the rest of
 * the library; it takes no keys or touches and plays nothing. With no games it shows the logo, as before, and a
 * one-screen device never shows it (INV-708).
 */
internal object CompanionWall {
    private const val PREFS = "companion-wall"
    private const val ON = "wall"
    const val MAX = 40
    private val state = MutableStateFlow<Boolean?>(null)

    fun on(context: Context): Boolean = state.value
        ?: context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ON, false)
            .also { state.compareAndSet(null, it) }

    /** Keeps the choice; the screens change only once it is written. */
    fun set(context: Context, on: Boolean): Boolean {
        val written = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ON, on).commit()
        if (written) state.value = on
        return written
    }

    /** For tests: forget the remembered choice. */
    internal fun forget() { state.value = null }

    @Composable
    fun rememberOn(): Boolean {
        on(LocalContext.current)
        val shown by state.collectAsState()
        return shown == true
    }

    /** Most recently played first, then the library in its own order, each game once, at most [MAX]. */
    fun order(recent: List<String>, library: List<String>): List<String> = (recent + library).distinct().take(MAX)

    /** The wall's games, read from play history and the visible library; empty when neither can be read. */
    suspend fun read(context: Context): List<String> {
        val recent = try {
            GameLaunches.open(context).history().recentlyPlayed(MAX).map { it.gameId }
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
        val library = try {
            RandomGameEngine.pool(context).map { it.id }
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
        return order(recent, library)
    }
}

/** The wall itself: a fixed grid of covers that fills the screen, or [empty] when there are no games to show. */
@Composable
internal fun CompanionWallScreen(theme: Theme, empty: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val games by produceState<List<String>?>(null) { value = withContext(Dispatchers.IO) { CompanionWall.read(context) } }
    com.goldenageretro.launcher.appearance.WallThemeViewPrivacy(games)
    val shown = games
    if (shown == null) return
    if (shown.isEmpty()) { empty(); return }
    CompanionWallGrid(theme, shown)
}

@Composable
internal fun CompanionWallGrid(theme: Theme, games: List<String>) {
    val art = GameArt.shared(LocalContext.current.applicationContext)
    BoxWithConstraints(Modifier.fillMaxSize().background(theme.ink(ColorRole.BACKGROUND)).testTag(WALL_TAG)) {
        val columns = (maxWidth.value / WALL_CELL_DP).toInt().coerceAtLeast(3)
        LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxSize().padding(6.dp), userScrollEnabled = false) {
            items(games, key = { it }) { id -> WallCover(theme, art, id) }
        }
    }
}

@Composable
private fun WallCover(theme: Theme, art: GameArt, id: String) {
    var width by remember { mutableIntStateOf(0) }
    val card by produceState<com.goldenageretro.launcher.art.GameCardArt?>(null, id, width) {
        if (width > 0) value = art.cardOrEmpty(id, width)
    }
    Box(Modifier.padding(4.dp).aspectRatio(0.72f).clip(RoundedCornerShape(6.dp)).background(theme.glass())
        .onSizeChanged { width = it.width }.testTag(WALL_COVER_TAG)) {
        card?.picture?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

internal const val WALL_TAG = "companion-wall"
internal const val WALL_COVER_TAG = "companion-wall-cover"
private const val WALL_CELL_DP = 120f
