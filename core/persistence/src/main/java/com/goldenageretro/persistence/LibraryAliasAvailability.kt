/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** Shared presentation predicate; immutable raw source fields and launch qualification remain separate. */
internal object LibraryAliasAvailability {
    /**
     * Whether a copy shown once stands in for its kept game when that game's folder is unavailable or removed
     * (baseline 622). Off in 1.33.0.0 (Doug, 2026-11-25, after Codex's seventh release re-audit: "Turn it off"): Play
     * no longer substitutes a copy, so the Library never shows a game as playable through one, and a kept game whose
     * folder is unavailable reads as unavailable, as any game does. With Games stored twice off too, a copy hidden
     * earlier is an ordinary hidden game, shown in the Library's Hidden view.
     */
    val availableCopy = "0"

    /** Null provider availability stays null; with [availableCopy] off, a local unavailable flag reads as stored. */
    val effective = "CASE WHEN e.unavailable=1 AND ($availableCopy) THEN 0 ELSE e.unavailable END"
    val unavailable = "($effective)=1"
}
