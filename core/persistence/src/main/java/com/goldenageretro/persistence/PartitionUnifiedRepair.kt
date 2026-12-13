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
import androidx.room.PooledConnection
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.delay

/** Settings guidance only. A superseded local summary cannot describe the current combined view. */
suspend fun LibraryBrowseSummary.combinedRepairPending(context: Context): Boolean? {
    val store = DurableStore.open(context.applicationContext, LibraryShelf.STORE_NAME)
    val titles = LibraryBrowseTitles(Locale.getDefault().toLanguageTag())
    // A publisher owns its candidate until it finishes. Never compete for its tryLock from a settings read.
    while (store.publishing()) delay(250)
    return PartitionUnifiedRepair.pending(store, this, titles)
}

private fun DurableStore.publishing() = scanForegroundGate.isLocked || unifiedPublicationGate.isLocked

/** Capture the exact candidate with the local head before a walk, then compare both on return. */
internal data class PartitionUnifiedRepair(val restart: UnifiedLibraryRestart?) {
    companion object {
        suspend fun pending(store: DurableStore, summary: LibraryBrowseSummary, titles: LibraryBrowseTitles): Boolean? {
            if (store.publishing()) return null
            val pending = store.libraryPublicationRead { meta, live ->
                val head = LibraryBrowseQueries.head(this) ?: return@libraryPublicationRead null
                if (head.browseId != summary.browseId.toString()) return@libraryPublicationRead null
                val build = LibraryBrowseQueries.read(this, summary.browseId) ?: return@libraryPublicationRead null
                val source = LibraryProjectionQueries.head(this) ?: return@libraryPublicationRead null
                if (build.sourceBuildId != summary.sourceBuildId.toString() ||
                    build.ownerGeneration != meta.generation ||
                    build.phase != "published" || build.activeSlot != null ||
                    source.buildId != build.sourceBuildId ||
                    source.revision != build.sourceHeadRevision) return@libraryPublicationRead null
                live()
                required(this, meta, head.browseId, titles) != null
            }
            return pending.takeUnless { store.publishing() }
        }

        suspend fun required(db: PooledConnection, meta: StoreMeta, browseId: String,
            titles: LibraryBrowseTitles): PartitionUnifiedRepair? {
            // A provider refresh can stage a separate candidate without ever changing the browse ID.
            val active = UnifiedLibraryQueries.active(db)
            if (active != null) {
                val candidate = UnifiedLibraryRestart(UUID.fromString(active.indexId), active.buildRevision)
                return PartitionUnifiedRepair(candidate)
            }
            val head = UnifiedLibraryQueries.head(db) ?: return PartitionUnifiedRepair(null)
            val build = UnifiedLibraryQueries.read(db, UUID.fromString(head.indexId))
            // A setting or favorite can advance store_meta.revision without changing either output.
            val current = build != null && build.phase == "published" && build.activeSlot == null &&
                build.ownerGeneration == meta.generation && build.sourceEpoch == meta.epoch &&
                build.sourceBrowseId == browseId && build.localeTag == titles.locale.toLanguageTag() &&
                build.sortVersion == titles.sortVersion && build.normalizerVersion == titles.normalizerVersion &&
                // Clear/Undo and interrupted retirement can advance the clock without replacing the head.
                build.sourceBrowseClock == LibraryBrowseEpoch.current(db) &&
                build.outputRevision == UnifiedLibraryEpoch.current(db)
            return if (current) null else PartitionUnifiedRepair(null)
        }
    }
}
