/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.persistence.SearchGame

/**
 * The game list voice search shows (baselines 53, 114, 116; INV-163): which list it is ([occurrence], new for every
 * list shown or closed, so an earlier capture or press never acts on another), the game whose card is shown on the left
 * and whose row is highlighted, and the row "more" revealed. Memory only.
 */
internal class VoiceShownList {
    /** Names the list shown: every new outcome, or a closed one, is another list. */
    var occurrence by mutableLongStateOf(0L)
        private set

    /** The game whose card is shown and whose row is highlighted; "yes" means this game. */
    var card by mutableStateOf<SearchGame?>(null)
        private set

    /** The row "more" revealed, which takes a controller's focus, or null. */
    var revealed by mutableStateOf<String?>(null)
        private set

    /** The list closes (a cancel, a new scope, a returned search): no card, nothing revealed, and another list. */
    fun closed() {
        card = null
        revealed = null
        occurrence++
    }

    /** A search in a scope with no games: the game list closes, so a number means nothing; the card stays as it was. */
    fun noGames() {
        occurrence++
        revealed = null
    }

    /** A search published its results: another list, starting at its first result unless they are [sameResults]. */
    fun published(sameResults: Boolean) {
        occurrence++
        if (!sameResults) revealed = null
    }

    /** A returned game's results were found again: another list, the card and reveal set by [reveal] after. */
    fun found() {
        occurrence++
    }

    /** [game] is shown on the card, its row revealed and focused. */
    fun reveal(game: SearchGame) {
        card = game
        revealed = game.gameId
    }

    /** [game] is chosen: its card shows. */
    fun choose(game: SearchGame) {
        card = game
    }

    /** A touch or focus on [game]'s row shows its card, only when the row's press is [admitted] (its own list). */
    fun focus(game: SearchGame, admitted: Boolean) {
        if (admitted) card = game
    }

    /** The first result changed to [first]: the card follows it, except while a hold keeps the list as it was. */
    fun follow(first: SearchGame?, holding: Boolean) {
        if (!holding) card = first
    }

    /** Whether the card shows: while a hold listens, or with results and no capture open. */
    fun showsCard(holding: Boolean, open: Boolean, first: SearchGame?): Boolean =
        card != null && (holding || (!open && first != null))
}
