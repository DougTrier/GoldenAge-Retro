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
import androidx.compose.runtime.setValue

/**
 * Which page of a game's manual is asked for, and whether the last page asked for could be read (Doug, 2026-09-27: the
 * manual a page at a time, and full screen "so it is readable"). Pages turn one at a time and never past the first or
 * the last; an unreadable page is said, never another game's. One per manual, in memory, from [start]; the screen reads
 * each page at its own width.
 */
internal class ManualPageCursor(start: Int = 0) {
    /** The page asked for, from 0. */
    var index by mutableIntStateOf(start)
        private set

    /** The last page asked for could not be read. */
    var failed by mutableStateOf(false)
        private set

    /** The page asked for was [found], or could not be read. */
    fun read(found: Boolean) {
        failed = !found
    }

    /** Page back from the page [shown]: never before the first. */
    fun back(shown: Int) {
        if (shown > 0) index = shown - 1
    }

    /** Page on from the page [shown] of [count]: never past the last. */
    fun next(shown: Int, count: Int) {
        if (shown < count - 1) index = shown + 1
    }

    /** The reader's L1/R1 or D-pad: [by] pages from the page asked for, within [count]; nothing until it is known. */
    fun turn(by: Int, count: Int?) {
        if (count == null) return
        index = (index + by).coerceIn(0, count - 1)
    }
}
