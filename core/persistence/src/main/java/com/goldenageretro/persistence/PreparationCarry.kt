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

/**
 * Reuse of an unchanged file's prepared result (IMPLEMENTATION-BASELINE-33). On Doug's Odin one added file made a
 * rescan redo all 5,000 files, five transactions each. A result is carried from a source only when nothing its
 * ownership decision reads can differ:
 * - the scan covers the same complete folder set as the source, each folder from the same provider namespace;
 * - the file is seen in exactly one folder, now and in the source, so no cross-folder proof is involved;
 * - its listing row and descriptor evidence are identical, the source bound it to that same folder, and the retained
 *   identity for its source key is still that game.
 *
 * Sources, tried in order: the published library, when its recorded publication basis (user decisions, rules) still
 * matches; then the most recent stopped scan's finished preparation (Continue scan, IMPLEMENTATION-BASELINE-35).
 * A Start fresh scan carries nothing. Anything else, including every refusal here, takes the full path. Carry never
 * writes an identity or a proof.
 */
internal class PreparationCarry private constructor(private val sources: List<Source>) {
    private data class Root(val fresh: String, val prior: String, val profile: String, val authority: String)

    /**
     * One source: a published build (`library_projection_input` by `buildId`) or a stopped action's current attempt
     * (`library_preparation_item` by `actionId` and `attemptId`), with its per-folder prior generation.
     */
    private class Source(val id: String, val roots: Map<String, Root>, val table: String, val key: String, val attempt: String?)

    /** The carried game for this file, or null when it must be prepared in full. */
    suspend fun carried(db: PooledConnection, receipt: ScanPublicationReceipt, row: CompletedScanObservation,
        identities: LocalLibraryIdentities): String? {
        for (source in sources) carried(db, source, receipt, row, identities)?.let { return it }
        return null
    }

    private suspend fun carried(db: PooledConnection, source: Source, receipt: ScanPublicationReceipt, row: CompletedScanObservation,
        identities: LocalLibraryIdentities): String? {
        val rootId = receipt.rootId
        val root = source.roots[rootId] ?: return null
        val document = row.metadata.documentId
        if (receipt.generationId.toString() != root.fresh) return null
        val game = db.usePrepared("SELECT i.gameId FROM ${source.table} i " +
            "JOIN scan_observation n ON n.generationId=? AND n.documentId=i.documentId " +
            "JOIN scan_observation o ON o.generationId=i.generationId AND o.documentId=i.documentId " +
            "WHERE i.${source.key}=? AND i.rootId=? AND i.documentId=? AND i.generationId=? AND i.kind='bound' AND i.reason IS NULL " +
            "AND i.ownerRootId=i.rootId AND typeof(i.gameId)='text'" + (if (source.attempt == null) "" else " AND i.attemptId=?") +
            " AND n.parentDocumentId IS o.parentDocumentId AND n.mimeType IS o.mimeType AND n.displayName IS o.displayName " +
            "AND n.sizeBytes IS o.sizeBytes AND n.lastModifiedMillis IS o.lastModifiedMillis AND n.flags IS o.flags " +
            "AND (SELECT evidenceDigest||'/'||grammar FROM scan_descriptor_observation WHERE generationId=n.generationId AND documentId=n.documentId) IS " +
            "(SELECT evidenceDigest||'/'||grammar FROM scan_descriptor_observation WHERE generationId=o.generationId AND documentId=o.documentId)") {
            it.bindText(1, root.fresh); it.bindText(2, source.id); it.bindText(3, rootId); it.bindText(4, document)
            it.bindText(5, root.prior)
            source.attempt?.let { attempt -> it.bindText(6, attempt) }
            if (it.step()) it.getText(0) else null
        } ?: return null
        // The listing row itself must be what this scan observed: the caller's row came from the fresh generation.
        if (!same(db, root.fresh, row)) return null
        for ((other, peer) in source.roots) {
            if (other == rootId) continue
            if (seen(db, peer.fresh, document) || seen(db, peer.prior, document)) return null
        }
        val identity = try { identities.findInTransaction(db, LocalLibrarySourceKey(root.profile, root.authority, document)) }
            catch (_: LocalLibraryIdentityRejected) { return null }
        return game.takeIf { identity?.gameId?.toString() == it }
    }

    private suspend fun same(db: PooledConnection, generation: String, row: CompletedScanObservation): Boolean {
        val m = row.metadata
        return db.usePrepared("SELECT 1 FROM scan_observation WHERE generationId=? AND documentId=? AND parentDocumentId IS ? " +
            "AND mimeType IS ? AND displayName IS ? AND sizeBytes IS ? AND lastModifiedMillis IS ? AND flags IS ?") {
            it.bindText(1, generation); it.bindText(2, m.documentId)
            m.parentDocumentId?.let { v -> it.bindText(3, v) } ?: it.bindNull(3)
            m.mimeType?.let { v -> it.bindText(4, v) } ?: it.bindNull(4)
            m.displayName?.let { v -> it.bindText(5, v) } ?: it.bindNull(5)
            m.sizeBytes?.let { v -> it.bindLong(6, v) } ?: it.bindNull(6)
            m.lastModifiedMillis?.let { v -> it.bindLong(7, v) } ?: it.bindNull(7)
            m.flags?.let { v -> it.bindLong(8, v) } ?: it.bindNull(8)
            it.step()
        }
    }

    private suspend fun seen(db: PooledConnection, generation: String, document: String): Boolean =
        db.usePrepared("SELECT EXISTS(SELECT 1 FROM scan_observation WHERE generationId=?1 AND documentId=?2) OR " +
            "EXISTS(SELECT 1 FROM scan_descriptor_observation WHERE generationId=?1 AND documentId=?2)") {
            it.bindText(1, generation); it.bindText(2, document); it.step() && it.getLong(0) != 0L
        }

    companion object {
        private const val MAX_ROOTS = 128

        /** Null when nothing may be carried for this action; the caller then prepares every file in full. */
        suspend fun open(db: PooledConnection, action: ScanActionSnapshot): PreparationCarry? {
            if (action.phase != "ready" || fresh(db, action.actionId.toString())) return null
            val members = ScanActionScopeQueries.page(db, action, null, MAX_ROOTS + 1)
            if (members.isEmpty() || members.size > MAX_ROOTS) return null
            val sources = listOfNotNull(
                published(db)?.let { (id, prior) -> source(db, members, id, prior, "library_projection_input", "buildId", null) },
                stopped(db, action)?.let { (id, prior, attempt) -> source(db, members, id, prior, "library_preparation_item", "actionId", attempt) },
            )
            return if (sources.isEmpty()) null else PreparationCarry(sources)
        }

        /**
         * Whether the most recent scan is one the user stopped before it published, holding prepared results of its current
         * attempt that the next scan carries through [stopped]. Only the most recent scan counts: a later scan that finished,
         * up to date or published, is marked stopped too but prepared nothing, and then the Library shows that result. The
         * stopped state promises Continue only when this is true (INV-176).
         */
        const val STOPPED_WORK_SQL: String = "SELECT 1 FROM (SELECT actionId, phase FROM scan_action WHERE rowid>${LibraryClear.WATERMARK} " +
            "ORDER BY rowid DESC LIMIT 1) s JOIN library_preparation p ON p.actionId=s.actionId " +
            "JOIN library_preparation_item i ON i.actionId=s.actionId AND i.attemptId=p.attemptId WHERE s.phase='stopped' " +
            "AND NOT EXISTS (SELECT 1 FROM library_projection_build b WHERE b.actionId=s.actionId AND b.phase='published') LIMIT 1"

        /** A Start fresh action (IMPLEMENTATION-BASELINE-35) re-checks everything. */
        suspend fun fresh(db: PooledConnection, actionId: String): Boolean =
            db.usePrepared("SELECT 1 FROM scan_action_fresh WHERE actionId=?") { it.bindText(1, actionId); it.step() }

        /** The published build and its per-folder generations, only when its recorded basis still matches. */
        private suspend fun published(db: PooledConnection): Pair<String, Map<String, String>>? {
            val head = db.usePrepared("SELECT h.buildId FROM library_projection_head h JOIN library_projection_build b ON b.buildId=h.buildId " +
                "WHERE h.sourceKind='local_library' AND b.phase='published' AND b.completeScope=1") { if (it.step()) it.getText(0) else null } ?: return null
            val basis = db.usePrepared("SELECT basisDigest, basisVersion FROM library_publication_basis WHERE buildId=?") {
                it.bindText(1, head); if (it.step()) it.getText(0) to it.getLong(1) else null
            } ?: return null
            if (!PublicationBasis.matchesForReuse(db, basis.first, basis.second)) return null
            val roots = db.usePrepared("SELECT rootId, generationId, availability, disposition FROM library_projection_root WHERE buildId=?") {
                it.bindText(1, head)
                buildList { while (it.step()) add(listOf(it.getText(0), if (it.isNull(1)) null else it.getText(1), it.getText(2), it.getText(3))) }
            }
            if (roots.any { it[1] == null || it[2] != "available" || it[3] != "replace" }) return null
            return head to roots.associate { requireNotNull(it[0]) to requireNotNull(it[1]) }
        }

        /**
         * The most recent scan the user stopped before it published, with prepared results: its generations and its
         * current preparation attempt. A finished scan's action is also marked stopped when the next one begins; it
         * never counts here, so a published result is carried only through the basis check above.
         */
        private suspend fun stopped(db: PooledConnection, action: ScanActionSnapshot): Triple<String, Map<String, String>, String>? {
            val prior = db.usePrepared("SELECT a.actionId, p.attemptId FROM scan_action a JOIN library_preparation p ON p.actionId=a.actionId " +
                "WHERE a.phase='stopped' AND a.actionId<>? AND a.rowid>${LibraryClear.WATERMARK} AND NOT EXISTS (SELECT 1 FROM library_projection_build b " +
                "WHERE b.actionId=a.actionId AND b.phase='published') ORDER BY a.rowid DESC LIMIT 1") {
                it.bindText(1, action.actionId.toString()); if (it.step()) it.getText(0) to it.getText(1) else null
            } ?: return null
            val roots = db.usePrepared("SELECT rootId, requestedGenerationId FROM scan_action_root WHERE actionId=?") {
                it.bindText(1, prior.first)
                buildList { while (it.step()) add(it.getText(0) to (if (it.isNull(1)) null else it.getText(1))) }
            }
            if (roots.any { it.second == null }) return null
            return Triple(prior.first, roots.associate { it.first to requireNotNull(it.second) }, prior.second)
        }

        /** The source, or null unless it covers exactly this scan's folders, each from the same provider namespace. */
        private suspend fun source(db: PooledConnection, members: List<ScanActionScopeQueries.Entry>, id: String,
            prior: Map<String, String>, table: String, key: String, attempt: String?): Source? {
            if (members.size != prior.size) return null
            val roots = LinkedHashMap<String, Root>()
            for (member in members) {
                val receipt = member.receipt ?: return null
                val old = prior[member.rootId] ?: return null
                val fresh = namespace(db, receipt.generationId.toString(), member.rootId) ?: return null
                if (namespace(db, old, member.rootId) != fresh) return null
                roots[member.rootId] = Root(receipt.generationId.toString(), old, fresh.first, fresh.second)
            }
            return Source(id, roots, table, key, attempt)
        }

        private suspend fun namespace(db: PooledConnection, generation: String, rootId: String): Triple<String, String, String>? =
            db.usePrepared("SELECT rootAndroidProfile, rootProviderAuthority, rootTreeDocumentId FROM scan_generation WHERE generationId=? AND rootId=?") {
                it.bindText(1, generation); it.bindText(2, rootId)
                if (it.step() && !it.isNull(0) && !it.isNull(1) && !it.isNull(2)) Triple(it.getText(0), it.getText(1), it.getText(2)) else null
            }
    }
}
