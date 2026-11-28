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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.LibraryShelf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class ThemeDetailsSourceStatus { CHECKING, READY, UNAVAILABLE }

/** One selected native value, current foreground root and live source proof; no inner window is recorded. */
@Composable
internal fun DetailsSourcePrivacy(host: ThemeContextHost, selection: ThemeDetailsSelection,
    content: @Composable (ThemeViewPrivacy, ThemeDetailsSourceStatus) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val foreground = rememberDetailsSourceForeground()
    val privacy = remember(host, selection) { ThemeViewPrivacy() }
    var status by remember(host, selection) { mutableStateOf(ThemeDetailsSourceStatus.CHECKING) }
    DisposableEffect(context, host, selection, privacy, foreground) {
        val producer = privacy.producer()
        val job = scope.launch {
            observeSelectedDetails(context, host, selection, foreground, producer) { status = it }
        }
        onDispose { producer.close(); selection.withhold(); job.cancel() }
    }
    content(privacy, status)
}

private suspend fun observeSelectedDetails(context: Context, host: ThemeContextHost, selection: ThemeDetailsSelection,
    foreground: StateFlow<Boolean>, producer: ThemeViewPrivacy.Producer, status: (ThemeDetailsSourceStatus) -> Unit) {
    try {
        detailsSourceActive(host, foreground).collectLatest { active ->
            producer.publish(false); selection.withhold(); status(ThemeDetailsSourceStatus.CHECKING)
            if (active) certifySelectedDetails(context, host, selection, producer, status)
        }
    } catch (cancelled: CancellationException) { throw cancelled }
      catch (_: Exception) {
        producer.publish(false); selection.withhold(); status(ThemeDetailsSourceStatus.UNAVAILABLE)
    }
}

private suspend fun certifySelectedDetails(context: Context, host: ThemeContextHost, selection: ThemeDetailsSelection,
    producer: ThemeViewPrivacy.Producer, status: (ThemeDetailsSourceStatus) -> Unit) {
    val shelf = LibraryShelf.open(context)
    val launches = GameLaunches.open(context)
    shelf.changeHints().collectLatest {
        producer.publish(false); selection.withhold(); status(ThemeDetailsSourceStatus.CHECKING)
        val proof = withContext(Dispatchers.IO) {
            proveThemeDetailsSources(listOf(ThemeDetailsCandidate(selection.game, selection.label)),
                { launches.source(it) is LaunchSource.Ready }, shelf::changeStamp)
        }
        currentCoroutineContext().ensureActive()
        if (proof?.candidates?.size == 1 && selectedDetailsCurrent(host, selection)) {
            selection.certify(proof.current)
            val live: suspend () -> Boolean = {
                selectedDetailsCurrent(host, selection) && selection.permitted() && selectedDetailsCurrent(host, selection)
            }
            if (live()) {
                producer.publishVerified(live); status(ThemeDetailsSourceStatus.READY)
            } else status(ThemeDetailsSourceStatus.UNAVAILABLE)
        } else status(ThemeDetailsSourceStatus.UNAVAILABLE)
    }
}

private fun selectedDetailsCurrent(host: ThemeContextHost, selection: ThemeDetailsSelection): Boolean =
    ThemeContexts.registry.current() === host && host.detailsPreview.selection === selection &&
        host.snapshot()?.context == ThemeContext.DETAILS
