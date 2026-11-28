/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID

internal enum class NavigationSurface { Primary, Secondary }
internal enum class NavigationPane { Manual, Settings, Browse }
internal enum class CheckpointKind { Manual, Settings, Browse, Workspace }
internal data class NavigationSlot(val workspaceId: UUID, val surface: NavigationSurface, val kind: CheckpointKind)

/** Content/control identity, never a URL, filename, command or executable route. */
internal data class NavigationToken(val value: String) {
    init { require(value.length in 1..96 && grammar.matches(value)) }
    private companion object { val grammar = Regex("[a-z][a-z0-9_-]*(\\.[a-z0-9_-]+)*") }
}
internal data class ContentAnchor(val token: NavigationToken, val fraction: Int) {
    init { require(fraction in 0..1000) }
}
internal data class GameAnchor(val gameId: UUID, val fraction: Int) {
    init { require(fraction in 0..1000) }
}
internal enum class ManualFocus { Search, Contents, Article, Link }
internal enum class SettingsFocus { Search, Sections, Control }
internal enum class SettingsSection { Home, Library, Appearance, Controls, Displays, Emulators, Graphics, Transfer, Audio, Language, Accessibility, Manual, Storage, Security }
internal sealed interface NavigationScope {
    data object Global : NavigationScope
    data class Platform(val id: UUID) : NavigationScope
    data class Game(val id: UUID) : NavigationScope
    data class DeviceProfile(val id: UUID) : NavigationScope
}
internal enum class BrowseTab { Library, Discover, Favorites }
internal enum class BrowseSort { TitleAscending, TitleDescending, CommunityRating, CriticRating, Sales, Popularity, PersonalPlaytime, Recent }
internal enum class LibraryAvailability { All, InLibrary, NotInLibrary, StorageOffline }
internal enum class BrowseFocus { Search, Platforms, Alphabet, Results, SelectedCover, SelectedDetails, SelectedFavorite }
internal enum class AlphabetBucket { Digits, A, B, C, D, E, F, G, H, I, J, K, L, M, N, O, P, Q, R, S, T, U, V, W, X, Y, Z, Other }
internal data class AlphabetPosition(val bucket: AlphabetBucket, val priorSort: BrowseSort)

internal sealed interface NavigationLocation { val pane: NavigationPane }
internal data class ManualLocation(
    val article: NavigationToken,
    val contentRevision: Int,
    val query: String = "",
    val anchor: ContentAnchor? = null,
    val focus: ManualFocus = ManualFocus.Article,
    val focusedLink: NavigationToken? = null,
) : NavigationLocation {
    override val pane: NavigationPane get() = NavigationPane.Manual
    init {
        require(contentRevision > 0); validateNavigationQuery(query)
        require((focus == ManualFocus.Link) == (focusedLink != null))
    }
}
internal data class SettingsLocation(
    val section: SettingsSection,
    val scope: NavigationScope = NavigationScope.Global,
    val field: SettingKey? = null,
    val query: String = "",
    val anchor: ContentAnchor? = null,
    val focus: SettingsFocus = SettingsFocus.Sections,
) : NavigationLocation {
    override val pane: NavigationPane get() = NavigationPane.Settings
    init {
        validateNavigationQuery(query)
        require(focus != SettingsFocus.Control || field != null)
        if (field != null) {
            require(scope == NavigationScope.Global)
            require(section == when (field) {
                SettingKey.ManualFollow -> SettingsSection.Manual
                SettingKey.ReducedMotion, SettingKey.UiSound -> SettingsSection.Accessibility
                SettingKey.Wallpaper, SettingKey.ManualCover, SettingKey.CoverStyle -> SettingsSection.Appearance
                SettingKey.ReelSystemsOff -> SettingsSection.Library
            })
        }
    }
}
internal data class BrowseLocation(
    val tab: BrowseTab,
    val platformId: UUID? = null,
    val query: String = "",
    val sort: BrowseSort = BrowseSort.TitleAscending,
    val availability: LibraryAvailability = LibraryAvailability.All,
    val minimumRatingTenths: Int? = null,
    val ratingSourceId: UUID? = null,
    val selectedGameId: UUID? = null,
    val anchor: GameAnchor? = null,
    val focus: BrowseFocus = BrowseFocus.Results,
    val alphabet: AlphabetPosition? = null,
) : NavigationLocation {
    override val pane: NavigationPane get() = NavigationPane.Browse
    init {
        validateNavigationQuery(query)
        require(minimumRatingTenths == null || minimumRatingTenths in 0..100)
        require(alphabet == null || sort == BrowseSort.TitleAscending)
        require(focus !in setOf(BrowseFocus.SelectedCover, BrowseFocus.SelectedDetails, BrowseFocus.SelectedFavorite) || selectedGameId != null)
    }
}

internal sealed interface NavigationState { val kind: CheckpointKind }
internal data class PaneNavigation(val current: NavigationLocation, val history: List<NavigationLocation> = emptyList()) : NavigationState {
    override val kind: CheckpointKind get() = CheckpointKind.valueOf(current.pane.name)
    init { validateHistory() }
    fun validateHistory() { require(history.size <= 32 && history.all { it.pane == current.pane }) }
}
internal data class WorkspaceNavigation(val activePane: NavigationPane) : NavigationState {
    override val kind: CheckpointKind get() = CheckpointKind.Workspace
}

private fun validateNavigationQuery(query: String) {
    require(query.length <= 1024 && query.none { Character.isISOControl(it) })
    val bytes = query.toByteArray(Charsets.UTF_8)
    require(bytes.size <= 1024 && String(bytes, Charsets.UTF_8) == query)
}
