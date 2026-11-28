/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * A line typed into one of the BBS's fields (a board or area name, a post): what is typed, taken trimmed by the choice
 * that uses it. Spaces alone are never a name or a post. Memory only.
 */
internal class TypedLine {
    /** What is typed now. */
    var text by mutableStateOf("")
        private set

    /** The person typed [typed]. */
    fun edit(typed: String) {
        text = typed
    }

    /** The typed line, trimmed, for the choice that uses it, and the field cleared; null when nothing but spaces. */
    fun take(): String? {
        val taken = text.trim()
        if (taken.isEmpty()) return null
        text = ""
        return taken
    }
}
