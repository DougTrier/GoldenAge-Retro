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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement

internal val LocalGameDetailsReadOnly = compositionLocalOf { false }

/** The ordinary native layout with fresh presentation state and no window, launch or mutable game callbacks. */
@Composable
internal fun GameDetailsPreview(theme: Theme, game: LibraryGamePreview, art: GameArt, showControls: Boolean = true) {
    val media = remember(game.gameId) {
        GameMediaState(mutableIntStateOf(0), mutableStateOf<Int?>(null), mutableStateOf<MediaKind?>(null))
    }
    CompositionLocalProvider(LocalGameDetailsReadOnly provides true) {
        GameDetailsContent(theme, game, art, {}, {}, {}, {}, false, null, null, null, null, null, media,
            showPreviewControls = showControls)
    }
}

/** Normal game windows retain their existing native dialog; only the explicit editor preview is inline. */
@Composable
internal fun GameDetailsWindow(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    if (LocalGameDetailsReadOnly.current) {
        CompositionLocalProvider(LocalSurfaceElement provides ThemeElement.DIALOG, content = content)
    } else CompanionDialog(onDismissRequest = onDismiss) {
        LibraryDialogInput()
        content()
    }
}

@Composable
internal fun rememberGameDetailsHeld(id: String): GameViewHeld {
    val preview = LocalGameDetailsReadOnly.current
    return remember(id, preview) { if (preview) GameViewHeld() else GameViewHeld.of(id) }
}
