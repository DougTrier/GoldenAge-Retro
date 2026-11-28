/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.MutableState
import com.goldenageretro.persistence.LibraryGameQuery

/**
 * The Library's alphabet over a game search (baseline 255): within a ready game query the letters sort the whole match
 * list Title A-Z and jump to a group's first match, instead of clearing the words to browse a broader library; Rank by
 * match returns to the relevance ranking. Whether Title A-Z is shown ([sorted]) and the chosen group ([group]) are the
 * screen's saved state, retired by a new search source (words, scope, view or a fresh read, 255 C2); whether the
 * letters row is up ([letters]) is saved too. Only these scalars are saved, never heard words or a match list.
 */
internal class LibraryMatchSort(
    private val sorted: MutableState<Boolean>,
    private val group: MutableState<String?>,
    private val letters: MutableState<Boolean>,
) {
    /** Title A-Z is shown in place of the ranking. */
    val titleOrder: Boolean get() = sorted.value

    /** The chosen group, or null. */
    val chosenGroup: String? get() = group.value

    /** The letters row is up. */
    val lettersShown: Boolean get() = letters.value

    /** A group is chosen, from the letters or a step: the matches sort Title A-Z at [key]. */
    fun choose(key: String) {
        sorted.value = true
        group.value = key
    }

    /** Rank by match: back to the relevance ranking, no group chosen. */
    fun ranking() {
        sorted.value = false
        group.value = null
    }

    /** The letters row comes up. */
    fun showLetters() {
        letters.value = true
    }

    /** The letters row goes. */
    fun hideLetters() {
        letters.value = false
    }

    /** True when a search ([searching]) needs its matches ordered: the letters are up, or Title A-Z is shown. */
    fun wantsOrder(searching: Boolean): Boolean = searching && (letters.value || sorted.value)

    /** The order games are read in: Title A-Z when browsing or sorted, else the search's ranking. */
    fun order(searching: Boolean): LibraryGameQuery.Order =
        if (!searching || sorted.value) LibraryGameQuery.Order.Title else LibraryGameQuery.Order.Ranking
}
