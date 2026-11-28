/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

/**
 * What one read of the installed apps found (IMPLEMENTATION-BASELINE-244; INV-191). A profile or app Android will not
 * let Goldenage read now is left out, but the page says so; a read that fails as a whole is never an empty list.
 */
internal sealed interface AppsRead {
    /** Every profile Android shows Goldenage was read; [apps] can truly be empty. */
    data class Complete(val apps: List<AppEntry>) : AppsRead

    /**
     * [unreadProfiles] profiles (locked, being set up) or [unreadApps] apps (mid-install, mid-update) could not be read
     * now and are left out; [apps] are those that could.
     */
    data class Partial(val apps: List<AppEntry>, val unreadProfiles: Int, val unreadApps: Int = 0) : AppsRead

    /** Android's user or launcher service could not be read at all: nothing is known, not "no apps". */
    data object Unavailable : AppsRead
}

/** How the page's list stands after its latest read. */
internal enum class AppsStatus { Loading, Complete, Partial, Unavailable, RefreshFailed }

/**
 * The page's list and its status: [apps] is null until a read has listed apps; a failed refresh keeps the last list,
 * marked [AppsStatus.RefreshFailed], and every action on it is still checked with Android before it runs.
 */
internal data class AppsView(val apps: List<AppEntry>?, val status: AppsStatus) {
    /** The view after [read]: a failed read keeps the previous tiles rather than showing nothing or "no apps". */
    fun after(read: AppsRead): AppsView = when (read) {
        is AppsRead.Complete -> AppsView(read.apps, AppsStatus.Complete)
        is AppsRead.Partial -> AppsView(read.apps, AppsStatus.Partial)
        AppsRead.Unavailable -> if (apps == null) AppsView(null, AppsStatus.Unavailable)
            else AppsView(apps, AppsStatus.RefreshFailed)
    }

    companion object {
        /** Before the first read has finished. */
        val LOADING = AppsView(null, AppsStatus.Loading)
    }
}

/**
 * The app a spoken request names (INV-166 scoring): one exact target, several equally good ones (the same name in two
 * profiles, or two activities), or none. Only [Unique] may open anything; an ambiguous request never picks one.
 */
internal sealed interface SpokenApp {
    data class Unique(val entry: AppEntry) : SpokenApp
    data class Ambiguous(val entries: List<AppEntry>) : SpokenApp
    data object None : SpokenApp
}
