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
import androidx.lifecycle.ViewModelProvider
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
    classifyAppCategory(app.component.packageName.orEmpty(), app.label)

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

/** Filters [apps] to [category] (or returns all when [AppCategory.ALL]), preserving null while loading. */
internal fun <T> filterAppsForCategory(
    apps: List<T>?,
    category: AppCategory,
    classify: (T) -> AppCategory,
): List<T>? {
    if (apps == null) return null
    return if (category == AppCategory.ALL) apps else apps.filter { classify(it) == category }
}

/** Picks [focused] if present in [visible], otherwise falls back to the first visible app. */
internal fun <T> selectHighlightedApp(visible: List<T>?, focused: T?): T? {
    if (visible == null) return null
    return focused?.takeIf { visible.contains(it) } ?: visible.firstOrNull()
}

/** Resolves the scroll index for focus-return inside the currently visible [filteredApps] list. */
internal fun <T> findVisibleTileIndex(filteredApps: List<T>?, targetKey: String, keyOf: (T) -> String): Int =
    filteredApps?.indexOfFirst { keyOf(it) == targetKey } ?: -1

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
        get() = filterAppsForCategory(view.apps, activeCategory, ::classifyAppCategory)

    val highlightedApp: AppEntry?
        get() = selectHighlightedApp(filteredApps, focusedApp)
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

    fun resetForExit() {
        mutable.value = AppsUiState()
    }

    companion object {
        val factory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                requireNotNull(modelClass.cast(AppsViewModel())) {
                    "Unsupported ViewModel class: ${modelClass.name}"
                }
        }
    }
}
