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
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.goldenageretro.theme.Theme

/** App entrypoints only; the BBS module owns its screens, strings and behaviour (INV-331). */
@Composable
internal fun OpenPrivateBoard(theme: Theme) {
    com.goldenageretro.bbs.android.ui.BbsPage(theme, bbsUiHost())
}

@Composable
internal fun ShowIncomingBoard(theme: Theme) {
    com.goldenageretro.bbs.android.ui.IncomingCallPrompt(theme, bbsUiHost())
}

@Composable
internal fun bbsUiHost(folderResolver: ((android.content.Intent) -> android.content.ComponentName?)? = null): com.goldenageretro.bbs.android.ui.BbsUiHost {
    val context = LocalContext.current
    val hostView = androidx.compose.ui.platform.LocalView.current
    val primary = LocalPrimary.current
    val deckBus = LocalThorDeckBus.current
    val companion = LocalCompanionSurface.current
    val coverWallOn = CompanionWall.rememberOn()
    val hasSecondaryDeck = deckBus != null &&
        companion != null &&
        isCompanionDeckInteractiveReady(
            hasDisplay = companion.display != null,
            reservedForGames = companion.reservedForGames,
            coverWallOn = coverWallOn,
            detailsCount = companion.occupation.details,
            restingShown = companion.occupation.restingShown,
            restingRefused = companion.occupation.restingRefused,
        )
    return remember(context, hostView, primary, folderResolver, deckBus, hasSecondaryDeck) {
        com.goldenageretro.bbs.android.ui.BbsUiHost(
            fontFamily = ::fontFamily,
            ink = { theme, role -> theme.ink(role) },
            primaryFocus = Modifier.primaryFocus(primary),
            keyboard = {
                val entry = rememberKeyboardOnRequest()
                Modifier.keyboardHost(entry) to Modifier.keyboardField(entry)
            },
            bindAnyButton = { handler -> (context as? MainActivity)?.bindAnyButton(handler) ?: {} },
            selectFolder = { theme, keep ->
                val browser = remember(context) { com.goldenageretro.bbs.android.BbsStorageFolderBrowser(context) }
                rememberFolderSelection(theme, browser, writable = true, resolve = folderResolver,
                    useAppBrowser = true) { result -> result.data?.let { keep(it) } ?: false }
            },
            onDeckState = if (deckBus != null) {
                { bridge ->
                    deckBus.bbs = bridge?.let {
                        ThorBbsDeckState(
                            online = it.online,
                            boardName = it.boardName,
                            number = it.number,
                            friendsOn = it.friendsOn,
                            limit = it.limit,
                            missed = it.missed,
                            activeSection = it.activeSection,
                            onTogglePower = it.onTogglePower,
                            onOpenSection = it.onOpenSection,
                            modemPanel = it.modemPanel,
                            waitingCount = it.waitingCount,
                            devicesCount = it.devicesCount,
                        )
                    }
                }
            } else null,
            hasSecondaryDeck = hasSecondaryDeck,
            onModemHaptic = { cueName ->
                val cue = when (cueName) {
                    "RELAY_CLICK" -> HapticCue.MODEM_RELAY_CLICK
                    "INCOMING_RING" -> HapticCue.MODEM_RING
                    "CARRIER_LOCK" -> HapticCue.MODEM_CARRIER_LOCK
                    "HANG_UP" -> HapticCue.MODEM_HANGUP
                    "ERROR" -> HapticCue.MODEM_ERROR
                    else -> null
                }
                if (cue != null) HapticFeedbackEngine.emit(hostView, context, cue)
            },
        )
    }
}
