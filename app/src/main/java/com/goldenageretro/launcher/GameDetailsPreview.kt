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
        KeepCompanionDetailsImmersive()
        LibraryDialogInput()
        content()
    }
}

/** The details dialog owns its own window while the companion Activity has lost focus. */
@Composable
private fun KeepCompanionDetailsImmersive() {
    val view = androidx.compose.ui.platform.LocalView.current
    if (androidx.activity.compose.LocalActivity.current !is CompanionActivity && LocalCompanionEntry.current == null) return
    androidx.compose.runtime.DisposableEffect(view) {
        val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        val observer = view.viewTreeObserver
        val focus = android.view.ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused && window != null) {
                val bars = androidx.core.view.WindowInsetsControllerCompat(window, view)
                bars.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                bars.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            }
        }
        observer.addOnWindowFocusChangeListener(focus)
        if (view.hasWindowFocus()) focus.onWindowFocusChanged(true)
        onDispose {
            if (observer.isAlive) observer.removeOnWindowFocusChangeListener(focus)
        }
    }
}

@Composable
internal fun rememberGameDetailsHeld(id: String): GameViewHeld {
    val preview = LocalGameDetailsReadOnly.current
    return remember(id, preview) { if (preview) GameViewHeld() else GameViewHeld.of(id) }
}
