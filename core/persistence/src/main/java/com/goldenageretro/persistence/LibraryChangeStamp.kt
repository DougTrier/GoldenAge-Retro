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
import androidx.sqlite.SQLiteStatement
import java.util.UUID

/** How a newer [LibraryChangeStamp] compares with the one a view was chosen under (baseline 250 C1). */
enum class LibraryChange {
    /** Every compared part is the same. */
    Unchanged,
    /** The generation, the published head, a game choice or the folder registry changed: a committed library change. */
    Changed,
    /**
     * Only the membership clock moved, without a committed folder choice or published change.
     * Scan staging can cause this; the broader membership clock alone never proves a published change.
     */
    MembershipOnly,
}

/**
 * What the Library shows was last committed as (baseline 250): a fixed-size stamp of the store generation, the
 * published browse head, and the guarded game-choice, folder and membership clocks. It is compared, never trusted
 * from a change notification. The browse and projection output clocks are checked as trustworthy but not compared,
 * so a scan's staged build is never taken for a published change. [browseClock] orders reset checkpoints only (252).
 * [storeRevision] proves acknowledged-write containment only; ordinary settings never become library changes.
 * [browseId] is null while no library is published.
 */
data class LibraryChangeStamp(val generation: String, val browseId: String?, val browseHeadRevision: Long,
    val gameState: Long, val roots: Long, val membership: Long, val folderChoices: Long = 0L,
    val browseClock: Long = 0L, val storeRevision: Long = 0L, val aliasClock: Long = 0L) {
    /** How this stamp differs from [base]. */
    fun against(base: LibraryChangeStamp): LibraryChange = when {
        generation != base.generation || browseId != base.browseId || browseHeadRevision != base.browseHeadRevision ||
            gameState != base.gameState || roots != base.roots || folderChoices != base.folderChoices ||
            aliasClock != base.aliasClock -> LibraryChange.Changed
        membership != base.membership -> LibraryChange.MembershipOnly
        else -> LibraryChange.Unchanged
    }
}

/** What can be said about the library's committed state now (baseline 250). */
sealed interface LibraryChangeRead {
    /** Every part was read from a trusted clock or head. */
    data class Current(val stamp: LibraryChangeStamp) : LibraryChangeRead
    /**
     * A clock or the head is missing, malformed or untrusted, or membership is exhausted: never "unchanged" and never
     * a change.
     */
    data object Unavailable : LibraryChangeRead
}

/** Reads [LibraryChangeStamp] inside the caller's transaction (baseline 250): bounded single-row reads only. */
internal object LibraryChangeStamps {
    private const val UUID_BYTES = 36
    /** The head's ID text is returned only at exactly a UUID's 36 bytes, so no oversized value is ever allocated. */
    private const val HEAD_QUERY = "SELECT CASE WHEN typeof(browseId)='text' AND length(CAST(browseId AS BLOB))=$UUID_BYTES " +
        "THEN browseId ELSE NULL END,revision,typeof(revision) FROM library_browse_head WHERE scopeKind='local_library' LIMIT 2"

    suspend fun read(db: PooledConnection, meta: StoreMeta): LibraryChangeRead {
        val browseClock = LibraryBrowseEpoch.current(db)
        val trusted = browseClock != null && LibraryProjectionEpoch.current(db) != null
        val gameState = LibraryGameStateEpoch.current(db)
        val aliases = LibraryAliasEpoch.current(db)
        val roots = RootRegistryEpoch.current(db)
        val folders = (LibraryFolderChoiceEpoch.current(db) as? FolderChoiceClock.Valid)?.revision
        // An exhausted clock can no longer show a change, so it gives no authority (as for checked hides).
        val membership = (LibraryMembershipEpoch.current(db) as? MembershipClock.Valid)?.revision
        val head = db.usePrepared(HEAD_QUERY, ::head)
        return if (!trusted || gameState == null || aliases == null || roots == null || folders == null || membership == null || head == null) {
            LibraryChangeRead.Unavailable
        } else LibraryChangeRead.Current(LibraryChangeStamp(meta.generation, head.id, head.revision, gameState, roots,
            membership, folders, browseClock, meta.revision, aliases))
    }

    /** The published head: none (no library yet), exactly one well-formed row, or null when it cannot be trusted. */
    private class Head(val id: String?, val revision: Long)

    private fun head(row: SQLiteStatement): Head? {
        if (!row.step()) return Head(null, 0L)
        val text = if (row.isNull(0)) null else row.getText(0)
        val id = text?.let { canonical(it) }
        val revision = if (id != null && row.getText(2) == "integer") row.getLong(1) else 0L
        return if (id != null && revision > 0 && !row.step()) Head(id, revision) else null
    }

    private fun canonical(text: String): String? = try {
        UUID.fromString(text).toString().takeIf { it == text }
    } catch (_: IllegalArgumentException) { null }

}

/** Exact optional evidence from the admitted game-state transaction; exposed only after its durable verification. */
internal data class StampedGameStateWrite(val write: GameStateWrite, val before: LibraryChangeStamp? = null,
    val after: LibraryChangeStamp? = null, val generation: String? = null)
