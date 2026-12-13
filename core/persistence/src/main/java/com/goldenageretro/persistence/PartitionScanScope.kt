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

/** The facts used for this walk. A later folder edit or scanner must never inherit the earlier walk's results. */
internal data class PartitionScanScope(
    val generation: String,
    val epoch: Long,
    val registryRevision: Long,
    val includedByRoot: Map<String, Set<String>>,
    val platforms: Set<String>,
    val mappingsByRoot: Map<String, List<ActiveManualMapping>>,
    val published: PublishedRoots?,
) {
    /** An unvisited folder inherits its availability from this exact projection, even if it had no games. */
    data class PublishedRoots(
        val buildId: String,
        val revision: Long,
        val registryRevision: Long,
        val unavailable: Set<String>,
    )

    /** Check inside the writer before it changes any partitions or freezes the current checklist. */
    suspend fun matches(db: PooledConnection, meta: StoreMeta, actionId: String): Boolean {
        if (meta.generation != generation || meta.epoch != epoch) return false
        val owned = db.usePrepared(
            "SELECT 1 FROM scan_action WHERE actionId=? AND activeSlot=1 AND phase='running' AND registryRevision=?"
        ) { row ->
            row.bindText(1, actionId)
            row.bindLong(2, registryRevision)
            row.step()
        }
        return owned && RootRegistryEpoch.current(db) == registryRevision &&
            this == read(db, meta, registryRevision, installPlatforms = false)
    }

    companion object {
        suspend fun read(db: PooledConnection, meta: StoreMeta, registryRevision: Long,
            installPlatforms: Boolean): PartitionScanScope {
            val included = HashMap<String, MutableSet<String>>()
            db.usePrepared("SELECT rootId, documentId FROM library_root_include") { st ->
                while (st.step()) included.getOrPut(st.getText(0)) { LinkedHashSet() }.add(st.getText(1))
            }
            var platforms = platforms(db)
            if (installPlatforms && !platforms.containsAll(PlatformRegistry.PLATFORM_IDS)) {
                check(PlatformRegistry.install(db) is PlatformRegistryInstallResult.Installed)
                platforms = platforms(db)
                check(platforms.containsAll(PlatformRegistry.PLATFORM_IDS))
            }
            return PartitionScanScope(meta.generation, meta.epoch, registryRevision, included, platforms,
                loadActiveManualMappings(db), publishedRoots(db))
        }

        private suspend fun publishedRoots(db: PooledConnection): PublishedRoots? = db.usePrepared(
            "SELECT h.buildId, h.revision, p.registryRevision, p.completeScope, r.rootId " +
                "FROM library_projection_head h JOIN library_projection_build p ON p.buildId=h.buildId " +
                "LEFT JOIN library_projection_root r ON p.completeScope=0 AND r.buildId=p.buildId " +
                "AND r.availability='unavailable' WHERE h.sourceKind='local_library'"
        ) { row ->
            if (!row.step()) return@usePrepared null
            val buildId = row.getText(0)
            val revision = row.getLong(1)
            val registry = row.getLong(2)
            val unavailable: Set<String> = when (row.getLong(3)) {
                1L -> emptySet()
                0L -> {
                    // Without the failed root IDs a partial head cannot justify any scoped update.
                    if (row.isNull(4)) return@usePrepared null
                    buildSet { do { add(row.getText(4)) } while (row.step()) }
                }
                else -> return@usePrepared null
            }
            PublishedRoots(buildId, revision, registry, unavailable)
        }

        private suspend fun platforms(db: PooledConnection): Set<String> =
            db.usePrepared("SELECT platformId FROM platform WHERE typeof(registryVersion)='integer' " +
                "AND registryVersion>=1") { st ->
                buildSet { while (st.step()) add(st.getText(0)) }
            }

        private suspend fun loadActiveManualMappings(
            db: PooledConnection,
        ): Map<String, List<ActiveManualMapping>> {
            val mappingsByRoot = HashMap<String, MutableList<ActiveManualMapping>>()
            db.usePrepared(
                "SELECT m.sourceRootId, m.mappingId, r.mappingRevision, m.scopeKind, m.ancestorDocumentId, " +
                    "m.extension, r.selectedPlatformId " +
                    "FROM manual_mapping m " +
                    "JOIN manual_mapping_revision r ON r.mappingId = m.mappingId " +
                    "WHERE r.mappingRevision = (SELECT MAX(r2.mappingRevision) FROM manual_mapping_revision r2 WHERE " +
                    "r2.mappingId = m.mappingId) " +
                    "AND r.cleared = 0 AND r.selectedPlatformId IS NOT NULL ORDER BY m.mappingId"
            ) { st ->
                while (st.step()) {
                    val rootId = st.getText(0)
                    mappingsByRoot.getOrPut(rootId) { mutableListOf() }.add(
                        ActiveManualMapping(
                            mappingId = st.getText(1),
                            mappingRevision = st.getLong(2),
                            scopeKind = st.getText(3),
                            ancestorDocumentId = if (st.isNull(4)) null else st.getText(4),
                            extension = if (st.isNull(5)) null else st.getText(5),
                            selectedPlatformId = st.getText(6),
                        )
                    )
                }
            }
            return mappingsByRoot
        }
    }
}
