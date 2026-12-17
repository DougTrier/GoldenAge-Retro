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
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PooledConnection
import androidx.room.PrimaryKey
import java.util.UUID
import kotlinx.coroutines.CancellationException

/**
 * Clear games database (IMPLEMENTATION-BASELINE-37). Doug: "we should have a clear games database with a prompt for
 * confirmation because it is a distructive action". The record keeps exactly what was removed so Undo can put it back
 * until the next scan starts. Nothing outside the app's own store is ever touched.
 */
@Entity(tableName = "library_clear")
internal data class LibraryClearRow(@PrimaryKey val clearId: String, val projectionBuildId: String?, val projectionRevision: Long?,
    val browseId: String?, val browseRevision: Long?, val actionWatermark: Long, val forgot: Long, val undone: Long)

@Entity(tableName = "library_clear_game_state", primaryKeys = ["clearId", "gameId"], foreignKeys = [
    ForeignKey(entity = LibraryClearRow::class, parentColumns = ["clearId"], childColumns = ["clearId"], onDelete = ForeignKey.RESTRICT),
])
internal data class LibraryClearGameStateRow(val clearId: String, val gameId: String, val favorite: Long?, val hidden: Long?)

@Entity(tableName = "library_clear_mapping", primaryKeys = ["clearId", "mappingId"], foreignKeys = [
    ForeignKey(entity = LibraryClearRow::class, parentColumns = ["clearId"], childColumns = ["clearId"], onDelete = ForeignKey.RESTRICT),
])
internal data class LibraryClearMappingRow(val clearId: String, val mappingId: String, val previousPlatformId: String?, val clearedRevision: Long)

/** What clearing the Library did. */
sealed interface LibraryClearResult {
    data object Cleared : LibraryClearResult
    /** A scan is active; stop it first. Nothing was changed. */
    data object ScanActive : LibraryClearResult
    /**
     * The library heads were cleared, but one or more optional manual-mapping clears could not finish (INV-FA-03).
     * Undo remains available to restore every journaled item.
     */
    data object Partial : LibraryClearResult
    data object Failed : LibraryClearResult
}

/** What undoing a Library clear did (INV-5D-01). */
sealed interface LibraryUndoResult {
    /** Library heads, favorites/hidden choices, and every eligible manual fix were restored. */
    data object Restored : LibraryUndoResult
    /**
     * Library heads, favorites/hidden choices, and available-root fixes were restored, while [skippedIneligibleMappings]
     * manual fixes belonging to removed or unavailable folders could not be reapplied (INV-5D-01).
     */
    data class PartialRestored(val restoredMappings: Int, val skippedIneligibleMappings: Int) : LibraryUndoResult
    /** Nothing to undo (no active clear receipt, or a newer scan has already started). */
    data object NothingToUndo : LibraryUndoResult
    /** Undo could not complete due to a storage or revision refusal; the receipt remains retryable. */
    data object Failed : LibraryUndoResult
}

/** Clears the published Library and its scan progress, with undo until the next scan. */
class LibraryClear private constructor(private val store: DurableStore) {
    /**
     * Removes the published library and scan progress. With [forgetChoices], Favorites, hidden games and manual system
     * fixes are forgotten too. Undo stays available until the next scan starts.
     *
     * Repeat clears while a reversible clear is already standing coalesce into the original baseline receipt rather
     * than inserting an empty shadow receipt that would destroy Undo (INV-FA-02). Heads, game state, and eligible
     * manual-mapping clears commit atomically inside one transaction so a concurrent scan cannot interleave (INV-FA-03,
     * INV-5D-01).
     */
    suspend fun clear(forgetChoices: Boolean): LibraryClearResult {
        return try {
            val mappings = if (forgetChoices) store.manualMappings() else null
            store.assetTransaction { meta ->
                // A finished scan keeps the active slot until the next one begins; only an unfinished one refuses.
                if (usePrepared("SELECT 1 FROM scan_action a WHERE a.activeSlot=1 AND NOT EXISTS (SELECT 1 FROM library_projection_build b " +
                        "WHERE b.actionId=a.actionId AND b.phase='published')") { it.step() }) {
                    return@assetTransaction LibraryClearResult.ScanActive
                }
                val standing = latest(this)
                val clearId = if (standing != null) {
                    // INV-FA-02: Coalesce repeat clears into the standing baseline so Undo preserves original heads and state.
                    if (forgetChoices && standing.forgot == 0L) {
                        usePrepared("UPDATE library_clear SET forgot=1 WHERE clearId=?") { it.bindText(1, standing.clearId); it.step() }
                        snapshotAndClearGameState(this, standing.clearId)
                    }
                    standing.clearId
                } else {
                    val newId = UUID.randomUUID().toString()
                    val projection = usePrepared("SELECT buildId, revision FROM library_projection_head WHERE sourceKind='local_library'") {
                        if (it.step()) it.getText(0) to it.getLong(1) else null
                    }
                    val browse = usePrepared("SELECT browseId, revision FROM library_browse_head WHERE scopeKind='local_library'") {
                        if (it.step()) it.getText(0) to it.getLong(1) else null
                    }
                    val watermark = usePrepared("SELECT coalesce(max(rowid), 0) FROM scan_action") { it.step(); it.getLong(0) }
                    usePrepared("INSERT INTO library_clear(clearId, projectionBuildId, projectionRevision, browseId, browseRevision, actionWatermark, forgot, undone) " +
                        "VALUES (?,?,?,?,?,?,?,0)") {
                        it.bindText(1, newId)
                        projection?.let { p -> it.bindText(2, p.first); it.bindLong(3, p.second) } ?: run { it.bindNull(2); it.bindNull(3) }
                        browse?.let { b -> it.bindText(4, b.first); it.bindLong(5, b.second) } ?: run { it.bindNull(4); it.bindNull(5) }
                        it.bindLong(6, watermark); it.bindLong(7, if (forgetChoices) 1 else 0); it.step()
                    }
                    usePrepared("DELETE FROM library_browse_head WHERE scopeKind='local_library'") { it.step() }
                    usePrepared("DELETE FROM library_projection_head WHERE sourceKind='local_library'") { it.step() }
                    if (forgetChoices) snapshotAndClearGameState(this, newId)
                    newId
                }
                val allFixesHandled = if (forgetChoices && mappings != null) {
                    forgetFixesInTransaction(this, meta, mappings, clearId)
                } else {
                    true
                }
                retireExpiredSnapshotsInTransaction(this)
                if (!allFixesHandled) LibraryClearResult.Partial else LibraryClearResult.Cleared
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            LibraryClearResult.Failed
        }
    }

    private suspend fun snapshotAndClearGameState(db: PooledConnection, clearId: String) {
        db.usePrepared("INSERT OR IGNORE INTO library_clear_game_state(clearId, gameId, favorite, hidden) SELECT ?, gameId, favorite, hidden " +
            "FROM library_game_state WHERE favorite IS NOT NULL OR hidden IS NOT NULL") { it.bindText(1, clearId); it.step() }
        // Each field's revision advances, so a write prepared before the clear is refused, never blended.
        db.usePrepared("UPDATE library_game_state SET favoriteRevision=favoriteRevision+1, stateRevision=stateRevision+1, favorite=NULL WHERE favorite IS NOT NULL") { it.step() }
        db.usePrepared("UPDATE library_game_state SET hiddenRevision=hiddenRevision+1, stateRevision=stateRevision+1, hidden=NULL WHERE hidden IS NOT NULL") { it.step() }
    }

    /** True while the latest clear can still be undone: not undone, and no scan has started since. */
    suspend fun undoAvailable(): Boolean = try { store.assetTransaction { latest(this) != null } }
        catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }

    /**
     * Puts back what the latest clear removed inside a single atomic transaction, or does nothing once a scan has
     * started. Unaffected heads, favorites/hidden choices, and available-root fixes are always restored even when a
     * mapped folder was removed or became unavailable before Undo (INV-5D-01, INV-FA-03).
     */
    suspend fun undo(): Boolean = when (undoDetailed()) {
        LibraryUndoResult.Restored, is LibraryUndoResult.PartialRestored -> true
        LibraryUndoResult.NothingToUndo, LibraryUndoResult.Failed -> false
    }

    /** Atomic undo returning exact recovery details, including any removed-root mappings skipped (INV-5D-01). */
    suspend fun undoDetailed(): LibraryUndoResult = try {
        val mappings = store.manualMappings()
        store.assetTransaction { meta ->
            val row = latest(this) ?: return@assetTransaction LibraryUndoResult.NothingToUndo
            val mappingRestore = restoreFixesInTransaction(this, meta, mappings, row.clearId)
            if (mappingRestore.fatalFailure) {
                throw UndoAborted()
            }
            if (row.projectionBuildId != null) usePrepared("INSERT OR REPLACE INTO library_projection_head(sourceKind, buildId, revision) VALUES ('local_library',?,?)") {
                it.bindText(1, row.projectionBuildId); it.bindLong(2, requireNotNull(row.projectionRevision)); it.step()
            }
            if (row.browseId != null) usePrepared("INSERT OR REPLACE INTO library_browse_head(scopeKind, browseId, revision) VALUES ('local_library',?,?)") {
                it.bindText(1, row.browseId); it.bindLong(2, requireNotNull(row.browseRevision)); it.step()
            }
            usePrepared("UPDATE library_game_state SET favoriteRevision=favoriteRevision+1, stateRevision=stateRevision+1, " +
                "favorite=(SELECT favorite FROM library_clear_game_state s WHERE s.clearId=?1 AND s.gameId=library_game_state.gameId) " +
                "WHERE gameId IN (SELECT gameId FROM library_clear_game_state WHERE clearId=?1 AND favorite IS NOT NULL)") { it.bindText(1, row.clearId); it.step() }
            usePrepared("UPDATE library_game_state SET hiddenRevision=hiddenRevision+1, stateRevision=stateRevision+1, " +
                "hidden=(SELECT hidden FROM library_clear_game_state s WHERE s.clearId=?1 AND s.gameId=library_game_state.gameId) " +
                "WHERE gameId IN (SELECT gameId FROM library_clear_game_state WHERE clearId=?1 AND hidden IS NOT NULL)") { it.bindText(1, row.clearId); it.step() }
            usePrepared("UPDATE library_clear SET undone=1 WHERE clearId=?") { it.bindText(1, row.clearId); it.step() }
            // X05: Retire consumed undone snapshots (children before parent, FK-safe) so repeated Clear/Undo cycles stay bounded.
            retireExpiredSnapshotsInTransaction(this)
            if (mappingRestore.skippedIneligible > 0) {
                LibraryUndoResult.PartialRestored(mappingRestore.restored, mappingRestore.skippedIneligible)
            } else {
                LibraryUndoResult.Restored
            }
        }
    } catch (_: UndoAborted) {
        LibraryUndoResult.Failed
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        LibraryUndoResult.Failed
    }

    private class UndoAborted : RuntimeException()

    private data class MappingRestoreSummary(
        val restored: Int,
        val skippedIneligible: Int,
        val fatalFailure: Boolean,
    )

    private suspend fun latest(db: PooledConnection): LibraryClearRow? {
        val row = db.usePrepared("SELECT clearId, projectionBuildId, projectionRevision, browseId, browseRevision, actionWatermark, forgot, undone " +
            "FROM library_clear ORDER BY rowid DESC LIMIT 1") {
            if (!it.step()) null else LibraryClearRow(it.getText(0), if (it.isNull(1)) null else it.getText(1), if (it.isNull(2)) null else it.getLong(2),
                if (it.isNull(3)) null else it.getText(3), if (it.isNull(4)) null else it.getLong(4), it.getLong(5), it.getLong(6), it.getLong(7))
        } ?: return null
        if (row.undone != 0L) return null
        val scanned = db.usePrepared("SELECT 1 FROM scan_action WHERE rowid>? LIMIT 1") { it.bindLong(1, row.actionWatermark); it.step() }
        val published = db.usePrepared("SELECT 1 FROM library_projection_head WHERE sourceKind='local_library'") { it.step() }
        return row.takeIf { !scanned && !published }
    }

    /**
     * Retires expired (`undone = 1`) Clear/Undo snapshot rows in foreign-key-safe order (children before parents)
     * inside the active transaction while preserving any live `undone = 0` receipt (X05 / INV-5D-01).
     */
    private suspend fun retireExpiredSnapshotsInTransaction(db: PooledConnection) {
        db.usePrepared("DELETE FROM library_clear_game_state WHERE clearId IN (SELECT clearId FROM library_clear WHERE undone=1)") { it.step() }
        db.usePrepared("DELETE FROM library_clear_mapping WHERE clearId IN (SELECT clearId FROM library_clear WHERE undone=1)") { it.step() }
        db.usePrepared("DELETE FROM library_clear WHERE undone=1") { it.step() }
    }

    /**
     * Journals each eligible manual fix inverse BEFORE mutating it inside the same clear transaction (INV-FA-03,
     * INV-5D-01, X03). Clears mappings on currently available roots and reports `false` (`LibraryClearResult.Partial`)
     * if any temporarily disconnected root (`temporary_unavailable`) still retains an active system fix.
     */
    private suspend fun forgetFixesInTransaction(
        db: PooledConnection,
        meta: StoreMeta,
        mappings: ManualMappings,
        clearId: String,
    ): Boolean {
        val ids = db.usePrepared(
            "SELECT m.mappingId FROM manual_mapping m INNER JOIN library_root r ON r.rootId = m.sourceRootId WHERE r.availability='available'",
        ) { buildList { while (it.step()) add(it.getText(0)) } }
        var allCleared = true
        for (id in ids) {
            val uuid = UUID.fromString(id)
            val current = when (val read = mappings.currentInTransaction(db, meta, uuid)) {
                is ManualMappingCurrent.Found -> read.value
                ManualMappingCurrent.Absent -> continue
                ManualMappingCurrent.StoreChanged, ManualMappingCurrent.Unavailable -> { allCleared = false; continue }
            }
            if (current.cleared || current.selectedPlatformId == null) continue
            val previousPlatform = current.selectedPlatformId
            db.usePrepared("INSERT OR IGNORE INTO library_clear_mapping(clearId, mappingId, previousPlatformId, clearedRevision) VALUES (?,?,?,?)") {
                it.bindText(1, clearId); it.bindText(2, id); it.bindText(3, previousPlatform)
                it.bindLong(4, PENDING_CLEAR_REVISION); it.step()
            }
            val recorded = (mappings.recordInTransaction(db, meta, change(current, null)) as? ManualMappingResult.Recorded)?.value
            if (recorded == null) {
                allCleared = false
                db.usePrepared("DELETE FROM library_clear_mapping WHERE clearId=? AND mappingId=? AND clearedRevision=?") {
                    it.bindText(1, clearId); it.bindText(2, id); it.bindLong(3, PENDING_CLEAR_REVISION); it.step()
                }
                continue
            }
            db.usePrepared("UPDATE library_clear_mapping SET clearedRevision=? WHERE clearId=? AND mappingId=?") {
                it.bindLong(1, recorded.revision); it.bindText(2, clearId); it.bindText(3, id); it.step()
            }
        }
        // X03: Active manual mappings on temporarily disconnected roots survive Clear; never report complete forget when any exist.
        val retainedOfflineFix = db.usePrepared(
            "SELECT 1 FROM manual_mapping m " +
                "INNER JOIN library_root r ON r.rootId = m.sourceRootId " +
                "INNER JOIN manual_mapping_revision rev ON rev.mappingId = m.mappingId " +
                "WHERE r.availability='temporary_unavailable' " +
                "AND rev.mappingRevision = (SELECT max(rev2.mappingRevision) FROM manual_mapping_revision rev2 WHERE rev2.mappingId = m.mappingId) " +
                "AND rev.cleared = 0 AND rev.selectedPlatformId IS NOT NULL LIMIT 1",
        ) { it.step() }
        if (retainedOfflineFix) allCleared = false
        return allCleared
    }

    /**
     * Restores every journaled manual fix whose cleared state is still owned by this clear inside the atomic undo
     * transaction (INV-FA-03, INV-5D-01). A removed/unavailable root returns [ManualMappingResult.ScopeIneligible] and
     * is counted as skipped rather than stranding unrelated games, heads, or available-root fixes.
     */
    private suspend fun restoreFixesInTransaction(
        db: PooledConnection,
        meta: StoreMeta,
        mappings: ManualMappings,
        clearId: String,
    ): MappingRestoreSummary {
        val saved = db.usePrepared("SELECT mappingId, previousPlatformId, clearedRevision FROM library_clear_mapping WHERE clearId=?") {
            it.bindText(1, clearId); buildList { while (it.step()) add(Triple(it.getText(0), it.getText(1), it.getLong(2))) }
        }
        var restored = 0
        var skippedIneligible = 0
        for ((id, platform, revision) in saved) {
            val current = when (val read = mappings.currentInTransaction(db, meta, UUID.fromString(id))) {
                is ManualMappingCurrent.Found -> read.value
                ManualMappingCurrent.Absent -> continue
                ManualMappingCurrent.StoreChanged, ManualMappingCurrent.Unavailable ->
                    return MappingRestoreSummary(restored, skippedIneligible, fatalFailure = true)
            }
            if (!current.cleared && current.selectedPlatformId == platform) continue
            val ownedByClear = if (revision == PENDING_CLEAR_REVISION) {
                current.cleared && current.selectedPlatformId == null
            } else {
                current.revision == revision
            }
            if (!ownedByClear) continue
            when (mappings.recordInTransaction(db, meta, change(current, platform))) {
                is ManualMappingResult.Recorded, is ManualMappingResult.AlreadyRecorded -> restored++
                ManualMappingResult.ScopeIneligible -> skippedIneligible++
                else -> return MappingRestoreSummary(restored, skippedIneligible, fatalFailure = true)
            }
        }
        return MappingRestoreSummary(restored, skippedIneligible, fatalFailure = false)
    }

    private fun change(current: ManualMappingRecord, platform: String?) = ManualMappingChange(UUID.randomUUID(), current.mappingId,
        current.sourceRootId, current.scope, current.scopeTargetDigest, current.contentSetId, current.ancestorDocumentId,
        platform, current.revision, current.extension)

    companion object {
        private const val PENDING_CLEAR_REVISION = -1L
        const val CREATE_CLEAR = "CREATE TABLE library_clear (clearId TEXT NOT NULL, projectionBuildId TEXT, projectionRevision INTEGER, " +
            "browseId TEXT, browseRevision INTEGER, actionWatermark INTEGER NOT NULL, forgot INTEGER NOT NULL, undone INTEGER NOT NULL, PRIMARY KEY(clearId))"
        const val CREATE_STATE = "CREATE TABLE library_clear_game_state (clearId TEXT NOT NULL, gameId TEXT NOT NULL, favorite INTEGER, hidden INTEGER, " +
            "PRIMARY KEY(clearId, gameId), FOREIGN KEY(clearId) REFERENCES library_clear(clearId) ON UPDATE NO ACTION ON DELETE RESTRICT)"
        const val CREATE_MAPPING = "CREATE TABLE library_clear_mapping (clearId TEXT NOT NULL, mappingId TEXT NOT NULL, previousPlatformId TEXT, " +
            "clearedRevision INTEGER NOT NULL, PRIMARY KEY(clearId, mappingId), FOREIGN KEY(clearId) REFERENCES library_clear(clearId) ON UPDATE NO ACTION ON DELETE RESTRICT)"
        private const val STORE_NAME = "goldenage-retro.db"

        fun open(context: Context): LibraryClear = LibraryClear(DurableStore.open(context.applicationContext, STORE_NAME))
        internal fun forTesting(store: DurableStore) = LibraryClear(store)

        /** Stopped scans at or before the latest standing clear are never continued (baseline 37). */
        const val WATERMARK = "(SELECT coalesce(max(actionWatermark), 0) FROM library_clear WHERE undone=0)"
    }
}
