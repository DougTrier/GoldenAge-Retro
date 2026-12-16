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

/** Clears the published Library and its scan progress, with undo until the next scan. */
class LibraryClear private constructor(private val store: DurableStore) {
    /**
     * Removes the published library and scan progress. With [forgetChoices], Favorites, hidden games and manual system
     * fixes are forgotten too. Undo stays available until the next scan starts.
     *
     * Repeat clears while a reversible clear is already standing coalesce into the original baseline receipt rather
     * than inserting an empty shadow receipt that would destroy Undo (INV-FA-02). Manual mapping inverses are journaled
     * durably before mutation, and failures return [LibraryClearResult.Partial] rather than claiming nothing changed
     * (INV-FA-03).
     */
    suspend fun clear(forgetChoices: Boolean): LibraryClearResult {
        var headsCommitted = false
        return try {
            val clearId = store.assetTransaction {
                // A finished scan keeps the active slot until the next one begins; only an unfinished one refuses.
                if (usePrepared("SELECT 1 FROM scan_action a WHERE a.activeSlot=1 AND NOT EXISTS (SELECT 1 FROM library_projection_build b " +
                        "WHERE b.actionId=a.actionId AND b.phase='published')") { it.step() }) return@assetTransaction null
                val standing = latest(this)
                if (standing != null) {
                    // INV-FA-02: Coalesce repeat clears into the standing baseline so Undo preserves original heads and state.
                    if (forgetChoices && standing.forgot == 0L) {
                        usePrepared("UPDATE library_clear SET forgot=1 WHERE clearId=?") { it.bindText(1, standing.clearId); it.step() }
                        snapshotAndClearGameState(this, standing.clearId)
                    }
                    return@assetTransaction standing.clearId
                }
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
            } ?: return LibraryClearResult.ScanActive
            headsCommitted = true
            if (forgetChoices && !forgetFixes(clearId)) LibraryClearResult.Partial
            else LibraryClearResult.Cleared
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (headsCommitted) LibraryClearResult.Partial else LibraryClearResult.Failed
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
     * Puts back exactly what the latest clear removed, or does nothing once a scan has started.
     * Restores all journaled manual mappings and verifies each record result before marking the receipt undone so an
     * interrupted or partially refused undo remains retryable (INV-FA-03).
     */
    suspend fun undo(): Boolean = try {
        val pending = store.assetTransaction { latest(this) } ?: return false
        if (!restoreFixes(pending.clearId)) return false
        store.assetTransaction {
            val row = latest(this) ?: return@assetTransaction false
            if (row.clearId != pending.clearId) return@assetTransaction false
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
            true
        }
    } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }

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
     * Journals each manual fix inverse BEFORE mutating it so a crash or refusal between steps never loses the previous
     * platform assignment (INV-FA-03). Returns true only when every active manual fix was cleanly cleared and recorded.
     */
    private suspend fun forgetFixes(clearId: String): Boolean {
        val mappings = store.manualMappings()
        val ids = store.assetTransaction { usePrepared("SELECT mappingId FROM manual_mapping") { buildList { while (it.step()) add(it.getText(0)) } } }
        var allCleared = true
        for (id in ids) {
            val uuid = UUID.fromString(id)
            val current = when (val read = mappings.current(uuid)) {
                is ManualMappingCurrent.Found -> read.value
                ManualMappingCurrent.Absent -> continue
                ManualMappingCurrent.StoreChanged, ManualMappingCurrent.Unavailable -> { allCleared = false; continue }
            }
            if (current.cleared || current.selectedPlatformId == null) continue
            val previousPlatform = current.selectedPlatformId
            // Journal inverse intent BEFORE clearing (clearedRevision = -1 marks pending mutation).
            store.assetTransaction {
                usePrepared("INSERT OR IGNORE INTO library_clear_mapping(clearId, mappingId, previousPlatformId, clearedRevision) VALUES (?,?,?,?)") {
                    it.bindText(1, clearId); it.bindText(2, id); it.bindText(3, previousPlatform)
                    it.bindLong(4, PENDING_CLEAR_REVISION); it.step()
                }
            }
            val recorded = (mappings.record(change(current, null)) as? ManualMappingResult.Recorded)?.value
            if (recorded == null) {
                allCleared = false
                // Remove the pending journal row only if the mapping is confirmed still untouched.
                val after = (mappings.current(uuid) as? ManualMappingCurrent.Found)?.value
                if (after != null && !after.cleared && after.selectedPlatformId == previousPlatform) {
                    store.assetTransaction {
                        usePrepared("DELETE FROM library_clear_mapping WHERE clearId=? AND mappingId=? AND clearedRevision=?") {
                            it.bindText(1, clearId); it.bindText(2, id); it.bindLong(3, PENDING_CLEAR_REVISION); it.step()
                        }
                    }
                }
                continue
            }
            store.assetTransaction {
                usePrepared("UPDATE library_clear_mapping SET clearedRevision=? WHERE clearId=? AND mappingId=?") {
                    it.bindLong(1, recorded.revision); it.bindText(2, clearId); it.bindText(3, id); it.step()
                }
            }
        }
        return allCleared
    }

    /**
     * Restores every journaled manual fix whose cleared state is still owned by this clear (including crash-interrupted
     * entries journaled with [PENDING_CLEAR_REVISION]), returning false if any restore record is refused (INV-FA-03).
     */
    private suspend fun restoreFixes(clearId: String): Boolean {
        val mappings = store.manualMappings()
        val saved = store.assetTransaction {
            usePrepared("SELECT mappingId, previousPlatformId, clearedRevision FROM library_clear_mapping WHERE clearId=?") {
                it.bindText(1, clearId); buildList { while (it.step()) add(Triple(it.getText(0), it.getText(1), it.getLong(2))) }
            }
        }
        for ((id, platform, revision) in saved) {
            val current = when (val read = mappings.current(UUID.fromString(id))) {
                is ManualMappingCurrent.Found -> read.value
                ManualMappingCurrent.Absent -> continue
                ManualMappingCurrent.StoreChanged, ManualMappingCurrent.Unavailable -> return false
            }
            // Already restored (e.g. retrying Undo after an earlier partial attempt).
            if (!current.cleared && current.selectedPlatformId == platform) continue
            val ownedByClear = if (revision == PENDING_CLEAR_REVISION) {
                current.cleared && current.selectedPlatformId == null
            } else {
                current.revision == revision
            }
            // Only a fix still as the clear left it is restored; a newer user choice stays.
            if (!ownedByClear) continue
            if (mappings.record(change(current, platform)) !is ManualMappingResult.Recorded) return false
        }
        return true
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
