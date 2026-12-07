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
import java.util.UUID

/** A game the unified Library has only from a provider (no local file), with the title it shows. */
data class UnifiedProviderTitle(val gameId: UUID, val title: String)

/**
 * The provider-only games in the unified index, for the Library's search (step 6 of docs/plans/UNIFIED-LIBRARY-UI.md).
 * Read per provider row, visible scope only, so a hidden game is never offered and the local games (found by the
 * Library's own search, with its proofs) are not read twice. A game with two providers is listed once. A refused page
 * ends the read with what was read so far, and at most [MOST] titles are kept.
 */
object UnifiedProviderTitles {
    const val MOST = 25_000

    suspend fun read(context: Context): List<UnifiedProviderTitle> {
        val seen = LinkedHashMap<UUID, UnifiedProviderTitle>()
        for (kind in LibraryPages.PROVIDER_ROWS) {
            if (seen.size >= MOST) break
            val catalog = UnifiedLibraryCatalog.open(context)
            try {
                var view = catalog.first(UnifiedLibraryScope.LIBRARY_VISIBLE, UnifiedLibrarySelection.ProviderKind(kind))
                while (seen.size < MOST) {
                    val page = view as? UnifiedLibraryView.Page ?: break
                    for (game in page.games) {
                        offered(game.gameId, game.title, game.platformId, game.hidden, game.providerKinds.isNotEmpty())
                            ?.let { seen.putIfAbsent(it.gameId, it) }
                    }
                    view = catalog.next(page.nextToken ?: break)
                }
            } finally {
                catalog.close()
            }
        }
        return seen.values.take(MOST)
    }

    /** Offered when it has a provider, no local platform, a title to match and is not hidden. */
    internal fun offered(gameId: UUID, title: String?, platformId: String?, hidden: Boolean?,
        hasProvider: Boolean): UnifiedProviderTitle? =
        if (hasProvider && platformId == null && hidden != true && !title.isNullOrBlank()) UnifiedProviderTitle(gameId, title)
        else null
}
