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

    /** Only the current task occupies the screen; file-picker ownership is kept separately below. */
    var panel by mutableStateOf(SharedFilesPanel.LIST)
        private set
    var area by mutableStateOf<String?>(null)
        private set
    var settings by mutableStateOf(false)
        private set
    private var visit = Any()

    fun create() { visit = Any(); name.edit(""); area = null; settings = false; panel = SharedFilesPanel.CREATE }
    fun open(id: String) { visit = Any(); name.edit(""); area = id; settings = false; panel = SharedFilesPanel.AREA }
    fun rename(currentName: String) { visit = Any(); name.edit(currentName); panel = SharedFilesPanel.RENAME }
    fun showSettings() { settings = !settings }
    fun created() { visit = Any(); name.edit(""); area = null; settings = false; panel = SharedFilesPanel.LIST }
    fun renamed() { visit = Any(); name.edit(""); panel = SharedFilesPanel.AREA }

    /** A completed write must not take the person away from a different task they opened while it was running. */
    fun ifStillHere(action: () -> Unit): () -> Unit {
        val original = visit
        return { if (visit === original) action() }
    }

    /** A removed area cannot leave stale controls visible or retarget an already opened Android picker. */
    fun reconcile(available: Set<String>) {
        if (area != null && area !in available) created()
    }

    /** True when this handled Back; false only at the shared-area list. */
    fun back(): Boolean = when (panel) {
        SharedFilesPanel.LIST -> false
        SharedFilesPanel.RENAME -> { renamed(); true }
        SharedFilesPanel.CREATE, SharedFilesPanel.AREA -> { created(); true }
    }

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

internal enum class SharedFilesPanel { LIST, CREATE, AREA, RENAME }

/** The shared files screen's status line. */
internal sealed interface ShareStatus {
    /** [count] picked files are being added. */
    data class Adding(val count: Int) : ShareStatus

    /** [added] files were shared; each of [refused] was not, for its reason. */
    data class Added(val added: Int, val refused: List<AndroidBbs.ShareResult.NotShared>) : ShareStatus

    /** Uploads need a folder first. */
    data object NeedsFolder : ShareStatus
}
