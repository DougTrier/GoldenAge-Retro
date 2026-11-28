/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

/**
 * Where a game appears under its per-game screen order (IMPLEMENTATION-BASELINE-558, LIVE-SWAP-INTERFACES-551 §6.3;
 * INV-77, INV-67). The order is relative: swapped means "where this configuration shows the library", so it follows the
 * user's confirmed roles through re-identification, docking and restore, and it never names a label or a signature.
 * Pure: it reads the resolution and writes nothing, so no order can rewrite an arrangement.
 */
object GameScreenPlacement {

    /**
     * The display session a game is placed on, or null when the screens are not settled and nothing may be claimed: a
     * setup or identification question is open, no surface exists, or a game is already running (nothing moves under a
     * running game; a move is placed only by its own observed result). On one screen the order is ignored, never erased.
     */
    fun gamesDisplay(resolution: Resolution, swapped: Boolean): Int? = when (resolution) {
        is Resolution.Apply -> {
            val roles = resolution.arrangement.roles
            resolution.assignment[if (swapped) roles.libraryOn else roles.gamesOn]
        }
        is Resolution.SingleScreen -> resolution.sessionId
        is Resolution.NeedsIdentification, is Resolution.NeedsSetup, is Resolution.Deferred, Resolution.NoSurface -> null
    }
}
