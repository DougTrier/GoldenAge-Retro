/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.hardware.UsableSurfaces
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.GameScreenOrder
import com.goldenageretro.persistence.GameScreenOrderCommand
import com.goldenageretro.persistence.GameScreenOrderResult
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Which screen this game starts on while two screens are in use (IMP-05.02, IMP-05.05; Doug's call 16, October 13):
 * the arrangement's games screen, or the library's when the person swaps this one game. The order is the game's own
 * relative choice (LIVE-SWAP-INTERFACES-551 §6.3), saved automatically with the store's compare-and-set rules, and it
 * never changes the physical arrangement. Goldenage never swaps a running game; the help says to use the emulator's own
 * swap control, as no emulator offers Goldenage a way to swap its screens (baseline 551). Nothing shows on one screen
 * or for a game the store does not hold.
 */
@Composable
internal fun GameScreenChoice(theme: Theme, gameId: String, occurrence: Any, admitted: (Any) -> Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val orders = remember { GameLaunches.open(context).screenOrders() }
    var order by remember(gameId) { mutableStateOf<GameScreenOrder?>(null) }
    var twoScreens by remember { mutableStateOf(false) }
    var failed by remember(gameId) { mutableStateOf(false) }
    var saving by remember(gameId) { mutableStateOf(false) }
    LaunchedEffect(gameId) {
        twoScreens = withContext(Dispatchers.IO) {
            try { UsableSurfaces.usable(AndroidCapabilityObserver(context).observe()).size == 2 } catch (_: Exception) { false }
        }
        if (!twoScreens) return@LaunchedEffect
        order = try { orders.read(gameId) } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
    }
    val shown = order ?: return
    if (!twoScreens) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Copy(stringResource(if (shown.swapped) R.string.screens505_on_library else R.string.screens505_on_games), theme,
            MetricRole.CAPTION, ColorRole.TEXT)
        OwnedAction(stringResource(if (shown.swapped) R.string.screens505_use_games else R.string.screens505_use_library),
            theme, occurrence, Modifier, compact = true) { press ->
            if (!admitted(press) || saving) return@OwnedAction
            saving = true
            failed = false
            scope.launch {
                val command = GameScreenOrderCommand(UUID.randomUUID(), shown, !shown.swapped)
                var result = withContext(Dispatchers.IO) { orders.choose(command) }
                // An uncertain save is resolved by its own operation, read-only, never written twice (INV-91).
                if (result is GameScreenOrderResult.Unknown) result = withContext(Dispatchers.IO) { orders.resolve(command) }
                when (result) {
                    is GameScreenOrderResult.Durable -> order = result.order
                    is GameScreenOrderResult.Conflict -> order = result.current
                    is GameScreenOrderResult.Superseded -> order = result.current
                    else -> failed = true
                }
                saving = false
            }
        }
        if (failed) Copy(stringResource(R.string.screens505_not_saved), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        Copy(stringResource(R.string.screens505_swap_help), theme, MetricRole.CAPTION, ColorRole.MUTED)
    }
}
