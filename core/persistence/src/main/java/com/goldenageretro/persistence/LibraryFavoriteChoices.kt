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
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.number

/** Membership only; the enclosing Favorite transaction owns the complete inverse and its atomic outcome/cursor. */
internal object LibraryFavoriteChoices {
    private data class Choice(val favorite: Boolean?, val hidden: Boolean?, val link: Long,
        val favoriteRevision: Long, val hiddenRevision: Long, val stateRevision: Long)

    suspend fun add(db: PooledConnection, meta: StoreMeta, target: LibraryCapturedTarget,
        owner: UUID, sequence: Long): LibraryFavoriteOutcome {
        if (!target.eligibleAtCapture || !eligible(db, meta, target.gameId, target.identityLinkRevision))
            return outcome(target, owner, sequence, LibraryFavoriteAdded.Missing)
        val before = current(db, target.gameId)
        if (before != null && before.link != target.identityLinkRevision)
            return outcome(target, owner, sequence, LibraryFavoriteAdded.Missing)
        if (before?.favorite == true) return outcome(target, owner, sequence, LibraryFavoriteAdded.AlreadyFavorite)
        if ((before?.favoriteRevision ?: 0L) != target.favoriteRevision)
            return outcome(target, owner, sequence, LibraryFavoriteAdded.Conflict)
        val revision = write(db, meta, target.gameId, target.identityLinkRevision, before, true)
        return LibraryFavoriteOutcome(LibraryFavoriteAdded.Added, LibraryFavoriteUndone.Pending, before?.favorite,
            target.identityLinkRevision, target.favoriteRevision, revision, 0, owner, sequence)
    }

    suspend fun undo(db: PooledConnection, meta: StoreMeta, gameId: UUID, inverse: LibraryFavoriteOutcome,
        owner: UUID): LibraryFavoriteOutcome {
        check(inverse.owner == owner && inverse.added == LibraryFavoriteAdded.Added &&
            inverse.undone == LibraryFavoriteUndone.Pending)
        if (!eligible(db, meta, gameId, inverse.link)) return inverse.copy(undone = LibraryFavoriteUndone.Missing)
        val current = current(db, gameId)
        if (current == null || current.link != inverse.link) return inverse.copy(undone = LibraryFavoriteUndone.Missing)
        // The immutable Added receipt proves ownership of this unique shared-store field revision.
        if (current.favorite != true || current.favoriteRevision != inverse.postRevision)
            return inverse.copy(undone = LibraryFavoriteUndone.Conflict)
        return inverse.copy(undone = LibraryFavoriteUndone.Removed,
            undoRevision = write(db, meta, gameId, inverse.link, current, inverse.before))
    }

    private fun outcome(target: LibraryCapturedTarget, owner: UUID, sequence: Long, result: LibraryFavoriteAdded) =
        LibraryFavoriteOutcome(result, LibraryFavoriteUndone.Pending, target.favoriteAtCapture,
            target.identityLinkRevision, target.favoriteRevision, 0, 0, owner, sequence)

    private suspend fun eligible(db: PooledConnection, meta: StoreMeta, id: UUID, link: Long): Boolean =
        UnifiedLibraryGameAdmission.canonicalLink(db, id) == link &&
            UnifiedLibraryGameAdmission.published(db, meta, id)

    private suspend fun current(db: PooledConnection, id: UUID): Choice? {
        val row = ObservedOutcomeRows(db,currentCoroutineContext()).read("library_game_state",
            listOf(number("favorite",nullable=true),number("hidden",nullable=true),number("identityLinkRevision"),
                number("favoriteRevision"),number("hiddenRevision"),number("stateRevision")),
            "gameId=?",listOf(id.toString()),1).singleOrNull() ?: return null
        fun boolean(index: Int) = row.optionalNumber(index)?.also { check(it in 0..1) }?.let { it == 1L }
        val result = Choice(boolean(0),boolean(1),row.number(2),row.number(3),row.number(4),row.number(5))
        check(result.link > 0 && result.favoriteRevision >= 0 && result.hiddenRevision >= 0 &&
            result.stateRevision > 0 && result.favoriteRevision <= result.stateRevision &&
            result.hiddenRevision <= result.stateRevision && (result.favoriteRevision != 0L || result.favorite == null))
        return result
    }

    private suspend fun write(db: PooledConnection, meta: StoreMeta, id: UUID, link: Long,
        before: Choice?, favorite: Boolean?): Long {
        val clock = checkNotNull(LibraryGameStateEpoch.current(db))
        check(meta.revision < Long.MAX_VALUE)
        val revision = meta.revision + 1
        db.usePrepared("INSERT INTO library_game_state VALUES (?,?,?,?,?,?,?) ON CONFLICT(gameId) DO UPDATE SET " +
            "favorite=excluded.favorite,hidden=excluded.hidden,identityLinkRevision=excluded.identityLinkRevision," +
            "favoriteRevision=excluded.favoriteRevision,hiddenRevision=excluded.hiddenRevision,stateRevision=excluded.stateRevision") {
            it.bindText(1,id.toString()); if (favorite == null) it.bindNull(2) else it.bindLong(2,if(favorite)1 else 0)
            if (before?.hidden == null) it.bindNull(3) else it.bindLong(3,if(before.hidden)1 else 0)
            it.bindLong(4,link); it.bindLong(5,revision); it.bindLong(6,before?.hiddenRevision ?: 0)
            it.bindLong(7,revision); it.step()
        }
        LibraryBrowseChoiceCounts.choice(db,id.toString(),clock,before?.favorite,before?.hidden,favorite,before?.hidden,meta)
        db.usePrepared("UPDATE store_meta SET revision=? WHERE id=1 AND revision=?") {
            it.bindLong(1,revision); it.bindLong(2,meta.revision); it.step()
        }
        val actual = checkNotNull(current(db,id))
        check(actual.favorite == favorite && actual.favoriteRevision == revision && actual.link == link &&
            actual.hidden == before?.hidden && actual.hiddenRevision == (before?.hiddenRevision ?: 0L))
        check(LibraryGameStateEpoch.current(db) == clock + 1 && storeRevision(db) == revision)
        return revision
    }

    internal suspend fun storeRevision(db: PooledConnection): Long = db.usePrepared("SELECT revision FROM store_meta WHERE id=1") {
        check(it.step() && it.getColumnType(0) == 1); it.getLong(0).also { value -> check(value >= 0) }
    }
}
