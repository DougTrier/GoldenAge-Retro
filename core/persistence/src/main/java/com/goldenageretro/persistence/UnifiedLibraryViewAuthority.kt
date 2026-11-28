/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Exact presentation inputs; membership never proves external access, availability or launch success. */
internal data class UnifiedLibraryViewPin(
    val head: UnifiedLibraryHeadRow,
    val build: UnifiedLibraryBuildRow,
    val outputClock: Long,
    val currentSource: UnifiedLibrarySourceStamp,
    val choiceClock: Long,
    val collection: LibraryCollectionScopeProof?,
    val aliasClock: Long = 0,
) {
    /** Ordinary source/choice revisions may leave the last complete presentation usable while it is rebuilt. */
    val updatePending: Boolean get() = currentSource != UnifiedLibraryQueries.source(build)
}

/**
 * One complete unified head, pinned in the caller's existing read transaction. Opening a reader never rebuilds,
 * probes providers or repairs state. Current canonical identities, folder membership and targets are subsequently
 * checked by the bounded page boundary; historical output alone grants none of those facts. This is a Root consumer
 * candidate, not yet wired to public Library/search/capture/launch or qualified on a runtime/device.
 */
internal object UnifiedLibraryViewAuthority {
    class StoreChanged : RuntimeException()
    class LocaleChanged : RuntimeException()
    class Changed : RuntimeException()

    /** Null means only that there is no unified head. Missing or malformed dependent authority is corruption. */
    suspend fun read(db: PooledConnection, meta: StoreMeta, titles: LibraryBrowseTitles,
        collection: LibraryCollectionSelector? = null): UnifiedLibraryViewPin? {
        currentCoroutineContext().ensureActive()
        val head = UnifiedLibraryQueries.head(db) ?: return null
        val build = checkNotNull(UnifiedLibraryQueries.read(db, UUID.fromString(head.indexId))) {
            "Unified Library head has no complete build"
        }
        if (build.ownerGeneration != meta.generation || build.sourceEpoch != meta.epoch) throw StoreChanged()
        if (build.localeTag != titles.locale.toLanguageTag() || build.sortVersion != titles.sortVersion ||
            build.normalizerVersion != titles.normalizerVersion) throw LocaleChanged()
        check(build.phase == "published" && build.activeSlot == null) { "Unified Library head is incomplete" }
        val output = checkNotNull(UnifiedLibraryEpoch.current(db)) { "Unified Library output clock unavailable" }
        // The final candidate records the expected clock INCLUDING its atomic head write. Later staging may
        // advance it further without changing this complete head; equality would hide a known-good publication.
        check(output >= build.outputRevision) { "Unified Library output clock behind publication" }
        val source = UnifiedLibrarySourceAuthority.read(db, meta, titles)
        val choices = checkNotNull(LibraryGameStateEpoch.current(db)) { "Unified Library choice clock unavailable" }
        val proof = LibraryCollectionScopeQueries.read(db, meta, collection)
        val aliases = checkNotNull(LibraryAliasEpoch.current(db)) { "Unified Library alias clock unavailable" }
        currentCoroutineContext().ensureActive()
        return UnifiedLibraryViewPin(head, build, output, source, choices, proof, aliases)
    }

    /** A page/capture continuation consumes only this exact pin; source changes are not an empty successful page. */
    suspend fun verify(db: PooledConnection, meta: StoreMeta, titles: LibraryBrowseTitles,
        expected: UnifiedLibraryViewPin) {
        val selector = expected.collection?.let { LibraryCollectionSelector(it.collectionId) }
        if (read(db, meta, titles, selector) != expected) throw Changed()
    }
}
