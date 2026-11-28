/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.goldenageretro.launcher.CompanionWall
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.LibraryChange
import com.goldenageretro.persistence.LibraryChangeRead
import com.goldenageretro.persistence.LibraryChangeStamp
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.launcher.transfer.Receiving
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

internal val LocalThemeWallPrivacy = compositionLocalOf<ThemeViewPrivacy?> { null }

/** The actual wall's ordered IDs only. No package query, provider icon or off-device identifier list. */
internal suspend fun wallThemeSourcesAllowed(games: List<String>?, source: suspend (String) -> LaunchSource): Boolean {
    val admitted = games?.takeIf { it.size <= CompanionWall.MAX && it.distinct().size == it.size }
        ?.takeIf { it.all { id -> id.isNotBlank() && id.length <= MAX_GAME_ID } } ?: return false
    return try {
        admitted.all { source(it) is LaunchSource.Ready }
    } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
}

/** No additional source read outside the editor; loading/disposed/unknown producers remain nonrecordable. */
@Composable
internal fun WallThemeViewPrivacy(games: List<String>?) {
    val privacy = LocalThemeWallPrivacy.current ?: return
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    DisposableEffect(context, privacy, games) {
        val producer = privacy.producer()
        val job = scope.launch { observeWallProof(context, games, privacy, producer) }
        onDispose { producer.close(); job.cancel() }
    }
}

/** Hints are not authority. Revoke first, then certify the same actual IDs under a stable committed stamp. */
private suspend fun observeWallProof(context: android.content.Context, games: List<String>?,
    privacy: ThemeViewPrivacy, producer: ThemeViewPrivacy.Producer) {
    try {
        val active = combine(ComputerThemeEditor.now, ThemeContexts.registry.registrations) { receiving, root ->
            receiving is Receiving.Open && root?.wallPrivacy === privacy
        }
        observeWallProofWhileActive(active, producer) { certifyWallChanges(context, games, producer) }
    } catch (cancelled: CancellationException) { throw cancelled }
      catch (_: Exception) { producer.publish(false) }
}

/** Session/root changes cancel even while a stopped native composition has not yet disposed its effects. */
internal suspend fun observeWallProofWhileActive(active: Flow<Boolean>, producer: ThemeViewPrivacy.Producer,
    observe: suspend () -> Unit) {
    try {
        active.distinctUntilChanged().collectLatest { live ->
            producer.publish(false)
            if (live) observe()
        }
    } finally { producer.publish(false) }
}

private suspend fun certifyWallChanges(context: android.content.Context, games: List<String>?,
    producer: ThemeViewPrivacy.Producer) {
    val shelf = LibraryShelf.open(context)
    val launches = GameLaunches.open(context)
    shelf.changeHints().collectLatest {
        producer.publish(false)
        val proof = withContext(Dispatchers.IO) { wallThemeProof(games, launches::source, shelf::changeStamp) }
        currentCoroutineContext().ensureActive()
        proof?.let(producer::publishVerified)
    }
}

/** Only fixed-size trusted stamp reads run per frame; the forty source reads occur once per admission/hint. */
internal suspend fun wallThemeProof(games: List<String>?, source: suspend (String) -> LaunchSource,
    stamp: suspend () -> LibraryChangeRead): (suspend () -> Boolean)? = try {
    val before = (stamp() as? LibraryChangeRead.Current)?.stamp
    if (before == null || !wallThemeSourcesAllowed(games, source)) null else {
        val proof: suspend () -> Boolean = { wallStampCurrent(before, stamp()) }
        if (proof()) proof else null
    }
} catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }

private fun wallStampCurrent(before: LibraryChangeStamp, read: LibraryChangeRead): Boolean =
    (read as? LibraryChangeRead.Current)?.stamp?.against(before)?.let { it != LibraryChange.Changed } == true

private const val MAX_GAME_ID = 64
