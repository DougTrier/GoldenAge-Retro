/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

/** One transient explicit arrival while the durable Follow choice is unknown; never a saved choice. */
internal class ManualFollowArrival {
    var waiting: Boolean = false
        private set
    var section: String? = null
        private set

    fun begin() { waiting = true }
    fun opened(value: String?) { if (waiting) section = value }
    fun cancel() { section = null }
    fun take(): String? {
        val value = if (waiting) section else null
        waiting = false
        section = null
        return value
    }
    fun restore(value: String) { waiting = true; section = value }
}

/** The old pane/origin/history shape stays exact when no explicit arrival is pending. */
internal data class ManualWorkspaceSnapshot(val pane: WorkspacePane, val fromGoTo: Boolean,
    val route: List<String>, val arrival: String?)

internal object ManualWorkspaceSaved {
    private const val FOLLOW_LOADING = "@manual-follow-loading-v1"

    fun write(pane: WorkspacePane, fromGoTo: Boolean, route: List<String>, arrival: String?): List<String> {
        val old = listOf(pane.name, if (fromGoTo) "1" else "0") + route
        return if (arrival == null) old else listOf(FOLLOW_LOADING, arrival) + old
    }

    fun read(saved: List<String>): ManualWorkspaceSnapshot? {
        val tagged = saved.firstOrNull() == FOLLOW_LOADING
        val old = if (tagged) saved.drop(2) else saved
        if (old.size < 2) return null
        val pane = WorkspacePane.entries.firstOrNull { it.name == old[0] } ?: WorkspacePane.MANUAL
        val fromGoTo = old[1] == "1"
        val route = old.drop(2)
        val arrival = if (tagged && !fromGoTo) saved.getOrNull(1)?.takeIf {
            it == route.lastOrNull() && ManualSettingLinks.topic(it) != null
        } else null
        return ManualWorkspaceSnapshot(pane, fromGoTo, route, arrival)
    }
}
