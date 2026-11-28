/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.Collections
import java.util.UUID

/** Exact source snapshot for projection input; no member confers availability or launch authority (298). */
internal data class UnifiedLibrarySourceStamp(
    val provider: ProviderReadStamp,
    val browseId: UUID?,
    val browseHeadRevision: Long?,
    val browseClock: Long,
    val membershipRevision: Long,
    val localeTag: String,
    val sortVersion: String,
    val normalizerVersion: Long,
)

/** Existing local browse evidence. A provider game never fabricates these ROM/source identifiers. */
internal data class UnifiedLibraryLocalSource(
    val originBuildId: UUID,
    val sourceGenerationId: UUID,
    val sourceDocumentId: String,
    val platformId: String?,
    val classification: String,
    val unavailable: Boolean,
    val displayTitle: String?,
)

/** One canonical UUID with independent source observations; lists are bounded before defensive copying. */
internal class UnifiedLibrarySourceGame(
    val gameId: UUID,
    val identityLinkRevision: Long,
    val local: UnifiedLibraryLocalSource?,
    providerTargets: List<ProviderTargetView>,
    val firstSeenMillis: Long?,
) {
    val providerTargets: List<ProviderTargetView>
    init {
        require(providerTargets.size <= 128)
        this.providerTargets = boundedSourceCopy(providerTargets, 128)
    }
}

/** UUID-text keyset; every continuation must compare the entire source stamp. */
internal data class UnifiedLibrarySourceCursor(val stamp: UnifiedLibrarySourceStamp, val afterGameId: UUID)

internal sealed interface UnifiedLibrarySourceRead {
    /** At most48 source games, in canonical UUID-text order; lookahead is never the next cursor. */
    class Page(val stamp: UnifiedLibrarySourceStamp, games: List<UnifiedLibrarySourceGame>,
        val next: UnifiedLibrarySourceCursor?) : UnifiedLibrarySourceRead {
        val games: List<UnifiedLibrarySourceGame>
        init {
            require(games.size <= 48)
            this.games = boundedSourceCopy(games, 48)
        }
    }
    data object Changed : UnifiedLibrarySourceRead
}

internal enum class UnifiedLibrarySourceOrigin { LOCAL, PROVIDER }

/** Rebuildable source-label draft. Nullable unavailable denotes not observed, never success or missing. */
internal class UnifiedLibrarySourceDraft(
    val gameId: UUID,
    val identityLinkRevision: Long,
    val origin: UnifiedLibrarySourceOrigin,
    val local: UnifiedLibraryLocalSource?,
    val firstSeenMillis: Long?,
    providerKinds: List<String>,
    val platformId: String?,
    val classification: String,
    val unavailable: Boolean?,
    val displayTitle: String?,
    val titleOrigin: String,
    val normalizedTitle: String?,
    val alphaGroup: String?,
    val unknownOrder: Long,
    sortKey: ByteArray?,
) {
    val providerKinds: List<String>
    private val retainedSortKey: ByteArray?
    val sortKey: ByteArray? get() = retainedSortKey?.clone()
    init {
        require(providerKinds.size <= 128)
        this.providerKinds = boundedSourceCopy(providerKinds, 128)
        require(sortKey == null || sortKey.size <= 16_384)
        retainedSortKey = sortKey?.clone()
    }
}

/** Bound traversal too: a malformed or concurrently changed collection cannot evade its declared size. */
private fun <T> boundedSourceCopy(values: Collection<T>, limit: Int): List<T> {
    val size = values.size
    require(size in 0..limit)
    val result = ArrayList<T>(size)
    for (value in values) {
        require(result.size < limit)
        result.add(value)
    }
    require(result.size == size)
    return Collections.unmodifiableList(result)
}
