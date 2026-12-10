/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.launch

/**
 * A game's system, and changing it from the game's own page (INV-794; Doug, 2026-11-04: "if a system is selected and they
 * get it wrong they should be able to easily change it when looking at the game"). The same choice as Needs review for
 * this one file: recorded, then the ordinary background scan moves the game; Undo puts the earlier choice back. A
 * game whose file cannot be found in the published library offers no change rather than guessing one.
 */
private data class SystemChoiceDone(val choice: NeedsReviewService.Choice, val message: String)

@Composable
internal fun GameSystemChoice(theme: Theme, game: LibraryGamePreview, review: NeedsReviewService? = null,
    // Read-only test seam: the file behind the game; production reads the published library.
    fileOf: (suspend (String) -> NeedsReviewService.File?)? = null) {
    val context = LocalContext.current.applicationContext
    val res = LocalResources.current
    val service = remember { review ?: NeedsReviewService.open(context) }
    val scope = rememberCoroutineScope()
    var file by remember(game.gameId) { mutableStateOf<NeedsReviewService.File?>(null) }
    var done by remember(game.gameId) { mutableStateOf<SystemChoiceDone?>(null) }
    var failed by remember(game.gameId) { mutableStateOf(false) }
    var busy by remember(game.gameId) { mutableStateOf(false) }
    LaunchedEffect(game.gameId) { file = (fileOf ?: service::fileOf)(game.gameId.toString()) }
    val current = game.platformId?.let(SearchLibrary::systemName) ?: stringResource(R.string.system1121_none)
    Copy(stringResource(R.string.system1121_line, current), theme, MetricRole.CAPTION, ColorRole.MUTED)
    val chosen = file ?: return
    val names = rememberEmulatorNames(service)
    val (all, under) = emulatorChoices(service.allSystems(), names, stringResource(R.string.names1123_none))
    val likely = (listOfNotNull(all.firstOrNull { it.platformId == game.platformId }) + service.likelySystems(chosen.name))
        .distinctBy { it.platformId }
    fun record(
        block: suspend () -> NeedsReviewService.Result,
        message: (NeedsReviewService.Choice) -> SystemChoiceDone?,
    ) {
        if (busy) return
        busy = true; failed = false
        scope.launch {
            when (val result = block()) {
                is NeedsReviewService.Result.Recorded -> { done = message(result.choice); ScanSession.start(context, fresh = false) }
                is NeedsReviewService.Result.Partial -> { done = null; ScanSession.start(context, fresh = false) }
                NeedsReviewService.Result.Conflict, NeedsReviewService.Result.Unavailable -> failed = true
            }
            busy = false
        }
    }
    ReviewSystemPicker879(theme, ReviewMenu879(game.gameId to chosen, stringResource(R.string.system1121_change),
        chosen.name ?: current, stringResource(R.string.system1121_detail), likely, all, stringResource(R.string.system1121_use), under),
        compact = true) { system ->
        record({ service.chooseFile(chosen, system.platformId) }) {
            SystemChoiceDone(it, res.getString(R.string.system1121_done, system.displayName))
        }
    }
    done?.let { (choice, message) ->
        Copy(message, theme, MetricRole.CAPTION, ColorRole.ACCENT)
        Action(stringResource(R.string.review_undo), theme, compact = true) { record({ service.undo(choice) }) { null } }
    }
    if (failed) Copy(stringResource(R.string.review_unavailable), theme, MetricRole.CAPTION, ColorRole.ACCENT)
}
