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
    data object Failed : LibraryClearResult
}

/** Clears the published Library and its scan progress, with undo until the next scan. */
class LibraryClear private constructor(private val store: DurableStore) {
    /**
     * Removes the published library and scan progress. With [forgetChoices], Favorites, hidden games and manual system
     * fixes are forgotten too. Undo stays available until the next scan starts.
     */
    suspend fun clear(forgetChoices: Boolean): LibraryClearResult = try {
        val clearId = UUID.randomUUID().toString()
        val cleared = store.assetTransaction {
            // A finished scan keeps the active slot until the next one begins; only an unfinished one refuses.
            if (usePrepared("SELECT 1 FROM scan_action a WHERE a.activeSlot=1 AND NOT EXISTS (SELECT 1 FROM library_projection_build b " +
                    "WHERE b.actionId=a.actionId AND b.phase='published')") { it.step() }) return@assetTransaction false
            val projection = usePrepared("SELECT buildId, revision FROM library_projection_head WHERE sourceKind='local_library'") {
                if (it.step()) it.getText(0) to it.getLong(1) else null
            }
            val browse = usePrepared("SELECT browseId, revision FROM library_browse_head WHERE scopeKind='local_library'") {
                if (it.step()) it.getText(0) to it.getLong(1) else null
            }
            val watermark = usePrepared("SELECT coalesce(max(rowid), 0) FROM scan_action") { it.step(); it.getLong(0) }
            usePrepared("INSERT INTO library_clear(clearId, projectionBuildId, projectionRevision, browseId, browseRevision, actionWatermark, forgot, undone) " +
                "VALUES (?,?,?,?,?,?,?,0)") {
                it.bindText(1, clearId)
                projection?.let { p -> it.bindText(2, p.first); it.bindLong(3, p.second) } ?: run { it.bindNull(2); it.bindNull(3) }
                browse?.let { b -> it.bindText(4, b.first); it.bindLong(5, b.second) } ?: run { it.bindNull(4); it.bindNull(5) }
                it.bindLong(6, watermark); it.bindLong(7, if (forgetChoices) 1 else 0); it.step()
            }
            usePrepared("DELETE FROM library_browse_head WHERE scopeKind='local_library'") { it.step() }
            usePrepared("DELETE FROM library_projection_head WHERE sourceKind='local_library'") { it.step() }
            if (forgetChoices) {
                usePrepared("INSERT INTO library_clear_game_state(clearId, gameId, favorite, hidden) SELECT ?, gameId, favorite, hidden " +
                    "FROM library_game_state WHERE favorite IS NOT NULL OR hidden IS NOT NULL") { it.bindText(1, clearId); it.step() }
                // Each field's revision advances, so a write prepared before the clear is refused, never blended.
                usePrepared("UPDATE library_game_state SET favoriteRevision=favoriteRevision+1, stateRevision=stateRevision+1, favorite=NULL WHERE favorite IS NOT NULL") { it.step() }
                usePrepared("UPDATE library_game_state SET hiddenRevision=hiddenRevision+1, stateRevision=stateRevision+1, hidden=NULL WHERE hidden IS NOT NULL") { it.step() }
            }
            true
        }
        if (!cleared) LibraryClearResult.ScanActive
        else {
            if (forgetChoices) forgetFixes(clearId)
            LibraryClearResult.Cleared
        }
    } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { LibraryClearResult.Failed }

    /** True while the latest clear can still be undone: not undone, and no scan has started since. */
    suspend fun undoAvailable(): Boolean = try { store.assetTransaction { latest(this) != null } }
        catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }

    /** Puts back exactly what the latest clear removed, or does nothing once a scan has started. */
    suspend fun undo(): Boolean = try {
        val clearId = store.assetTransaction {
            val row = latest(this) ?: return@assetTransaction null
            if (row.projectionBuildId != null) usePrepared("INSERT INTO library_projection_head(sourceKind, buildId, revision) VALUES ('local_library',?,?)") {
                it.bindText(1, row.projectionBuildId); it.bindLong(2, requireNotNull(row.projectionRevision)); it.step()
            }
            if (row.browseId != null) usePrepared("INSERT INTO library_browse_head(scopeKind, browseId, revision) VALUES ('local_library',?,?)") {
                it.bindText(1, row.browseId); it.bindLong(2, requireNotNull(row.browseRevision)); it.step()
            }
            usePrepared("UPDATE library_game_state SET favoriteRevision=favoriteRevision+1, stateRevision=stateRevision+1, " +
                "favorite=(SELECT favorite FROM library_clear_game_state s WHERE s.clearId=?1 AND s.gameId=library_game_state.gameId) " +
                "WHERE gameId IN (SELECT gameId FROM library_clear_game_state WHERE clearId=?1 AND favorite IS NOT NULL)") { it.bindText(1, row.clearId); it.step() }
            usePrepared("UPDATE library_game_state SET hiddenRevision=hiddenRevision+1, stateRevision=stateRevision+1, " +
                "hidden=(SELECT hidden FROM library_clear_game_state s WHERE s.clearId=?1 AND s.gameId=library_game_state.gameId) " +
                "WHERE gameId IN (SELECT gameId FROM library_clear_game_state WHERE clearId=?1 AND hidden IS NOT NULL)") { it.bindText(1, row.clearId); it.step() }
            usePrepared("UPDATE library_clear SET undone=1 WHERE clearId=?") { it.bindText(1, row.clearId); it.step() }
            row.clearId
        } ?: return false
        restoreFixes(clearId)
        true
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

    /** Each current manual fix gets a cleared revision through the ordinary guarded path; its choice is kept for Undo. */
    private suspend fun forgetFixes(clearId: String) {
        val mappings = store.manualMappings()
        val ids = store.assetTransaction { usePrepared("SELECT mappingId FROM manual_mapping") { buildList { while (it.step()) add(it.getText(0)) } } }
        for (id in ids) {
            val current = (mappings.current(UUID.fromString(id)) as? ManualMappingCurrent.Found)?.value ?: continue
            if (current.cleared || current.selectedPlatformId == null) continue
            val result = mappings.record(change(current, null))
            val recorded = (result as? ManualMappingResult.Recorded)?.value ?: continue
            store.assetTransaction {
                usePrepared("INSERT INTO library_clear_mapping(clearId, mappingId, previousPlatformId, clearedRevision) VALUES (?,?,?,?)") {
                    it.bindText(1, clearId); it.bindText(2, id); it.bindText(3, requireNotNull(current.selectedPlatformId))
                    it.bindLong(4, recorded.revision); it.step()
                }
            }
        }
    }

    private suspend fun restoreFixes(clearId: String) {
        val mappings = store.manualMappings()
        val saved = store.assetTransaction {
            usePrepared("SELECT mappingId, previousPlatformId, clearedRevision FROM library_clear_mapping WHERE clearId=?") {
                it.bindText(1, clearId); buildList { while (it.step()) add(Triple(it.getText(0), it.getText(1), it.getLong(2))) }
            }
        }
        for ((id, platform, revision) in saved) {
            val current = (mappings.current(UUID.fromString(id)) as? ManualMappingCurrent.Found)?.value ?: continue
            // Only a fix still exactly as the clear left it is restored; a newer choice is the user's and stays.
            if (current.revision != revision) continue
            mappings.record(change(current, platform))
        }
    }

    private fun change(current: ManualMappingRecord, platform: String?) = ManualMappingChange(UUID.randomUUID(), current.mappingId,
        current.sourceRootId, current.scope, current.scopeTargetDigest, current.contentSetId, current.ancestorDocumentId,
        platform, current.revision, current.extension)

    companion object {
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
