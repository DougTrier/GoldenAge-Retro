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
import androidx.room.PooledConnection
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * The SHA-256 of one library file as the scan last saw it (slice 1 of docs/plans/LIBRARY-ALIASES-DESIGN.md; INV-541).
 * A row counts only while the current scan still sees the same size and modified time; anything else is hashed again.
 * It is evidence for proving two games are the same release, never a merge by itself.
 */
@Entity(tableName = "game_content_hash", primaryKeys = ["rootId", "documentId"])
internal data class GameContentHashRow(val rootId: String, val documentId: String, val sizeBytes: Long,
    val lastModifiedMillis: Long, val sha256: String)

/** Two additive empty tables (hashes and [GameAliasRow]); only a copied generation 68 is migrated, nothing else is touched. */
internal object GameContentHashMigration {
    const val FROM = 68
    const val TO = 69

    /** Exactly the table SQL Room exports for schema 69, so a fresh and a migrated store have the same shape. */
    val CREATE = listOf(
        "CREATE TABLE IF NOT EXISTS `game_content_hash` (`rootId` TEXT NOT NULL, `documentId` TEXT NOT NULL, " +
            "`sizeBytes` INTEGER NOT NULL, `lastModifiedMillis` INTEGER NOT NULL, `sha256` TEXT NOT NULL, " +
            "PRIMARY KEY(`rootId`, `documentId`))",
        "CREATE TABLE IF NOT EXISTS `game_alias` (`copyGameId` TEXT NOT NULL, `keptGameId` TEXT NOT NULL, " +
            "`split` INTEGER NOT NULL, PRIMARY KEY(`copyGameId`))",
    )
}

internal object SchemaSixtyEightToSixtyNine : Migration(GameContentHashMigration.FROM, GameContentHashMigration.TO) {
    override fun migrate(connection: SQLiteConnection) { GameContentHashMigration.CREATE.forEach(connection::execSQL) }
}

/** One file to hash: where it is (its folder's grant and document) and what the scan saw. */
data class ContentHashTarget(val rootId: String, val documentId: String, val treeUri: String, val displayName: String,
    val sizeBytes: Long, val lastModifiedMillis: Long)

/**
 * Hashes of shown library files. Only single-file games are nominated, and only when another shown game on the same
 * platform has exactly the same size and file name (ignoring case). A confirmed missing copy also nominates changed
 * names on its platform/size; only full hashes can reassociate its release. Unconfirmed equal-sized games alone never
 * trigger a library-wide hashing pass. Sheets and playlists (`.cue`, `.gdi`, `.m3u`) wait for their sets' slice.
 */
class GameContentHashes internal constructor(private val store: DurableStore) {
    /** Reassociate verified changed locators only with an unambiguous, previously confirmed Show once release. */
    suspend fun reconcileRelocations(): Int {
        val caller = currentCoroutineContext()
        var linked = 0
        repeat(GameAliases.MAX) {
            caller.ensureActive()
            val committed = store.callerBoundTransaction { meta ->
                val aliasBefore = checkNotNull(LibraryAliasEpoch.current(this)) { "Alias proof clock unavailable" }
                val head = head(this) ?: return@callerBoundTransaction null
                val match = relocation(this, head) ?: return@callerBoundTransaction null
                caller.ensureActive()
                val command = GameStateSet(UUID.fromString(meta.generation), meta.epoch, UUID.randomUUID(),
                    match.first, GameStateField.Hidden, 1, 0, true)
                val result = LibraryGameStateTransactions.set(this, meta, command, command.digest(),
                    UndoJournal.now(this))
                check(result is GameStateWrite.Durable) { "Relocation hide was not acknowledged" }
                usePrepared("INSERT INTO game_alias(copyGameId,keptGameId,split) VALUES (?,?,0)") {
                    it.bindText(1, match.first.toString()); it.bindText(2, match.second.toString()); it.step()
                }
                check(usePrepared("SELECT changes()") { it.step() && it.getLong(0) == 1L })
                check((LibraryAliasEpoch.current(this) ?: error("Alias proof clock unavailable")) > aliasBefore)
                caller.ensureActive()
                RelocationWrite(command, result, match.second)
            } ?: return linked
            // Verify the exact receipt. Failure propagates; this pass never retries an unknown write.
            check(store.assetTransaction {
                LibraryGameStateTransactions.receiptMatches(this, committed.command.operationId,
                    committed.command.gameId, GameStateField.Hidden, 1, 0,
                    committed.command.digest(), committed.result) &&
                    usePrepared("SELECT 1 FROM game_alias WHERE copyGameId=? AND keptGameId=? AND split=0") {
                        it.bindText(1, committed.command.gameId.toString())
                        it.bindText(2, committed.kept.toString()); it.step()
                    }
            }) { "Relocation acknowledgment unavailable" }
            linked++
        }
        return linked
    }

    private suspend fun relocation(db: PooledConnection, head: String): Pair<UUID, UUID>? =
        db.usePrepared("$SHOWN_FILES, $CONFIRMED_FILES, $HASHED_FILES " +
            "SELECT DISTINCT s.gameId,k.kept FROM hashed s JOIN known k ON k.platformId=s.platformId " +
            "AND k.size=s.size AND k.sha=s.sha WHERE s.unavailable=0 AND s.gameId<>k.kept AND k.split=0 " +
            "AND NOT EXISTS (SELECT 1 FROM game_alias a WHERE a.copyGameId=s.gameId OR a.keptGameId=s.gameId) " +
            "AND NOT EXISTS (SELECT 1 FROM known x WHERE x.platformId=s.platformId AND x.size=s.size " +
            "AND x.sha=s.sha AND (x.split<>0 OR x.kept<>k.kept)) " +
            "AND NOT EXISTS (SELECT 1 FROM game_alias a WHERE a.copyGameId=k.kept) " +
            "AND EXISTS (SELECT 1 FROM game_identity i WHERE i.gameId=k.kept AND i.kind='local_library' " +
            "AND i.canonicalGameId IS NULL AND i.tombstoned=0 AND i.linkRevision=1) " +
            "AND EXISTS (SELECT 1 FROM game_alias a JOIN library_game_state u ON u.gameId=a.copyGameId " +
            "WHERE a.keptGameId=k.kept AND a.split=0 AND u.hidden=1) " +
            "AND NOT EXISTS (SELECT 1 FROM shown x LEFT JOIN game_content_hash h ON h.rootId=x.rootId " +
            "AND h.documentId=x.documentId AND h.sizeBytes=x.size AND h.lastModifiedMillis=x.modified " +
            "WHERE x.unavailable=0 AND x.platformId=s.platformId AND x.size=s.size AND h.sha256 IS NULL " +
            "AND NOT EXISTS (SELECT 1 FROM game_alias a WHERE a.copyGameId=x.gameId OR a.keptGameId=x.gameId)) " +
            "AND (SELECT COUNT(*) FROM hashed x WHERE x.unavailable=0 AND x.platformId=s.platformId " +
            "AND x.sha=s.sha AND NOT EXISTS (SELECT 1 FROM game_alias a WHERE a.copyGameId=x.gameId " +
            "OR a.keptGameId=x.gameId))=1 " +
            UNEDITED_SOURCE + "ORDER BY s.gameId,k.kept LIMIT 1") {
            it.bindText(1, head)
            if (it.step()) UUID.fromString(it.getText(0)) to UUID.fromString(it.getText(1)) else null
        }

    private data class RelocationWrite(val command: GameStateSet, val result: GameStateWrite.Durable, val kept: UUID)

    /**
     * Up to [limit] nominated files with no current hash, smallest first, so the most pairs finish soonest; [after]
     * continues past a file already offered (one that could not be read stays behind the cursor).
     */
    suspend fun nominated(after: ContentHashTarget? = null, limit: Int = BATCH): List<ContentHashTarget> {
        require(limit in 1..BATCH)
        return store.assetTransaction {
            val head = head(this) ?: return@assetTransaction emptyList()
            val keyset = if (after == null) "" else "AND (s.size, s.rootId, s.documentId) > (?, ?, ?) "
            usePrepared("$SHOWN_FILES, $CONFIRMED_FILES, dup AS " +
                "(SELECT platformId, size, lower(name) AS folded FROM shown " +
                "GROUP BY platformId, size, lower(name) HAVING COUNT(*)>=2) " +
                "SELECT s.rootId,s.documentId,s.tree,s.name,s.size,s.modified FROM shown s WHERE s.unavailable=0 " +
                "AND (EXISTS (SELECT 1 FROM dup d WHERE d.platformId=s.platformId AND d.size=s.size " +
                "AND d.folded=lower(s.name)) OR EXISTS (SELECT 1 FROM known k WHERE k.platformId=s.platformId " +
                "AND k.size=s.size AND k.split=0)) AND NOT EXISTS (SELECT 1 FROM " +
                "game_content_hash h WHERE h.rootId=s.rootId AND h.documentId=s.documentId AND h.sizeBytes=s.size " +
                "AND h.lastModifiedMillis=s.modified) " + keyset + "ORDER BY s.size, s.rootId, s.documentId LIMIT ?") {
                var index = 1
                it.bindText(index++, head)
                if (after != null) {
                    it.bindLong(index++, after.sizeBytes); it.bindText(index++, after.rootId)
                    it.bindText(index++, after.documentId)
                }
                it.bindLong(index, limit.toLong())
                buildList {
                    while (it.step()) add(ContentHashTarget(it.getText(0), it.getText(1), it.getText(2), it.getText(3),
                        it.getLong(4), it.getLong(5)))
                }
            }
        }
    }

    /**
     * Records [sha256] for [target] only while the shown library still has that file with the same size and modified
     * time; false when the scan has moved on, so a hash never outlives the file it was read from.
     */
    suspend fun record(target: ContentHashTarget, sha256: String): Boolean {
        require(sha256.matches(SHA256))
        return store.assetTransaction {
            val aliasBefore = checkNotNull(LibraryAliasEpoch.current(this)) { "Alias proof clock unavailable" }
            val head = head(this) ?: return@assetTransaction false
            val current = usePrepared("$SHOWN_FILES SELECT 1 FROM shown WHERE rootId=? AND documentId=? AND size=? " +
                "AND modified=? LIMIT 1") {
                it.bindText(1, head); it.bindText(2, target.rootId); it.bindText(3, target.documentId)
                it.bindLong(4, target.sizeBytes); it.bindLong(5, target.lastModifiedMillis)
                it.step()
            }
            if (!current) return@assetTransaction false
            usePrepared("INSERT OR REPLACE INTO game_content_hash(rootId,documentId,sizeBytes,lastModifiedMillis,sha256) " +
                "VALUES (?,?,?,?,?)") {
                it.bindText(1, target.rootId); it.bindText(2, target.documentId); it.bindLong(3, target.sizeBytes)
                it.bindLong(4, target.lastModifiedMillis); it.bindText(5, sha256)
                it.step()
            }
            check((LibraryAliasEpoch.current(this) ?: error("Alias proof clock unavailable")) > aliasBefore)
            true
        }
    }

    /** The current hash of a shown file, or null when it has none or the file changed since. */
    suspend fun current(rootId: String, documentId: String): String? = store.assetTransaction {
        val head = head(this) ?: return@assetTransaction null
        usePrepared("$SHOWN_FILES SELECT h.sha256 FROM shown s JOIN game_content_hash h ON h.rootId=s.rootId AND " +
            "h.documentId=s.documentId AND h.sizeBytes=s.size AND h.lastModifiedMillis=s.modified " +
            "WHERE s.rootId=? AND s.documentId=? LIMIT 1") {
            it.bindText(1, head); it.bindText(2, rootId); it.bindText(3, documentId)
            if (it.step()) it.getText(0) else null
        }
    }

    private suspend fun head(db: PooledConnection): String? =
        db.usePrepared("SELECT browseId FROM library_browse_head WHERE scopeKind='local_library'") {
            if (it.step()) it.getText(0) else null
        }

    companion object {
        const val BATCH = 64

        fun open(context: Context): GameContentHashes =
            GameContentHashes(DurableStore.open(context.applicationContext, "goldenage-retro.db"))

        internal fun forTesting(store: DurableStore) = GameContentHashes(store)

        private val SHA256 = Regex("[0-9a-f]{64}")

        private const val HASHED_FILES = "hashed AS (SELECT s.*,h.sha256 AS sha FROM shown s " +
            "JOIN game_content_hash h " +
            "ON h.rootId=s.rootId AND h.documentId=s.documentId AND h.sizeBytes=s.size " +
            "AND h.lastModifiedMillis=s.modified WHERE length(h.sha256)=64 AND h.sha256 NOT GLOB '*[^0-9a-f]*')"

        private const val CONFIRMED_FILES = "members AS (SELECT copyGameId AS gameId,keptGameId AS kept,split " +
            "FROM game_alias " +
            "UNION SELECT keptGameId,keptGameId,split FROM game_alias), " +
            "known AS (SELECT DISTINCT m.kept,m.split,s.platformId,s.size,h.sha256 AS sha FROM shown s " +
            "JOIN members m ON m.gameId=s.gameId JOIN game_content_hash h ON h.rootId=s.rootId " +
            "AND h.documentId=s.documentId AND h.sizeBytes=s.size AND h.lastModifiedMillis=s.modified " +
            "WHERE s.unavailable=1 AND length(h.sha256)=64 AND h.sha256 NOT GLOB '*[^0-9a-f]*')"

        // An independently edited new identity must stay visible; no partial state transfer or silent choice loss.
        private val UNEDITED_SOURCE = listOf("library_game_state", "library_collection_member", "game_emulator_choice",
            "user_game_genre", "game_screen_order", "history_session", "game_provider_preference").joinToString("") {
            "AND NOT EXISTS (SELECT 1 FROM $it u WHERE u.gameId=s.gameId) "
        }

        /**
         * The current browse view's shown single-file games with a system, a grant and a scan-observed size and time:
         * the browse reader's own folder rules (`SHOWN_ENTRY`), so a removed or unticked folder is never read.
         */
        private val SHOWN_FILES = "WITH shown AS (SELECT e.gameId AS gameId,e.unavailable AS unavailable," +
            "e.platformId AS platformId, g.rootId AS rootId, " +
            "e.sourceDocumentId AS documentId, r.grantUri AS tree, o.displayName AS name, o.sizeBytes AS size, " +
            "o.lastModifiedMillis AS modified FROM library_browse_entry e " +
            "JOIN scan_generation g ON g.generationId=e.sourceGenerationId " +
            "JOIN library_root r ON r.rootId=g.rootId " +
            "JOIN game_identity i ON i.gameId=e.gameId AND i.kind='local_library' AND i.canonicalGameId IS NULL " +
            "AND i.linkRevision=1 AND i.tombstoned=0 " +
            "JOIN scan_observation o ON o.generationId=e.sourceGenerationId AND o.documentId=e.sourceDocumentId " +
            "WHERE e.browseId=? AND e.platformId IS NOT NULL AND r.grantUri IS NOT NULL AND o.displayName IS NOT NULL " +
            "AND typeof(o.sizeBytes)='integer' AND o.sizeBytes>0 AND typeof(o.lastModifiedMillis)='integer' " +
            "AND lower(o.displayName) NOT LIKE '%.cue' AND lower(o.displayName) NOT LIKE '%.gdi' " +
            "AND lower(o.displayName) NOT LIKE '%.m3u' AND lower(o.displayName) NOT LIKE '%.m3u8' " +
            "AND ${LibraryFolderScopeQueries.SHOWN_ENTRY})"
    }
}
