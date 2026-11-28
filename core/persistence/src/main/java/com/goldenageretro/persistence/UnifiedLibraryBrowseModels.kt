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
import java.util.UUID

/** Exact presentation selection; provider groups are not fabricated retro platforms (baseline 301). */
internal sealed interface UnifiedLibrarySelector {
    data object All : UnifiedLibrarySelector
    data class RetroPlatform(val platformId: String) : UnifiedLibrarySelector {
        init { require(platformId.length in 1..256 && platformId.none { it.isISOControl() } &&
            platformId.toByteArray(Charsets.UTF_8).size <= 256) }
    }
    data class ProviderKind(val kind: GameProviderKind) : UnifiedLibrarySelector
    data object UnresolvedLocal : UnifiedLibrarySelector
}

/** Existing durable choices apply once per canonical UUID, independently of source origin. */
internal enum class UnifiedLibraryChoiceScope {
    SOURCE_ALL, LIBRARY_VISIBLE, FAVORITES, FAVORITES_VISIBLE, HIDDEN, UNAVAILABLE, UNRESOLVED,
}

/** Nullable availability is unobserved provider state, never a launch or access promise. */
internal data class UnifiedLibraryBrowseCard(val entry: UnifiedLibraryEntryRow,
    val favorite: Boolean?, val hidden: Boolean?, val favoriteRevision: Long, val hiddenRevision: Long,
    val providerKinds: List<String>, val localShown: Boolean,
    val effectiveUnavailable: Long? = entry.unavailable)

internal data class UnifiedLibraryBrowseTotals(val games: Long, val unavailable: Long, val unresolvedLocal: Long)
internal data class UnifiedLibraryBrowseGroup(val selector: UnifiedLibrarySelector,
    val games: Long, val unavailable: Long)
internal data class UnifiedLibraryBrowseGroups(val totals: UnifiedLibraryBrowseTotals,
    val groups: List<UnifiedLibraryBrowseGroup>)

/** Counts are for the selected current membership; the complete immutable head remains independently pinned. */
internal sealed interface UnifiedLibraryBrowseRead {
    data class Page(val pin: UnifiedLibraryViewPin, val selector: UnifiedLibrarySelector,
        val scope: UnifiedLibraryChoiceScope, val totals: UnifiedLibraryBrowseTotals,
        val cards: List<UnifiedLibraryBrowseCard>, val nextToken: UUID?, val letterFound: Boolean,
        val effectiveGenres: Map<UUID, GenreProvenance.Resolution>? = null) : UnifiedLibraryBrowseRead
    data object NoView : UnifiedLibraryBrowseRead
    data object LocaleChanged : UnifiedLibraryBrowseRead
    data object InvalidView : UnifiedLibraryBrowseRead
    data object StoreChanged : UnifiedLibraryBrowseRead
    data object Unavailable : UnifiedLibraryBrowseRead
    data object Cancelled : UnifiedLibraryBrowseRead
    data object Busy : UnifiedLibraryBrowseRead
    data object Closed : UnifiedLibraryBrowseRead
    data object Changed : UnifiedLibraryBrowseRead
}
