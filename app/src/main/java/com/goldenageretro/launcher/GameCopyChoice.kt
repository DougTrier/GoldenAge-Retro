/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.storage.CopyStart
import com.goldenageretro.launcher.storage.CopyState
import com.goldenageretro.launcher.storage.GameCopies
import com.goldenageretro.launcher.storage.GameCopy
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keep a copy on this device, in a network game's details (baseline 613): shown only for a game whose folder is a
 * network or other provider folder. It says whether a copy is kept, copies with progress, and removes only the copy.
 */
@Composable
internal fun GameCopyChoice(theme: Theme, gameId: String, title: String, occurrence: Any, admitted: (Any) -> Boolean,
    andPlay: (() -> Unit)? = null) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var source by remember(gameId) { mutableStateOf<LaunchSource.Ready?>(null) }
    var kept by remember(gameId) { mutableStateOf<GameCopy?>(null) }
    var refresh by remember(gameId) { mutableIntStateOf(0) }
    var said by remember(gameId) { mutableStateOf<Int?>(null) }
    val run by GameCopies.progress.collectAsState()
    LaunchedEffect(gameId, refresh) {
        source = try {
            withContext(Dispatchers.IO) { GameLaunches.open(context).source(gameId) as? LaunchSource.Ready }
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
        kept = withContext(Dispatchers.IO) { GameCopies.of(context, gameId) }
    }
    val ready = source?.takeIf { GameCopies.isNetwork(it.treeUri) } ?: return
    val mine = run?.takeIf { it.gameId == gameId }
    // Copy and play (INV-827): an emulator that opens only games stored on this device gets the game once its verified
    // copy is kept, from this press only; a copy that stops, fails or finds the original changed starts nothing.
    // Each press knows the run it started (INV-897, INV-905): a quick copy kept before the start's answer returns still
    // plays, a refused press never clears another press's request, and another run's result is never taken for it.
    val copyAndPlay = remember(gameId) { CopyAndPlay() }
    LaunchedEffect(mine?.run, mine?.state) {
        if (mine?.state == CopyState.KEPT) refresh++
        if (copyAndPlay.reached(mine?.run, mine?.state)) andPlay?.invoke()
    }
    fun bytes(value: Long) = Formatter.formatShortFileSize(context, value)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val copy = kept
        @Composable fun MakeCopy() = OwnedAction(stringResource(if (andPlay != null) R.string.copies_copy_and_play
            else R.string.copies_keep), theme, occurrence, compact = andPlay == null) { press ->
            if (!admitted(press)) return@OwnedAction
            // Off the main thread, in the order pressed (INV-884, INV-903); the run it started comes back with the
            // answer.
            scope.launch {
                val (started, run) = GameCopies.edit {
                    val answer = GameCopies.start(context, gameId, title, ready.treeUri, ready.documentId)
                    answer to GameCopies.progress.value?.run
                }
                if (andPlay != null && started == CopyStart.STARTED && run != null && copyAndPlay.started(run)) {
                    andPlay()
                }
                said = when (started) {
                    CopyStart.STARTED -> null
                    CopyStart.BUSY -> R.string.copies_busy
                    CopyStart.NO_FOLDER -> R.string.copies_no_folder
                    CopyStart.FOLDER_LOST -> R.string.copies_folder_lost
                    CopyStart.NOT_NETWORK -> null
                    CopyStart.UNREADABLE -> R.string.copies_record_unreadable
                    CopyStart.OFF -> null
                }
            }
        }
        val copying = mine != null && (mine.state == CopyState.COPYING || mine.state == CopyState.VERIFYING)
        when (val offer = CopyOffers.offer(copying, copy != null, refusedForDevice = andPlay != null)) {
            CopyOffer.PROGRESS -> {
                val shown = mine ?: return@Column
                Copy(stringResource(if (shown.state == CopyState.VERIFYING) R.string.copies_checking else R.string.copies_copying,
                    bytes(shown.done), bytes(shown.total)), theme, MetricRole.CAPTION, ColorRole.ACCENT)
                OwnedAction(stringResource(R.string.copies_stop), theme, occurrence, compact = true) { press ->
                    if (admitted(press)) GameCopies.stop()
                }
            }
            CopyOffer.REMOVE, CopyOffer.REMOVE_OR_RENEW -> {
                val size = copy?.size ?: 0L
                val renew = offer == CopyOffer.REMOVE_OR_RENEW
                // The emulator was just refused with a copy kept: that copy could not be used, as when the original
                // changed (found on the Thor, 2026-11-05). One press makes a fresh one and plays (INV-833).
                Copy(stringResource(if (renew) R.string.copies_kept_unusable else R.string.copies_kept, bytes(size)), theme,
                    MetricRole.CAPTION, if (renew) ColorRole.ACCENT else ColorRole.TEXT)
                if (renew) MakeCopy()
                OwnedAction(stringResource(R.string.copies_remove), theme, occurrence, compact = true) { press ->
                    if (!admitted(press)) return@OwnedAction
                    scope.launch {
                        val removed = GameCopies.edit { GameCopies.remove(context, gameId) }
                        said = if (removed) R.string.copies_removed else R.string.copies_not_removed
                        refresh++
                    }
                }
            }
            CopyOffer.MAKE -> MakeCopy()
        }
        mine?.let { endLine(it.state) }?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
        said?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
    }
}

/** What the copy card offers (INV-827, INV-833). */
internal enum class CopyOffer { PROGRESS, REMOVE, REMOVE_OR_RENEW, MAKE }

/**
 * Copy and play's requests by run (INV-827, INV-897, INV-905): a press that started a copy run plays the game once that
 * run is kept, even when it was kept before the press heard back; a run that stops, fails or finds the original changed
 * plays nothing; a refused press and another run of the same game never touch the request. A single shared flag let a
 * refused press clear an accepted one.
 */
internal class CopyAndPlay {
    /** The run the press started, until it is kept and played. */
    private var wanted: Long? = null

    /** The last run of this game seen kept, in case it was kept before its press heard back. */
    private var kept: Long? = null

    /**
     * The press started [run] (INV-905): true when that run was already kept, so the game plays now; otherwise it plays
     * when that run is kept. A press that did not start a run calls nothing, so it never clears another press's
     * request.
     */
    fun started(run: Long): Boolean {
        if (kept == run) { kept = null; return true }
        wanted = run
        return false
    }

    /** This game's copy [run] reached [state]: true, once, when it is the run a press started and it is kept. */
    fun reached(run: Long?, state: CopyState?): Boolean {
        if (state != CopyState.KEPT || run == null) return false
        if (run == wanted) { wanted = null; return true }
        kept = run
        return false
    }
}

internal object CopyOffers {
    /**
     * A copy under way shows its progress; a kept copy can be removed, and also made afresh when the emulator was just
     * refused for needing the game on this device, which means that copy could not be used; with none, one is made.
     */
    fun offer(copying: Boolean, kept: Boolean, refusedForDevice: Boolean): CopyOffer = when {
        copying -> CopyOffer.PROGRESS
        kept && refusedForDevice -> CopyOffer.REMOVE_OR_RENEW
        kept -> CopyOffer.REMOVE
        else -> CopyOffer.MAKE
    }
}

internal fun endLine(state: CopyState): Int? = when (state) {
    CopyState.COPYING, CopyState.VERIFYING -> null
    CopyState.KEPT -> R.string.copies_end_kept
    CopyState.STOPPED -> R.string.copies_end_stopped
    CopyState.FAILED -> R.string.copies_end_failed
    CopyState.CHANGED -> R.string.copies_end_changed
    CopyState.NO_ROOM -> R.string.copies_end_no_room
    CopyState.OVER_LIMIT -> R.string.copies_end_over_limit
    CopyState.SET_INCOMPLETE -> R.string.copies_end_set_incomplete
}
