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

/**
 * One unified card as the Library draws it (step 1 of docs/plans/UNIFIED-LIBRARY-UI.md): the existing card's preview,
 * with what the preview alone cannot say: where else the game can start, and whether it has a local file now.
 */
data class UnifiedLibraryCard(
    val preview: LibraryGamePreview,
    val providerKinds: List<GameProviderKind>,
    val hasCurrentLocalSource: Boolean,
)

/** The strict mapping from a unified game to the Library's card; nothing is invented for a provider-only game. */
object UnifiedLibraryCards {
    fun of(game: UnifiedLibraryGame): UnifiedLibraryCard = UnifiedLibraryCard(
        LibraryGamePreview(
            gameId = game.gameId,
            platformId = game.platformId,
            title = game.title,
            // A title from a local file or a provider is a source label, not an identified title.
            titleSource = if (game.titleOrigin == UnifiedLibraryTitleOrigin.UNKNOWN) LibraryTitleSource.UNKNOWN
                else LibraryTitleSource.SOURCE_LABEL,
            // "Unavailable" is a local file's folder being away; a provider-only game has no folder to be away.
            unavailable = game.localUnavailable == true,
            favorite = game.favorite,
            hidden = game.hidden,
            favoriteRevision = game.favoriteRevision,
            hiddenRevision = game.hiddenRevision,
            identityLinkRevision = game.identityLinkRevision,
            // Only a game with a local file now can have its system or details edited from its file.
            editable = game.hasCurrentLocalSource,
            hasCurrentLocalSource = game.hasCurrentLocalSource,
            providerKinds = game.providerKinds,
        ),
        game.providerKinds,
        game.hasCurrentLocalSource,
    )
}
