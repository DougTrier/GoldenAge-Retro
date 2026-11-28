/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.Collections
import java.util.UUID

/** Exact Library filter. A provider kind is independent of a retro platform (baseline 301). */
sealed interface UnifiedLibrarySelection {
    data object All : UnifiedLibrarySelection
    data class RetroPlatform(val platformId: String) : UnifiedLibrarySelection {
        init { UnifiedLibrarySelector.RetroPlatform(platformId) }
    }
    data class ProviderKind(val kind: GameProviderKind) : UnifiedLibrarySelection
    data object UnresolvedLocal : UnifiedLibrarySelection
}

/** Durable choices apply to canonical games, including provider-only games. */
enum class UnifiedLibraryScope {
    SOURCE_ALL, LIBRARY_VISIBLE, FAVORITES, FAVORITES_VISIBLE, HIDDEN, UNAVAILABLE, UNRESOLVED,
}

/** Which source supplied this published title; it does not identify a launch route. */
enum class UnifiedLibraryTitleOrigin { LOCAL_SOURCE, PROVIDER_SOURCE, UNKNOWN }

/**
 * A canonical card carries no ROM path, provider locator, credentials or launch authority. Local availability is
 * nullable when there is no current local membership. Provider presence alone is never evidence of availability.
 */
class UnifiedLibraryGame internal constructor(
    val gameId: UUID,
    val title: String?,
    val titleOrigin: UnifiedLibraryTitleOrigin,
    val platformId: String?,
    val firstSeenMillis: Long?,
    val hasCurrentLocalSource: Boolean,
    val localUnavailable: Boolean?,
    val favorite: Boolean?,
    val hidden: Boolean?,
    val favoriteRevision: Long,
    val hiddenRevision: Long,
    val identityLinkRevision: Long,
    providerKinds: List<GameProviderKind>,
) {
    val providerKinds: List<GameProviderKind> = Collections.unmodifiableList(ArrayList(providerKinds))
}

/** Complete source, choices and collection proof captured together; callers cannot mint a valid stamp. */
class UnifiedLibraryStamp internal constructor(internal val pin: UnifiedLibraryViewPin) {
    val indexId: UUID get() = UUID.fromString(pin.head.indexId)
    val headRevision: Long get() = pin.head.revision
    val choiceRevision: Long get() = pin.choiceClock
    val outputRevision: Long get() = pin.outputClock
    val collection: LibraryCollectionScopeProof? get() = pin.collection
    val updatePending: Boolean get() = pin.updatePending

    /** Exact source/head/output/choice/collection equality, rather than equal display counts. */
    fun sameView(other: UnifiedLibraryStamp): Boolean = pin == other.pin
}

/** Selected current membership, rather than the number of cards on one page. */
data class UnifiedLibraryTotals(val games: Long, val unavailable: Long, val unresolvedLocal: Long)

/** A page's source proof and interpreted selection; no member establishes launch qualification. */
data class UnifiedLibrarySummary(val stamp: UnifiedLibraryStamp, val selection: UnifiedLibrarySelection,
    val scope: UnifiedLibraryScope, val totals: UnifiedLibraryTotals)

/** Read outcomes remain distinct from valid empty results and from provider launch outcomes. */
sealed interface UnifiedLibraryView {
    class Page internal constructor(val summary: UnifiedLibrarySummary, games: List<UnifiedLibraryGame>,
        val nextToken: UUID?, val letterFound: Boolean,
        internal val effectiveGenres: Map<UUID, GenreProvenance.Resolution>? = null) : UnifiedLibraryView {
        val games: List<UnifiedLibraryGame> = Collections.unmodifiableList(ArrayList(games))
    }
    data object NoView : UnifiedLibraryView
    data object LocaleChanged : UnifiedLibraryView
    data object InvalidView : UnifiedLibraryView
    data object StoreChanged : UnifiedLibraryView
    data object Unavailable : UnifiedLibraryView
    data object Cancelled : UnifiedLibraryView
    data object Busy : UnifiedLibraryView
    data object Closed : UnifiedLibraryView
    data object Changed : UnifiedLibraryView
}

/** One strict mapping shared by the public reader; never adapts a provider into a fabricated local preview. */
internal object UnifiedLibraryPresentation {
    fun selector(value: UnifiedLibrarySelection): UnifiedLibrarySelector = when (value) {
        UnifiedLibrarySelection.All -> UnifiedLibrarySelector.All
        is UnifiedLibrarySelection.RetroPlatform -> UnifiedLibrarySelector.RetroPlatform(value.platformId)
        is UnifiedLibrarySelection.ProviderKind -> UnifiedLibrarySelector.ProviderKind(value.kind)
        UnifiedLibrarySelection.UnresolvedLocal -> UnifiedLibrarySelector.UnresolvedLocal
    }

    fun selection(value: UnifiedLibrarySelector): UnifiedLibrarySelection = when (value) {
        UnifiedLibrarySelector.All -> UnifiedLibrarySelection.All
        is UnifiedLibrarySelector.RetroPlatform -> UnifiedLibrarySelection.RetroPlatform(value.platformId)
        is UnifiedLibrarySelector.ProviderKind -> UnifiedLibrarySelection.ProviderKind(value.kind)
        UnifiedLibrarySelector.UnresolvedLocal -> UnifiedLibrarySelection.UnresolvedLocal
    }

    fun scope(value: UnifiedLibraryScope): UnifiedLibraryChoiceScope = when (value) {
        UnifiedLibraryScope.SOURCE_ALL -> UnifiedLibraryChoiceScope.SOURCE_ALL
        UnifiedLibraryScope.LIBRARY_VISIBLE -> UnifiedLibraryChoiceScope.LIBRARY_VISIBLE
        UnifiedLibraryScope.FAVORITES -> UnifiedLibraryChoiceScope.FAVORITES
        UnifiedLibraryScope.FAVORITES_VISIBLE -> UnifiedLibraryChoiceScope.FAVORITES_VISIBLE
        UnifiedLibraryScope.HIDDEN -> UnifiedLibraryChoiceScope.HIDDEN
        UnifiedLibraryScope.UNAVAILABLE -> UnifiedLibraryChoiceScope.UNAVAILABLE
        UnifiedLibraryScope.UNRESOLVED -> UnifiedLibraryChoiceScope.UNRESOLVED
    }

    private fun publicScope(value: UnifiedLibraryChoiceScope): UnifiedLibraryScope = when (value) {
        UnifiedLibraryChoiceScope.SOURCE_ALL -> UnifiedLibraryScope.SOURCE_ALL
        UnifiedLibraryChoiceScope.LIBRARY_VISIBLE -> UnifiedLibraryScope.LIBRARY_VISIBLE
        UnifiedLibraryChoiceScope.FAVORITES -> UnifiedLibraryScope.FAVORITES
        UnifiedLibraryChoiceScope.FAVORITES_VISIBLE -> UnifiedLibraryScope.FAVORITES_VISIBLE
        UnifiedLibraryChoiceScope.HIDDEN -> UnifiedLibraryScope.HIDDEN
        UnifiedLibraryChoiceScope.UNAVAILABLE -> UnifiedLibraryScope.UNAVAILABLE
        UnifiedLibraryChoiceScope.UNRESOLVED -> UnifiedLibraryScope.UNRESOLVED
    }

    fun totals(value: UnifiedLibraryBrowseTotals): UnifiedLibraryTotals =
        UnifiedLibraryTotals(value.games, value.unavailable, value.unresolvedLocal)

    fun view(value: UnifiedLibraryBrowseRead): UnifiedLibraryView = when (value) {
        is UnifiedLibraryBrowseRead.Page -> UnifiedLibraryView.Page(
            UnifiedLibrarySummary(UnifiedLibraryStamp(value.pin), selection(value.selector),
                publicScope(value.scope), totals(value.totals)), value.cards.map(::game),
            value.nextToken, value.letterFound, value.effectiveGenres)
        UnifiedLibraryBrowseRead.NoView -> UnifiedLibraryView.NoView
        UnifiedLibraryBrowseRead.LocaleChanged -> UnifiedLibraryView.LocaleChanged
        UnifiedLibraryBrowseRead.InvalidView -> UnifiedLibraryView.InvalidView
        UnifiedLibraryBrowseRead.StoreChanged -> UnifiedLibraryView.StoreChanged
        UnifiedLibraryBrowseRead.Unavailable -> UnifiedLibraryView.Unavailable
        UnifiedLibraryBrowseRead.Cancelled -> UnifiedLibraryView.Cancelled
        UnifiedLibraryBrowseRead.Busy -> UnifiedLibraryView.Busy
        UnifiedLibraryBrowseRead.Closed -> UnifiedLibraryView.Closed
        UnifiedLibraryBrowseRead.Changed -> UnifiedLibraryView.Changed
    }

    private fun game(card: UnifiedLibraryBrowseCard): UnifiedLibraryGame {
        val entry = card.entry
        val local = card.localShown && entry.origin == "local"
        val origin = when (entry.titleOrigin) {
            "unknown" -> UnifiedLibraryTitleOrigin.UNKNOWN
            "source-label" -> if (entry.origin == "local") UnifiedLibraryTitleOrigin.LOCAL_SOURCE
                else UnifiedLibraryTitleOrigin.PROVIDER_SOURCE
            else -> error("Invalid unified Library title origin")
        }
        return UnifiedLibraryGame(UUID.fromString(entry.gameId), entry.displayTitle, origin,
            if (local) entry.platformId else null, entry.firstSeenMillis, local,
            if (local) card.effectiveUnavailable?.let { it == 1L } else null, card.favorite, card.hidden,
            card.favoriteRevision, card.hiddenRevision, entry.identityLinkRevision,
            card.providerKinds.map(::GameProviderKind))
    }
}
