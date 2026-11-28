/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import kotlinx.coroutines.CancellationException

/**
 * Everything an intent arriving at the exported MainActivity may do (IMP-17.03, baseline 493): navigate, never act.
 *
 * Any app can start MainActivity explicitly with any action, categories, data and extras; its intent filters never see
 * that start. So what arrives is untrusted, and this closed result is the whole of what it can become. None of them
 * turns the BBS on, dials, launches a game, scans, imports, restores or touches a credential: the BBS page opens
 * exactly as a tap on its tab would, and Home returns to the shell's Home exactly as the Home button does.
 */
internal sealed interface IncomingNavigation {
    /** True only for no action or MAIN: the start may run the cold-start main-display placement. */
    val ordinaryStart: Boolean

    /** The Home button while Goldenage actually holds Android's Home role; headers alone never confer it. */
    data object Home : IncomingNavigation {
        override val ordinaryStart: Boolean get() = true
    }

    /** A tapped BBS notice: show the BBS page, and nothing else. */
    data class OpenBbsPage(override val ordinaryStart: Boolean) : IncomingNavigation

    /** Every other arrival, whatever it carries: the shell keeps its own page. */
    data class Ordinary(override val ordinaryStart: Boolean, val iconStart: Boolean = false) : IncomingNavigation
}

/**
 * The one decision for an arriving intent. Pure: it reads the [action], the [categories] and, through [stringExtra],
 * only the BBS notice's own extra ([NOTICE]), and only when the arrival is not a Home request. Data, every other
 * extra and every other type are never asked for. A [stringExtra] that cannot be read (Android may fail to unparcel a
 * hostile bundle) is no navigation, never a crash of the launcher entry.
 */
internal fun incomingNavigation(roleHeld: Boolean, action: String?, categories: Set<String>,
    stringExtra: (String) -> String?): IncomingNavigation {
    if (homeNavigationRequest(roleHeld, action, categories)) return IncomingNavigation.Home
    val ordinaryStart = action == null || action == MAIN_ACTION
    val open = try {
        stringExtra(NOTICE.first)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        null
    }
    return if (open == NOTICE.second) IncomingNavigation.OpenBbsPage(ordinaryStart)
        else IncomingNavigation.Ordinary(ordinaryStart, action == MAIN_ACTION && LAUNCHER_CATEGORY in categories)
}

private const val MAIN_ACTION = "android.intent.action.MAIN"
private const val LAUNCHER_CATEGORY = "android.intent.category.LAUNCHER"

/** The extra a tapped BBS notice carries and its one value (baseline 83); the app's single reference to them. */
private val NOTICE = com.goldenageretro.bbs.android.AndroidBbs.EXTRA_OPEN to com.goldenageretro.bbs.android.AndroidBbs.OPEN_BBS
