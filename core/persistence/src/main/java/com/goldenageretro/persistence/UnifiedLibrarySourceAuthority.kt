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

/** Both origin clocks are checked even on provider-only installs; invalid local state is never absence. */
internal object UnifiedLibrarySourceAuthority {
    suspend fun read(db: PooledConnection, meta: StoreMeta,
        titles: LibraryBrowseTitles): UnifiedLibrarySourceStamp {
        check(meta.id == 1 && GameProviderCommands.canonicalUuid(meta.generation) &&
            meta.epoch > 0 && meta.revision >= 0) { "Unified source metadata corrupt" }
        val generation = UUID.fromString(meta.generation)
        val browseClock = checkNotNull(LibraryBrowseEpoch.current(db)) { "Unified browse clock unavailable" }
        val membership = LibraryMembershipEpoch.current(db)
        check(membership is MembershipClock.Valid) { "Unified membership clock unavailable" }
        check(ProviderLibraryGuards.valid(db)) { "Unified provider ownership guards unavailable" }
        val head = LibraryBrowseQueries.head(db)
        if (head != null) {
            val build = checkNotNull(LibraryBrowseQueries.read(db, UUID.fromString(head.browseId))) {
                "Unified local head has no build"
            }
            check(build.ownerGeneration == meta.generation && build.phase == "published" && build.activeSlot == null) {
                "Unified local build owner/phase invalid"
            }
            check(build.localeTag == titles.locale.toLanguageTag() && build.sortVersion == titles.sortVersion &&
                build.normalizerVersion == titles.normalizerVersion) { "Unified local collation changed" }
            val source = checkNotNull(LibraryProjectionQueries.read(db, UUID.fromString(build.sourceBuildId))) {
                "Unified local build has no ROM projection"
            }
            val counts = checkNotNull(LibraryProjectionCounts.read(db, source.buildId, "all")) {
                "Unified local source counts unavailable"
            }
            check(source.phase == "published" && source.ownerGeneration == meta.generation &&
                build.sourceHeadRevision == Math.addExact(source.priorHeadRevision, 1) &&
                build.scannedCount == source.entryCount && build.visibleCount == counts.entryCount &&
                build.unavailableCount == counts.unavailableCount &&
                build.unclassifiedCount == counts.unclassifiedCount) { "Unified local source proof invalid" }
        }
        return UnifiedLibrarySourceStamp(ProviderReadStamp(generation, meta.epoch, meta.revision),
            head?.browseId?.let(UUID::fromString), head?.revision, browseClock, membership.revision,
            titles.locale.toLanguageTag(), titles.sortVersion, titles.normalizerVersion)
    }
}
