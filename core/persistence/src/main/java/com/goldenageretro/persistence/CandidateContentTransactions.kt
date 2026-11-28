/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** Shared row storage only; each caller must first validate its own receipt, provenance and ownership boundary. */
internal object CandidateContentTransactions {
    suspend fun record(db: androidx.room.PooledConnection, meta: StoreMeta, plan: DescriptorRelationshipPlan,
        candidate: UnclassifiedLocalGameCandidate, layout: UnclassifiedContentLayoutResult.Layout,
        hooks: CandidateAdmissionLifecycleHooks? = null, checkpoint: () -> Unit = {}): UnclassifiedCandidateAdmissionResult = with(db) {
        val existing = usePrepared("SELECT kind, canonicalGameId, linkRevision, tombstoned FROM game_identity WHERE gameId=?") {
            it.bindText(1, candidate.gameId.toString()); if (!it.step()) null else listOf(it.getText(0), if (it.isNull(1)) null else it.getText(1), it.getLong(2).toString(), it.getLong(3).toString())
        }
        if (existing != null) {
            hooks?.onCandidatePresent?.invoke(this, meta)?.let { return@with it }
            val result = if (existing == listOf("local_unclassified", null, "1", "0") && layoutEquivalent(this, plan, layout)) {
                UnclassifiedCandidateAdmissionResult.AlreadyRecorded
            } else UnclassifiedCandidateAdmissionResult.Conflict
            val completed = hooks?.onExistingCandidate?.invoke(this, meta, result) ?: result
            if (completed == UnclassifiedCandidateAdmissionResult.AlreadyRecorded && hooks?.onExistingCandidate != null) {
                requireNewLayout(this, plan, candidate, layout)
            }
            return@with completed
        }
        hooks?.beforeNewCandidate?.invoke(this, meta)?.let { return@with it }
        usePrepared("INSERT INTO game_identity(gameId, kind, canonicalGameId, linkRevision, tombstoned) VALUES (?, 'local_unclassified', NULL, 1, 0)") { it.bindText(1, candidate.gameId.toString()); it.step() }
        requireOneInsert(this); checkpoint()
        layout.sets.forEach { set ->
            usePrepared("INSERT INTO content_set(setId, gameId, rootId, relationshipVersion) VALUES (?, ?, ?, ?)") { it.bindText(1,set.setId.toString()); it.bindText(2,set.gameId.toString()); it.bindText(3,plan.receipt.rootId); it.bindLong(4, if (set.tracks.isEmpty()) 1L else 2L); it.step() }
            requireOneInsert(this); checkpoint()
            set.members.forEach { member -> usePrepared("INSERT INTO content_member(setId, ordinal, role, documentIdentity, relativeLocator, evidenceHash) VALUES (?, ?, ?, ?, ?, ?)") {
                it.bindText(1,set.setId.toString()); it.bindLong(2,member.ordinal.toLong()); it.bindText(3,member.role); it.bindText(4,member.documentIdentity); if (member.relativeLocator == null) it.bindNull(5) else it.bindText(5,member.relativeLocator); it.bindText(6,member.evidenceHash); it.step()
            }; requireOneInsert(this); checkpoint() }
            set.tracks.forEach { track -> usePrepared("INSERT INTO content_track(setId, ordinal, memberOrdinal, trackNumber, mode, indexFrames, evidenceHash) VALUES (?, ?, ?, ?, ?, ?, ?)") {
                it.bindText(1, set.setId.toString()); it.bindLong(2, track.ordinal.toLong()); it.bindLong(3, track.memberOrdinal.toLong()); it.bindLong(4, track.trackNumber.toLong()); it.bindText(5, track.mode); it.bindLong(6, track.indexFrames); it.bindText(7, track.evidenceHash); it.step()
            }; requireOneInsert(this); checkpoint() }
        }
        requireNewLayout(this, plan, candidate, layout)
        hooks?.afterNewCandidate?.invoke(this, meta)?.let { throw CandidateAdmissionRollback(it) }
        // Completion can write outcome/batch rows in this transaction; their triggers cannot alter our layout.
        if (hooks?.afterNewCandidate != null) requireNewLayout(this, plan, candidate, layout)
        UnclassifiedCandidateAdmissionResult.Recorded
    }

    private suspend fun requireOneInsert(db: androidx.room.PooledConnection) {
        val changed = db.usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) }
        if (changed != 1L) throw CandidateAdmissionRollback(UnclassifiedCandidateAdmissionResult.ConstraintRefused)
    }

    suspend fun requireNewLayout(db: androidx.room.PooledConnection, plan: DescriptorRelationshipPlan,
        candidate: UnclassifiedLocalGameCandidate, layout: UnclassifiedContentLayoutResult.Layout) {
        val identity = db.usePrepared("SELECT 1 FROM game_identity WHERE gameId=? AND kind='local_unclassified' AND canonicalGameId IS NULL AND linkRevision=1 AND tombstoned=0") {
            it.bindText(1, candidate.gameId.toString()); it.step()
        }
        if (!identity || !layoutEquivalent(db, plan, layout)) {
            throw CandidateAdmissionRollback(UnclassifiedCandidateAdmissionResult.ConstraintRefused)
        }
    }

    private suspend fun layoutEquivalent(db: androidx.room.PooledConnection, plan: DescriptorRelationshipPlan, layout: UnclassifiedContentLayoutResult.Layout): Boolean {
        val setCount = db.usePrepared("SELECT COUNT(*) FROM content_set WHERE gameId=?") { it.bindText(1, layout.sets.first().gameId.toString()); check(it.step()); it.getLong(0) }
        if (setCount != layout.sets.size.toLong()) return false
        return layout.sets.all { set ->
            val setMatches = db.usePrepared("SELECT COUNT(*) FROM content_set WHERE setId=? AND gameId=? AND rootId=? AND relationshipVersion=?") {
                it.bindText(1,set.setId.toString()); it.bindText(2,set.gameId.toString()); it.bindText(3,plan.receipt.rootId); it.bindLong(4, if (set.tracks.isEmpty()) 1L else 2L); check(it.step()); it.getLong(0) == 1L
            }
            val memberCount = db.usePrepared("SELECT COUNT(*) FROM content_member WHERE setId=?") { it.bindText(1,set.setId.toString()); check(it.step()); it.getLong(0) }
            val trackCount = db.usePrepared("SELECT COUNT(*) FROM content_track WHERE setId=?") { it.bindText(1, set.setId.toString()); check(it.step()); it.getLong(0) }
            setMatches && memberCount == set.members.size.toLong() && trackCount == set.tracks.size.toLong() && set.members.all { member ->
                db.usePrepared("SELECT COUNT(*) FROM content_member WHERE setId=? AND ordinal=? AND role=? AND documentIdentity=? AND ((relativeLocator IS NULL AND ? IS NULL) OR relativeLocator=?) AND evidenceHash=?") {
                    it.bindText(1,set.setId.toString()); it.bindLong(2,member.ordinal.toLong()); it.bindText(3,member.role); it.bindText(4,member.documentIdentity)
                    if (member.relativeLocator == null) it.bindNull(5) else it.bindText(5,member.relativeLocator)
                    if (member.relativeLocator == null) it.bindNull(6) else it.bindText(6,member.relativeLocator)
                    it.bindText(7,member.evidenceHash); check(it.step()); it.getLong(0) == 1L
                }
            } && set.tracks.all { track -> db.usePrepared("SELECT COUNT(*) FROM content_track WHERE setId=? AND ordinal=? AND memberOrdinal=? AND trackNumber=? AND mode=? AND indexFrames=? AND evidenceHash=?") {
                it.bindText(1, set.setId.toString()); it.bindLong(2, track.ordinal.toLong()); it.bindLong(3, track.memberOrdinal.toLong()); it.bindLong(4, track.trackNumber.toLong()); it.bindText(5, track.mode); it.bindLong(6, track.indexFrames); it.bindText(7, track.evidenceHash); check(it.step()); it.getLong(0) == 1L
            } }
        }
    }

}
