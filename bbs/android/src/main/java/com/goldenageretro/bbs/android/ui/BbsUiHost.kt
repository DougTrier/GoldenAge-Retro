/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.Typography

/** Read-only live BBS status snapshot for dual-screen companion decks. */
data class BbsDeckBridge(
    val online: Boolean,
    val boardName: String,
    val number: String?,
    val friendsOn: Int,
    val limit: Int,
    val missed: Int,
    val activeSection: String,
    val onTogglePower: () -> Unit,
    val onOpenSection: (String) -> Unit,
    val modemPanel: (@Composable (Modifier) -> Unit)? = null,
    val waitingCount: Int = 0,
    val devicesCount: Int = 0,
)

/**
 * What the BBS screens need from the launcher's reusable Apache UI infrastructure (baseline 100; INV-258/331).
 * This port carries no visual defaults, keyboard implementation or controller policy.
 */
class BbsUiHost(
    val fontFamily: (Typography) -> FontFamily,
    val ink: (Theme, ColorRole) -> Color,
    val primaryFocus: Modifier,
    val keyboard: @Composable () -> Pair<Modifier, Modifier>,
    val bindAnyButton: (() -> Boolean) -> (() -> Unit),
    val selectFolder: @Composable (Theme, suspend (android.net.Uri) -> Boolean) -> (() -> Unit),
    val onDeckState: ((BbsDeckBridge?) -> Unit)? = null,
    val hasSecondaryDeck: Boolean = false,
    val onModemHaptic: ((String) -> Unit)? = null,
)

internal val LocalBbsUiHost = compositionLocalOf<BbsUiHost> {
    error("The BBS screen requires the launcher's UI host")
}
