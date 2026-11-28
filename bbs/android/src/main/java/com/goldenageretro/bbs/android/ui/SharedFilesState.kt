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
import com.goldenageretro.bbs.android.AndroidBbs

/**
 * The SYSOP's shared files screen (baseline 88, INV-304, INV-315): the area name being typed, the area files are being
 * picked for, and the line that says what came of the last action. Files are picked from Android's own picker for the
 * one area chosen before it opened; nothing is shared until added here. Memory only.
 */
internal class SharedFilesState {
    /** The area name being typed, for a new area or a rename. */
    val name = TypedLine()

    /** The area Android's picker is open for, or null. */
    var addingTo by mutableStateOf<String?>(null)
        private set

    /** What came of the last action, or null. */
    var status by mutableStateOf<ShareStatus?>(null)
        private set

    /** Add files in [area]: the picker opens for it. */
    fun addTo(area: String) {
        addingTo = area
    }

    /** The picker closed with [count] files: the area to share them in, now said to be adding, or null for none. */
    fun picked(count: Int): String? {
        val area = addingTo
        addingTo = null
        if (area == null || count == 0) return null
        status = ShareStatus.Adding(count)
        return area
    }

    /** Sharing ended with [results]: how many were shared, and each one refused with its reason. */
    fun shared(results: List<AndroidBbs.ShareResult>) {
        status = ShareStatus.Added(results.count { it is AndroidBbs.ShareResult.Shared },
            results.filterIsInstance<AndroidBbs.ShareResult.NotShared>())
    }

    /** Friends' uploads cannot turn on until there is a folder for them (INV-315). */
    fun needsFolder() {
        status = ShareStatus.NeedsFolder
    }
}

/** The shared files screen's status line. */
internal sealed interface ShareStatus {
    /** [count] picked files are being added. */
    data class Adding(val count: Int) : ShareStatus

    /** [added] files were shared; each of [refused] was not, for its reason. */
    data class Added(val added: Int, val refused: List<AndroidBbs.ShareResult.NotShared>) : ShareStatus

    /** Uploads need a folder first. */
    data object NeedsFolder : ShareStatus
}
