/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.GameTitles
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.transfer.Receiving
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.LibraryGamePreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only actual native local cards, not private provider rows or search/voice/modal contents, become choices. */
@Composable
internal fun LibraryThemeDetailsOffers(content: ThemeLibraryContent) {
    val host = LocalThemeContextHost.current ?: return
    val receiving by ComputerThemeEditor.now.collectAsState()
    if (receiving !is Receiving.Open) return
    val context = LocalContext.current.applicationContext
    val foreground = rememberDetailsSourceForeground()
    val scope = rememberCoroutineScope()
    val eligible = content.detailsSafe()
    DisposableEffect(host, context, content.cards, eligible, foreground) {
        val producer = host.detailsPreview.offers.producer()
        val job = scope.launch { observeLibraryDetails(context, host, content, foreground, producer) }
        onDispose { producer.close(); job.cancel() }
    }
}

private suspend fun observeLibraryDetails(context: Context, host: ThemeContextHost, content: ThemeLibraryContent,
    foreground: StateFlow<Boolean>, producer: ThemeDetailsOffers.Producer) {
    try {
        detailsSourceActive(host, foreground).collectLatest { active ->
            producer.publish(emptyList()) { false }
            if (active && content.detailsSafe()) certifyLibraryDetails(context, content.cards, producer)
        }
    } catch (cancelled: CancellationException) { throw cancelled }
      catch (_: Exception) { producer.publish(emptyList()) { false } }
}

private suspend fun certifyLibraryDetails(context: Context, games: List<LibraryGamePreview>,
    producer: ThemeDetailsOffers.Producer) {
    val shelf = LibraryShelf.open(context)
    val launches = GameLaunches.open(context)
    shelf.changeHints().collectLatest {
        producer.publish(emptyList()) { false }
        val proof = withContext(Dispatchers.IO) {
            val candidates = games.map { game ->
                val title = GameTitles.clean(game.title.orEmpty()).ifBlank {
                    context.getString(R.string.theme_details_untitled)
                }
                ThemeDetailsCandidate(game, detailsChoiceLabel(title))
            }
            proveThemeDetailsSources(candidates, { launches.source(it) is LaunchSource.Ready }, shelf::changeStamp)
        }
        currentCoroutineContext().ensureActive()
        proof?.let { producer.publish(it.candidates, it.current) }
    }
}

/** New focus/lifecycle observations recertify rather than reviving an earlier suspended source lease. */
@Composable
internal fun rememberDetailsSourceForeground(): StateFlow<Boolean> {
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val foreground = remember(view, lifecycle) { MutableStateFlow(false) }
    DisposableEffect(view, lifecycle, foreground) {
        val lease = observeThemeViewPresence(view, lifecycle, show = { foreground.value = it })
        onDispose { lease.close() }
    }
    return foreground
}

internal fun detailsSourceActive(host: ThemeContextHost, foreground: StateFlow<Boolean>): Flow<Boolean> = combine(
    ComputerThemeEditor.now, ThemeContexts.registry.registrations, foreground) { receiving, root, visible ->
    receiving is Receiving.Open && root?.host === host && visible
}.distinctUntilChanged()
