/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.UUID

/**
 * Where the Library's cards come from: the unified index (docs/plans/UNIFIED-LIBRARY-UI.md, step 7, baseline 648), one
 * card per canonical game whether it came from a scan or a provider. The local projection stays the scanner's own
 * publication input and the source of the search's proofs; it is no longer read for the Library's pages.
 */
interface LibraryPageSession {
    suspend fun first(scope: LibraryBrowseScope, filter: LibraryPlatformFilter?, letter: String?,
        collection: LibraryCollectionSelector?): LibraryBrowseView
    suspend fun next(token: UUID): LibraryBrowseView
    fun close()
}

/** Opens a Library page session on the unified index. */
object LibraryPages {
    suspend fun open(context: Context): LibraryPageSession = UnifiedPages(UnifiedLibraryCatalog.forLibrary(context))

    /** The unified index, its pages drawn as the same cards ([UnifiedLibraryCards]). */
    private class UnifiedPages(private val catalog: UnifiedLibraryCatalog) : LibraryPageSession {
        private var scope = LibraryBrowseScope.LIBRARY_VISIBLE

        override suspend fun first(scope: LibraryBrowseScope, filter: LibraryPlatformFilter?, letter: String?,
            collection: LibraryCollectionSelector?): LibraryBrowseView {
            this.scope = scope
            return view(catalog.first(scope(scope), selection(filter), letter, collection), scope)
        }

        override suspend fun next(token: UUID) = view(catalog.next(token), scope)
        override fun close() = catalog.close()
    }

    /** The local scopes, one for one. */
    internal fun scope(scope: LibraryBrowseScope): UnifiedLibraryScope = when (scope) {
        LibraryBrowseScope.SOURCE_ALL -> UnifiedLibraryScope.SOURCE_ALL
        LibraryBrowseScope.LIBRARY_VISIBLE -> UnifiedLibraryScope.LIBRARY_VISIBLE
        LibraryBrowseScope.LOCAL_FAVORITES -> UnifiedLibraryScope.FAVORITES
        LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE -> UnifiedLibraryScope.FAVORITES_VISIBLE
        LibraryBrowseScope.LOCAL_HIDDEN -> UnifiedLibraryScope.HIDDEN
        LibraryBrowseScope.LIBRARY_UNAVAILABLE -> UnifiedLibraryScope.UNAVAILABLE
        LibraryBrowseScope.LIBRARY_UNRESOLVED -> UnifiedLibraryScope.UNRESOLVED
    }

    /**
     * A provider's sidebar row (step 3): a reserved key in the platform filter's place, `provider:` and the provider's
     * wire name. No stored platform key has this form (platform keys are catalog IDs), so it can never select a retro
     * platform, and only the unified source reads it.
     */
    const val PROVIDER_KEY_PREFIX = "provider:"

    /** The providers that have a sidebar row of their own, in their order there. */
    val PROVIDER_ROWS: List<GameProviderKind> = listOf(GameProviderKind.ANDROID, GameProviderKind.MOONLIGHT,
        GameProviderKind.STEAM, GameProviderKind.APP_SHORTCUT)

    fun providerKey(kind: GameProviderKind): String = PROVIDER_KEY_PREFIX + kind.wire

    /** The provider a reserved key names, or null for every other key (a retro platform, or none). */
    fun providerKind(platformId: String?): GameProviderKind? =
        platformId?.takeIf { it.startsWith(PROVIDER_KEY_PREFIX) }?.let { key -> PROVIDER_ROWS.firstOrNull { providerKey(it) == key } }

    /**
     * No filter is every game; a filter with no platform is the games with no system yet; a provider's reserved key is
     * that provider's games; else that platform.
     */
    internal fun selection(filter: LibraryPlatformFilter?): UnifiedLibrarySelection {
        val provider = providerKind(filter?.platformId)
        return when {
            filter == null -> UnifiedLibrarySelection.All
            provider != null -> UnifiedLibrarySelection.ProviderKind(provider)
            filter.platformId == null -> UnifiedLibrarySelection.UnresolvedLocal
            else -> UnifiedLibrarySelection.RetroPlatform(filter.platformId)
        }
    }

    /** The key the screen holds for a unified selection: the platform, a provider's reserved key, or none. */
    internal fun viewKey(selection: UnifiedLibrarySelection): String? = when (selection) {
        is UnifiedLibrarySelection.RetroPlatform -> selection.platformId
        is UnifiedLibrarySelection.ProviderKind -> providerKey(selection.kind)
        else -> null
    }

    /** A unified read as the local read the screen already handles; every outcome keeps its meaning. */
    internal fun view(view: UnifiedLibraryView, scope: LibraryBrowseScope): LibraryBrowseView = when (view) {
        is UnifiedLibraryView.Page -> {
            val stamp = view.summary.stamp
            val totals = view.summary.totals
            LibraryBrowseView.Page(
                LibraryBrowseSummary(browseId = stamp.indexId, sourceBuildId = stamp.indexId, completeScope = true,
                    visibleCount = totals.games, unavailableCount = totals.unavailable,
                    unclassifiedCount = totals.unresolvedLocal, updatePending = stamp.updatePending,
                    userStateEpoch = stamp.choiceRevision,
                    platformId = viewKey(view.summary.selection),
                    scope = scope, collection = stamp.collection, unified = view.summary),
                view.games.map { UnifiedLibraryCards.of(it).preview }, view.nextToken, view.letterFound)
        }
        UnifiedLibraryView.NoView -> LibraryBrowseView.NoView
        UnifiedLibraryView.LocaleChanged -> LibraryBrowseView.LocaleChanged
        UnifiedLibraryView.InvalidView -> LibraryBrowseView.InvalidView
        UnifiedLibraryView.StoreChanged -> LibraryBrowseView.StoreChanged
        UnifiedLibraryView.Unavailable -> LibraryBrowseView.Unavailable
        UnifiedLibraryView.Cancelled -> LibraryBrowseView.Cancelled
        UnifiedLibraryView.Busy -> LibraryBrowseView.Busy
        UnifiedLibraryView.Closed -> LibraryBrowseView.Closed
        UnifiedLibraryView.Changed -> LibraryBrowseView.Changed
    }
}
