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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The Library's one Play with sheet and what follows it (baseline 260, INV-659): the open sheet, memory only; the game
 * whose Play with was open from its details, in [reopen], which the screen saves so a view rebuilt by Android opens it
 * again through a fresh opening, never the old sheet; and a hand-over to the cores folder picker, [A], which owns no
 * old sheet. While a sheet or a hand-over is open, no other sheet opens. [A] is what the hand-over carries (the
 * screen's `LibraryCoreAccess`).
 */
internal class LibraryPlayWithSlot<A : Any>(private val reopen: MutableState<String?>) {
    /** The open sheet, or null. */
    var sheet by mutableStateOf<LibraryPlayWithSheet?>(null)
        private set

    /** The hand-over to the cores folder picker in progress, or null. */
    var coreAccess by mutableStateOf<A?>(null)
        private set

    /** True when a new sheet may open: no sheet, no hand-over, nothing being selected, and the page [started]. */
    fun canOpen(selecting: Boolean, started: Boolean): Boolean =
        coreAccess == null && sheet == null && !selecting && started

    /** Opens [next]; one opened from the game's details is remembered so a rebuilt view opens it again. */
    fun open(next: LibraryPlayWithSheet) {
        sheet = next
        reopen.value = if (next.origin == PlayWithOrigin.DETAILS) next.game.gameId.toString() else null
    }

    /** True while [candidate] is the open sheet and not retired. */
    fun owns(candidate: LibraryPlayWithSheet): Boolean = sheet === candidate && !candidate.retired

    /**
     * Retires the open sheet (a stop, disposal, or a change of words, scope, view or letter). The hand-over ends too
     * unless [keepCoreAccess]; the reopen note stays only while Android is [rebuilding] the view. Unsent work is
     * cancelled only when [retireBeforeDispatch] says no accepted launch is still finishing; it is asked only when a
     * sheet is open.
     */
    fun stop(keepCoreAccess: Boolean, rebuilding: Boolean, retireBeforeDispatch: () -> Boolean) {
        if (!keepCoreAccess) coreAccess = null
        if (!rebuilding) reopen.value = null
        val open = sheet ?: return
        if (retireBeforeDispatch()) open.job?.cancel()
        open.retire()
        sheet = null
    }

    /** Closes [closing] if it is still the open sheet, ending any hand-over and the reopen note; false otherwise. */
    fun close(closing: LibraryPlayWithSheet, retireBeforeDispatch: () -> Boolean): Boolean {
        if (sheet !== closing) return false
        if (retireBeforeDispatch()) closing.job?.cancel()
        coreAccess = null
        closing.retire()
        sheet = null
        reopen.value = null
        return true
    }

    /** [from] gives way to the cores folder picker: its work stops, it retires, and [access] is the only thing open. */
    fun handToCoreAccess(from: LibraryPlayWithSheet, access: A) {
        from.job?.cancel()
        from.retire()
        sheet = null
        reopen.value = null
        coreAccess = access
    }

    /** Ends the hand-over only if [pending] is still the one in progress; true when it ended. */
    fun endCoreAccess(pending: A): Boolean {
        if (coreAccess !== pending) return false
        coreAccess = null
        return true
    }

    /** True when the details of [gameId] should open Play with again: it was open there and no sheet is open now. */
    fun reopensFor(gameId: String): Boolean = reopen.value == gameId && sheet == null
}
