/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import com.goldenageretro.launcher.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Category filter tabs shown on the Apps page. */
internal enum class AppCategory(@param:StringRes val labelRes: Int) {
    ALL(R.string.apps_cat_all),
    EMULATORS(R.string.apps_cat_emulators),
    GAMES(R.string.apps_cat_games),
    TOOLS(R.string.apps_cat_tools),
}

/** Classifies an installed Android app into an [AppCategory] for quick filtering. */
internal fun classifyAppCategory(app: AppEntry): AppCategory =
    classifyAppCategory(app.component.packageName, app.label)

/** Pure package/label classifier backing [classifyAppCategory] for deterministic JVM testing. */
internal fun classifyAppCategory(packageName: String, label: String): AppCategory {
    val key = "$packageName $label".lowercase()
    return when {
        listOf(
            "retroarch", "dolphin", "ppsspp", "duckstation", "nethersx", "aethersx", "azahar", "citra",
            "melonds", "drastic", "flycast", "yaba", "vita3k", "eden", "sudachi", "cemu", "rpcs", "scummvm",
            "mupen", "pizza", "snes9x", "nes.emu", "gba.emu", "md.emu", "pce.emu", "gbc.emu", "2600.emu",
            "c64.emu", "msx.emu", "neo.emu", "ngp.emu", "saturn.emu", "swan.emu", "lemuroid", "dosbox",
            "myboy", "myoldboy", "redream", "emulator",
        ).any { it in key } -> AppCategory.EMULATORS
        listOf("game", "steam", "moonlight", "xbox", "playstation", "geforce", "minecraft", "roblox", "arcade")
            .any { it in key } -> AppCategory.GAMES
        else -> AppCategory.TOOLS
    }
}

/**
 * Immutable UI state for [AppsPage].
 *
 * Centralizes refresh revisions, live-watch status, installed-apps snapshot, category selection, focus tracking,
 * and status messages so Apps screen state transitions can be unit-tested on the JVM.
 */
internal data class AppsUiState(
    val refreshes: Int = 0,
    val live: Boolean = true,
    val view: AppsView = AppsView.LOADING,
    val message: String? = null,
    val activeCategory: AppCategory = AppCategory.ALL,
    val focusedApp: AppEntry? = null,
    val focusTileKey: String? = null,
) {
    val filteredApps: List<AppEntry>?
        get() {
            val all = view.apps ?: return null
            return if (activeCategory == AppCategory.ALL) all
            else all.filter { classifyAppCategory(it) == activeCategory }
        }

    val highlightedApp: AppEntry?
        get() {
            val visible = filteredApps ?: return null
            return focusedApp?.takeIf { visible.contains(it) } ?: visible.firstOrNull()
        }
}

/** State holder for [AppsPage] exposing immutable [AppsUiState] snapshots. */
internal class AppsViewModel : ViewModel() {
    private val mutable = MutableStateFlow(AppsUiState())
    val state: StateFlow<AppsUiState> = mutable.asStateFlow()
    val current: AppsUiState get() = mutable.value

    fun bumpRefresh() {
        mutable.update { it.copy(refreshes = it.refreshes + 1) }
    }

    fun setLive(live: Boolean) {
        mutable.update { it.copy(live = live) }
    }

    fun applyView(next: AppsView) {
        mutable.update { it.copy(view = next) }
    }

    fun setMessage(message: String?) {
        mutable.update { it.copy(message = message) }
    }

    fun selectCategory(category: AppCategory) {
        mutable.update { it.copy(activeCategory = category) }
    }

    fun setFocusedApp(app: AppEntry?) {
        mutable.update { it.copy(focusedApp = app) }
    }

    fun setFocusTileKey(key: String?) {
        mutable.update { it.copy(focusTileKey = key) }
    }
}
