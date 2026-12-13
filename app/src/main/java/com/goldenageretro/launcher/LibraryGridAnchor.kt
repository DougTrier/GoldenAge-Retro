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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue

/**
 * The Library grid's saved anchor (closure 327, INV-21): the first shown item's [key], its [index] (a paging bound,
 * never an identity), its [offset] and the focused game's UUID [focus]. Only these four small scalars are saved with
 * the Library session; which card holds focus now, which held it last and whether focus is anywhere in the page are
 * memory only. Its fields are Compose state, so reading them in composition or a snapshot flow observes them.
 */
internal class LibraryGridAnchor(key: String? = null, index: Int = 0, offset: Int = 0, focus: String? = null) {
    var key by mutableStateOf(key)
        private set
    var index by mutableIntStateOf(index)
        private set
    var offset by mutableIntStateOf(offset)
        private set
    var focus by mutableStateOf(focus)
        private set

    /** The card holding focus now, by its UUID. */
    var focusedCard by mutableStateOf<String?>(null)
        private set

    /** Live focus including a card's buttons. Only the companion highlight observes this, never the saved anchor. */
    var deckFocusedCard by mutableStateOf<String?>(null)
        private set

    /** The last card that held focus, kept as the anchor while focus is outside the page (a header tab, a window). */
    private var lastCard by mutableStateOf<String?>(null)

    /** Whether focus is anywhere in the page; focus moved to anything else inside it clears the last card. */
    var pageFocused by mutableStateOf(false)

    /** A card's focus changed: it becomes the focused and last card, or, losing focus, stops being the focused one. */
    fun cardFocus(gameKey: String, focused: Boolean, hasFocus: Boolean = focused) {
        if (hasFocus) deckFocusedCard = gameKey
        else if (deckFocusedCard == gameKey) deckFocusedCard = null
        if (focused) {
            focusedCard = gameKey
            lastCard = gameKey
        } else if (focusedCard == gameKey) {
            focusedCard = null
        }
    }

    /**
     * One sample of the grid: the first shown item's [firstKey] at [at] and [offset], and the card that anchors focus.
     * While heard words are in force ([heard]) no game is kept, neither the shown key nor the focused card.
     */
    fun sample(firstKey: String?, at: Int, offset: Int, heard: Boolean): GridAnchor {
        val card = focusedCard ?: lastCard.takeUnless { pageFocused }
        return GridAnchor(firstKey.takeUnless { heard }, at, offset, card.takeUnless { heard })
    }

    /** Keeps [sample] as the saved anchor; a sample with no focused card also forgets the last card. */
    fun record(sample: GridAnchor) {
        if (sample.focus == null) lastCard = null
        key = sample.key
        index = sample.index
        offset = sample.offset
        focus = sample.focus
    }

    companion object {
        /** The grid's key for the games' header row, shown above the cards when the page has a lead. */
        const val HEADER = "games:header"

        /**
         * The grid index a saved [key] restores to: its card at [position] among the current cards (or -1 if it is not
         * one of them) after [lead] items before the cards, or the header row; -1 when it is neither, never a guess.
         */
        fun restoreIndex(key: String, position: Int, lead: Int): Int = when {
            position >= 0 -> lead + position
            key == HEADER && lead > 0 -> lead - 1
            else -> -1
        }

        /**
         * Whether a restore whose card is not among the [shown] cards reads on: only while browsing, with a next page,
         * no failed read, and no more cards shown than the saved [bound]. A game gone, hidden or out of this source
         * falls back to what is shown.
         */
        fun readsOn(browse: Boolean, hasNext: Boolean, failed: Boolean, shown: Int, bound: Int): Boolean =
            browse && hasNext && !failed && shown <= bound

        /** Saves the four anchor scalars only. */
        val Saver: Saver<LibraryGridAnchor, Any> = listSaver<LibraryGridAnchor, Any?>(
            save = { listOf(it.key, it.index, it.offset, it.focus) },
            restore = { LibraryGridAnchor(it[0] as String?, it[1] as Int, it[2] as Int, it[3] as String?) },
        )
    }
}

/**
 * One sample of the Library grid for the session's saved anchor (closure 327, INV-21): the first shown item's [key],
 * its [index] and [offset], and the focused game's UUID [focus]. Small scalars only; compared by value.
 */
internal data class GridAnchor(val key: String?, val index: Int, val offset: Int, val focus: String?)
