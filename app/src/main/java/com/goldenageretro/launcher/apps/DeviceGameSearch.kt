/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.UnifiedProviderPlay
import com.goldenageretro.launcher.text
import com.goldenageretro.persistence.UnifiedProviderTitle
import com.goldenageretro.persistence.UnifiedProviderTitles
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.text.Normalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The provider games for the Library's search (baselines 612, 643, 648). Read once each time the search shows them, off
 * the main thread, visible scope only, so a hidden game is never offered; a failed read finds nothing rather than
 * stopping the search. No cache outlives that showing (audit A-18, INV-603): the old one-minute cache aged on the wall
 * clock and kept a game the person had just hidden.
 */
internal class DeviceGames(titles: List<UnifiedProviderTitle>) {
    private class Entry(val game: UnifiedProviderTitle) {
        val folded = fold(game.title)
    }

    // Stable sorting keeps the provider's original order when two titles fold to the same name.
    private val ordered = titles.map(::Entry).sortedBy { it.folded }

    /** Every word of [words] in the title, ignoring case and accents; at most [MOST] games, in title order. */
    fun matching(words: String): List<UnifiedProviderTitle> {
        val wanted = fold(words).split(' ').filter { it.isNotBlank() }
        if (wanted.isEmpty()) return emptyList()
        val matches = ArrayList<UnifiedProviderTitle>(MOST)
        for (entry in ordered) {
            if (wanted.all { it in entry.folded }) {
                matches.add(entry.game)
                if (matches.size == MOST) break
            }
        }
        return matches
    }

    companion object {
        const val MOST = 8
        private val MARKS = Regex("\\p{Mn}+")
        private val SPACES = Regex("\\s+")

        private fun fold(text: String): String =
            Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase().replace(SPACES, " ").trim()

        suspend fun read(context: Context): DeviceGames? = withContext(Dispatchers.IO) {
            try {
                val titles = UnifiedProviderTitles.read(context)
                if (titles.isEmpty()) null else DeviceGames(titles)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }
}

/**
 * "Also in your library": provider games whose titles match the Library's typed or heard words, each started by a
 * press exactly as its card is ([UnifiedProviderPlay]; INV-501). Shown only when something matches; what happened is
 * said one way, never claimed as playing (INV-552).
 */
@Composable
internal fun DeviceGameMatches(theme: Theme, words: String) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val providerPlay = remember { UnifiedProviderPlay(context) { lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) } }
    val scope = rememberCoroutineScope()
    val games by produceState<DeviceGames?>(null) { value = DeviceGames.read(context) }
    val hits = remember(games, words) { games?.matching(words).orEmpty() }
    var status by remember(words) { mutableStateOf<Int?>(null) }
    if (hits.isEmpty()) return
    Column {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Copy(stringResource(R.string.unified_search_also), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1)
            hits.forEach { game ->
                Action("▶ " + game.title, theme, compact = true) {
                    scope.launch { status = providerPlay.start(game.gameId).text() }
                }
            }
        }
        status?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 2) }
    }
}
