/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.snapshotFlow
import com.goldenageretro.persistence.LibraryGamePreview
import kotlinx.coroutines.flow.first

/** A live view of the grid and its paging owner. Reading it in snapshotFlow observes their Compose state. */
internal data class LibraryGridRestoreView(
    val cards: List<LibraryGamePreview>,
    val lead: Int,
    val ready: Boolean,
    val browsing: Boolean,
    val hasNext: Boolean,
    val loading: Boolean,
    val failed: Boolean,
)

/** Restore the saved card through current pages. The caller owns input, source, modal and focus authority. */
internal suspend fun restoreLibraryGrid(key: String, bound: Int, offset: Int, grid: LazyGridState,
    read: () -> LibraryGridRestoreView, owns: () -> Boolean, inFront: () -> Boolean): Boolean {
    var target: Int
    while (true) {
        val laid = snapshotFlow {
            val view = read()
            if (!owns()) false
            else if (view.ready && inFront() && view.cards.isNotEmpty() &&
                grid.layoutInfo.totalItemsCount >= view.lead + view.cards.size) true
            else null
        }.first { it != null }
        if (laid != true) return false
        val view = read()
        val position = view.cards.indexOfFirst { it.gameId.toString() == key }
        target = LibraryGridAnchor.restoreIndex(key, position, view.lead)
        if (target >= 0) break
        val shown = view.cards.size
        if (!LibraryGridAnchor.readsOn(view.browsing, view.hasNext, view.failed, shown, bound)) return false
        grid.scrollToItem(view.lead + shown - 1)
        val more = snapshotFlow {
            val current = read()
            if (!owns()) false
            else if (current.failed || (!current.loading && (current.cards.size > shown || !current.hasNext))) true
            else null
        }.first { it != null }
        if (more != true) return false
    }
    if (!owns() || !inFront()) return false
    grid.scrollToItem(target, offset)
    return true
}
