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
import androidx.room.PrimaryKey
import java.util.UUID
import kotlinx.coroutines.CancellationException

/**
 * A game the person chose to show once (slice 2 of docs/plans/LIBRARY-ALIASES-DESIGN.md; INV-541): [copyGameId] is
 * hidden as a byte-identical copy of [keptGameId]. [split] true means the person showed both again, and the pair is
 * never offered again. No identity is redirected: both games keep their own rows.
 */
@Entity(tableName = "game_alias")
internal data class GameAliasRow(@PrimaryKey val copyGameId: String, val keptGameId: String, val split: Boolean)

/** A choice the two copies differ in; such a pair is listed but never offered "Show once", so nothing is dropped. */
enum class StoredTwiceDifference { EMULATOR, GENRES, SCREEN_ORDER }

/** A collection the copy is in, with the kept game's own member revision there (0 when it never was a member). */
data class StoredTwiceCollection(val collectionId: UUID, val keptMemberRevision: Long, val keptPresent: Boolean)

/**
 * Two shown games proven byte-identical by their current SHA-256. [kept] is the one on the device's own storage when
 * one is, so it plays offline; [keptFolder] and [copyFolder] are the folders as Android names them.
 */
data class StoredTwicePair(val kept: LibraryGamePreview, val copy: LibraryGamePreview, val keptFolder: String,
    val copyFolder: String, val differences: Set<StoredTwiceDifference>, val copyCollections: List<StoredTwiceCollection>)

/** A copy shown once: the hidden copy as its card reads now, and the kept game's ID. */
data class ShownOnce(val copy: LibraryGamePreview, val keptGameId: UUID, val copyFolder: String)

/** Games stored twice: the proven pairs, and the copies the person chose to show once. */
class GameAliases internal constructor(private val store: DurableStore) {
    /** Up to [limit] proven pairs not yet decided, neither hidden, by title. */
    suspend fun pairs(limit: Int = MAX): List<StoredTwicePair> {
        require(limit in 1..MAX_SHOWN)
        return store.assetTransaction { Publication().undecided(this, limit) }
    }

    /**
     * Every undecided pair, [limit] at a time in game ID order after [after] (the pair's two game IDs, lower first;
     * null from the start), so an automatic pass reaches pairs past the first page whatever the earlier ones are
     * (INV-829; Codex release re-audit 3).
     */
    suspend fun pairsAfter(after: Pair<UUID, UUID>?, limit: Int = MAX): List<StoredTwicePair> {
        require(limit in 1..MAX)
        return store.assetTransaction { Publication().undecided(this, limit, after ?: (FIRST to FIRST)) }
    }

    /** The cursor [pairsAfter] continues from: [pair]'s two game IDs, lower first. */
    fun cursorOf(pair: StoredTwicePair): Pair<UUID, UUID> {
        val (a, b) = listOf(pair.kept.gameId, pair.copy.gameId).sortedBy { it.toString() }
        return a to b
    }

    /** The first [limit] copies shown once by title, each still hidden as the person left it. */
    suspend fun shownOnce(limit: Int = MAX): List<ShownOnce> {
        require(limit in 1..MAX_SHOWN)
        return store.assetTransaction { shownOnceRows(this, "ORDER BY s.title, s.gameId LIMIT ?", null, limit) }
    }

    /**
     * Every copy shown once, [limit] at a time in game ID order after [after] (null from the start), so an automatic
     * pass reaches each one, never only those the person's list shows first (INV-829; Codex release re-audit 3).
     */
    suspend fun shownOnceAfter(after: UUID?, limit: Int = MAX): List<ShownOnce> {
        require(limit in 1..MAX)
        return store.assetTransaction {
            shownOnceRows(this, "AND s.gameId>? ORDER BY s.gameId LIMIT ?", after?.toString() ?: "", limit)
        }
    }

    private suspend fun shownOnceRows(db: PooledConnection, order: String, after: String?,
        limit: Int): List<ShownOnce> {
        checkNotNull(LibraryAliasEpoch.current(db)) { "Alias proof clock unavailable" }
        val head = head(db) ?: return emptyList()
        return db.usePrepared("$DECIDED SELECT ${SIDE.joinToString(",") { "s.$it" }},al.keptGameId FROM shown s " +
            "JOIN game_alias al ON al.copyGameId=s.gameId AND al.split=0 WHERE COALESCE(s.hidden,0)=1 $order") {
            var at = 1
            it.bindText(at++, head)
            if (after != null) it.bindText(at++, after)
            it.bindLong(at, limit.toLong())
            buildList {
                while (it.step()) {
                    val copy = side(it, 0)
                    add(ShownOnce(copy.preview, UUID.fromString(it.getText(SIDE.size)), copy.folder))
                }
            }
        }
    }

    /** The copies shown once for [keptGameId]: other places the same game can be played from. */
    suspend fun copiesOf(keptGameId: UUID): List<UUID> = store.assetTransaction {
        checkNotNull(LibraryAliasEpoch.current(this)) { "Alias proof clock unavailable" }
        usePrepared("SELECT copyGameId FROM game_alias WHERE keptGameId=? AND split=0 ORDER BY copyGameId LIMIT $MAX") {
            it.bindText(1, keptGameId.toString())
            buildList { while (it.step()) add(UUID.fromString(it.getText(0))) }
        }
    }

    /**
     * Whether [gameId]'s recorded folder, in the Library the person sees, is on this device's own storage; null when
     * the Library no longer lists it. That is Android's own storage provider, or Goldenage's own folders provider
     * serving this device's storage (its own game folders and `shared-` volumes; Codex release re-audits 7 and 8),
     * never one of its network shares or another app's provider. Read from the folder's record, so it holds after
     * a grant is gone.
     */
    suspend fun onDeviceStorage(gameId: UUID): Boolean? = store.assetTransaction {
        usePrepared("SELECT COALESCE(r.providerAuthority,''),COALESCE(r.treeDocumentId,'') " +
            "FROM library_browse_head h JOIN library_browse_entry e ON e.browseId=h.browseId JOIN scan_generation g " +
            "ON g.generationId=e.sourceGenerationId JOIN library_root r ON r.rootId=g.rootId " +
            "WHERE h.scopeKind='local_library' AND e.gameId=? LIMIT 1") {
            it.bindText(1, gameId.toString())
            if (it.step()) deviceFolder(it.getText(0), it.getText(1)) else null
        }
    }

    /** Confirm the displayed copy proof and publish Hide with its relationship in one transaction. */
    suspend fun confirmShownOnce(pair: StoredTwicePair): ShelfWrite = Publication().publish(pair.copy, pair.kept.gameId,
        split = false, offered = pair)

    /**
     * [pair] the other way round, keeping its copy and showing its kept game once (the copy on this device is
     * preferred to one on a network share, INV-829). Read fresh, with the collections of the game that will be
     * hidden; null when the pair is no longer offered.
     */
    suspend fun reversed(pair: StoredTwicePair): StoredTwicePair? = store.assetTransaction {
        Publication().undecided(this, 1, exact = cursorOf(pair))
            .singleOrNull { it.kept.gameId == pair.kept.gameId && it.copy.gameId == pair.copy.gameId }
            ?.let { current -> StoredTwicePair(current.copy, current.kept, current.copyFolder, current.keptFolder,
                differences(this, current.copy.gameId, current.kept.gameId),
                collections(this, current.copy.gameId, current.kept.gameId)) }
    }

    /**
     * Shows an automatically hidden copy again and forgets the pair's relation, so the pair is offered, and hidden
     * again, should the kept game come back (INV-829: a network copy returns when the copy on this device is gone).
     * The unhide and the forgetting are one transaction, so an interruption never leaves the copy shown with the
     * relation kept as the person's own split (Codex release re-audit 3).
     */
    suspend fun restoreAutomatic(shown: ShownOnce): ShelfWrite =
        Publication().publish(shown.copy, shown.keptGameId, split = true, forget = true)

    /** Withdraw the displayed relationship with Unhide, even when fresh content proof is unavailable. */
    suspend fun restoreShownCopy(shown: ShownOnce): ShelfWrite =
        Publication().publish(shown.copy, shown.keptGameId, split = true)

    private class PublicationRefused(val write: ShelfWrite) : RuntimeException()
    private data class PreparedPublication(val command: GameStateSet, val receipt: GameStateWrite.Durable)

    /** One manual publication reuses the current pair reader and the original state writer. */
    private inner class Publication {
        /**
         * Undecided pairs: the first [limit] by title; or, after the cursor [after], by game IDs; or the one pair
         * [exact] (its game IDs, lower first), wherever it falls in either order (Codex release re-audit 3).
         */
        suspend fun undecided(db: PooledConnection, limit: Int, after: Pair<UUID, UUID>? = null,
            exact: Pair<UUID, UUID>? = null): List<StoredTwicePair> {
            checkNotNull(LibraryAliasEpoch.current(db)) { "Alias proof clock unavailable" }
            val head = head(db) ?: return emptyList()
            val left = SIDE.joinToString(",") { "a.$it" }
            val right = SIDE.joinToString(",") { "b.$it" }
            // By title for the person's list; by game IDs after a cursor for a pass over every pair.
            val order = when {
                exact != null -> "AND a.gameId=? AND b.gameId=? LIMIT ?"
                after != null -> "AND (a.gameId>? OR (a.gameId=? AND b.gameId>?)) ORDER BY a.gameId, b.gameId LIMIT ?"
                else -> "ORDER BY a.title, a.gameId, b.gameId LIMIT ?"
            }
            val rows = db.usePrepared("$SHOWN SELECT $left,$right " +
                "FROM shown a JOIN shown b ON a.sha=b.sha AND a.platformId=b.platformId AND a.gameId<b.gameId " +
                "WHERE COALESCE(a.hidden,0)=0 AND COALESCE(b.hidden,0)=0 $order") {
                var at = 1
                it.bindText(at++, head)
                if (exact != null) {
                    it.bindText(at++, exact.first.toString()); it.bindText(at++, exact.second.toString())
                } else if (after != null) {
                    val first = if (after.first == FIRST) "" else after.first.toString()
                    it.bindText(at++, first); it.bindText(at++, first)
                    it.bindText(at++, if (after.second == FIRST) "" else after.second.toString())
                }
                it.bindLong(at, limit.toLong())
                buildList { while (it.step()) add(side(it, 0) to side(it, SIDE.size)) }
            }
            return rows.map { (a, b) ->
                val (kept, copy) = if (!a.onDevice && b.onDevice) b to a else a to b
                StoredTwicePair(kept.preview, copy.preview, kept.folder, copy.folder,
                    differences(db, kept.preview.gameId, copy.preview.gameId),
                    collections(db, kept.preview.gameId, copy.preview.gameId))
            }
        }

        suspend fun publish(copy: LibraryGamePreview, kept: UUID, split: Boolean,
            offered: StoredTwicePair? = null, forget: Boolean = false): ShelfWrite = try {
            val prepared = store.callerBoundTransaction { meta ->
                val before = checkNotNull(LibraryAliasEpoch.current(this)) { "Alias proof clock unavailable" }
                verifyOffered(this, copy, kept, split, offered)
                val command = GameStateSet(UUID.fromString(meta.generation), meta.epoch, UUID.randomUUID(),
                    copy.gameId, GameStateField.Hidden, copy.identityLinkRevision, copy.hiddenRevision, !split)
                val receipt = LibraryGameStateTransactions.set(this, meta, command, command.digest(),
                    UndoJournal.now(this))
                if (receipt !is GameStateWrite.Durable) throw PublicationRefused(when (receipt) {
                    is GameStateWrite.Conflict, GameStateWrite.IdentityChanged, GameStateWrite.WrongGeneration ->
                        ShelfWrite.ChangedElsewhere
                    else -> ShelfWrite.NotSaved
                })
                writeRelation(this, copy.gameId, kept, split, forget)
                check(usePrepared("SELECT changes()") { it.step() && it.getLong(0) == 1L })
                check((LibraryAliasEpoch.current(this) ?: error("Alias proof clock unavailable")) > before)
                PreparedPublication(command, receipt)
            }
            val acknowledged = store.assetTransaction {
                val command = prepared.command
                LibraryGameStateTransactions.receiptMatches(this, command.operationId, command.gameId,
                    GameStateField.Hidden, command.identityLinkRevision, command.expectedFieldRevision,
                    command.digest(), prepared.receipt) &&
                    if (forget) !hasRelation(this, copy.gameId) else relation(this, copy.gameId, kept, split)
            }
            if (acknowledged) ShelfWrite.Saved else ShelfWrite.NotSaved
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (refused: PublicationRefused) {
            refused.write
        } catch (_: Exception) {
            // A failed transaction has rolled back before a refusal is shown. Never retry an uncertain COMMIT.
            ShelfWrite.NotSaved
        }

        private fun sameProof(current: StoredTwicePair, offered: StoredTwicePair): Boolean =
            current.differences.isEmpty() && offered.differences.isEmpty() &&
                current.kept.identityLinkRevision == offered.kept.identityLinkRevision &&
                current.copy.identityLinkRevision == offered.copy.identityLinkRevision &&
                current.copy.hiddenRevision == offered.copy.hiddenRevision &&
                current.keptFolder == offered.keptFolder && current.copyFolder == offered.copyFolder &&
                // The favorite and collections carried over were read from the displayed copy: one changed since
                // (favorited, or added to or removed from a collection elsewhere) stops the hide, so nothing the
                // person did is left only on the hidden copy (Codex release re-audit 5).
                current.copy.favoriteRevision == offered.copy.favoriteRevision &&
                current.copyCollections.map { it.collectionId }.toSet() ==
                offered.copyCollections.map { it.collectionId }.toSet() &&
                // Nothing of the copy's is left only on it: the game that stays is a favorite when the copy is, and in
                // every collection the copy is in, as they are now. Show once's own transfers have made it so; an
                // edit of the kept game elsewhere since (unfavorited, or taken out of a collection) stops the hide
                // (Codex release re-audit 6).
                (current.copy.favorite != true || current.kept.favorite == true) &&
                current.copyCollections.all { it.keptPresent }

        private suspend fun hasRelation(db: PooledConnection, copy: UUID): Boolean =
            db.usePrepared("SELECT 1 FROM game_alias WHERE copyGameId=?") {
                it.bindText(1, copy.toString()); it.step()
            }

        private suspend fun relation(db: PooledConnection, copy: UUID, kept: UUID, split: Boolean): Boolean =
            db.usePrepared("SELECT 1 FROM game_alias WHERE copyGameId=? AND keptGameId=? AND split=?") {
                it.bindText(1, copy.toString()); it.bindText(2, kept.toString())
                it.bindLong(SPLIT_PARAMETER, if (split) 1 else 0)
                it.step()
            }

        private suspend fun writeRelation(db: PooledConnection, copy: UUID, kept: UUID, split: Boolean,
            forget: Boolean) {
            val sql = when {
                forget -> "DELETE FROM game_alias WHERE copyGameId=? AND keptGameId=? AND split=0"
                split -> "UPDATE game_alias SET split=1 WHERE copyGameId=? AND keptGameId=? AND split=0"
                else -> "INSERT INTO game_alias(copyGameId,keptGameId,split) VALUES (?,?,0)"
            }
            db.usePrepared(sql) { it.bindText(1, copy.toString()); it.bindText(2, kept.toString()); it.step() }
        }

        private suspend fun verifyOffered(db: PooledConnection, copy: LibraryGamePreview, kept: UUID,
            split: Boolean, offered: StoredTwicePair?) {
            val valid = if (split) relation(db, copy.gameId, kept, false) else {
                // As offered, or the other way round when the copy on this device stays ([reversed], INV-829).
                val ids = listOf(copy.gameId, kept).sortedBy { it.toString() }
                val current = undecided(db, 1, exact = ids[0] to ids[1]).firstNotNullOfOrNull {
                    when {
                        it.copy.gameId == copy.gameId && it.kept.gameId == kept -> it
                        // The other way round: the collections are those of the game this hide hides, read for
                        // that very direction (Codex release re-audit 7).
                        it.kept.gameId == copy.gameId && it.copy.gameId == kept ->
                            StoredTwicePair(it.copy, it.kept, it.copyFolder, it.keptFolder, it.differences,
                                collections(db, it.copy.gameId, it.kept.gameId))
                        else -> null
                    }
                }
                if (current == null || offered == null) false
                else sameProof(current, offered) && !hasRelation(db, copy.gameId)
            }
            if (!valid) throw PublicationRefused(ShelfWrite.ChangedElsewhere)
        }
    }

    /** Records that [copy] is shown once as a copy of [kept]; done after the hide is durable. */
    suspend fun record(kept: UUID, copy: UUID): Unit = store.assetTransaction {
        require(kept != copy)
        val before = checkNotNull(LibraryAliasEpoch.current(this)) { "Alias proof clock unavailable" }
        usePrepared("INSERT OR REPLACE INTO game_alias(copyGameId,keptGameId,split) VALUES (?,?,0)") {
            it.bindText(1, copy.toString()); it.bindText(2, kept.toString()); it.step()
        }
        check((LibraryAliasEpoch.current(this) ?: error("Alias proof clock unavailable")) > before)
    }

    /** Marks [copy] as shown again by the person; it is never offered as a copy again. */
    suspend fun split(copy: UUID): Unit = store.assetTransaction {
        val before = checkNotNull(LibraryAliasEpoch.current(this)) { "Alias proof clock unavailable" }
        usePrepared("UPDATE game_alias SET split=1 WHERE copyGameId=?") { it.bindText(1, copy.toString()); it.step() }
        val changed = usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) }
        val after = checkNotNull(LibraryAliasEpoch.current(this)) { "Alias proof clock unavailable" }
        check(if (changed == 0L) after == before else changed == 1L && after > before)
    }

    private class Side(val preview: LibraryGamePreview, val onDevice: Boolean, val folder: String)

    private fun side(row: androidx.sqlite.SQLiteStatement, at: Int): Side {
        fun bool(index: Int): Boolean? = if (row.isNull(at + index)) null else row.getLong(at + index) == 1L
        val preview = LibraryGamePreview(UUID.fromString(row.getText(at)),
            if (row.isNull(at + 1)) null else row.getText(at + 1), if (row.isNull(at + 2)) null else row.getText(at + 2),
            if (row.getText(at + 3) == "source-label") LibraryTitleSource.SOURCE_LABEL else LibraryTitleSource.UNKNOWN,
            row.getLong(at + 4) == 1L, bool(5), bool(6), row.getLong(at + 7), row.getLong(at + 8), row.getLong(at + 9),
            true)
        // On this device by the same rule as the automatic pass, Goldenage's own direct device folders included, so
        // the screen's Show once keeps the device copy too (Codex release re-audit 8).
        return Side(preview, deviceFolder(row.getText(at + 10), row.getText(at + 11)), row.getText(at + 11))
    }

    private suspend fun differences(db: PooledConnection, kept: UUID, copy: UUID): Set<StoredTwiceDifference> {
        val found = mutableSetOf<StoredTwiceDifference>()
        fun bind(statement: androidx.sqlite.SQLiteStatement) {
            statement.bindText(1, kept.toString()); statement.bindText(2, copy.toString())
        }
        // A choice only one of them has is carried, never a difference; two different ones are.
        if (db.usePrepared("SELECT 1 FROM game_emulator_choice k JOIN game_emulator_choice c ON k.gameId=? AND " +
                "c.gameId=? WHERE k.routeId IS NOT c.routeId OR k.askEveryTime IS NOT c.askEveryTime") { bind(it); it.step() })
            found += StoredTwiceDifference.EMULATOR
        if (db.usePrepared("SELECT 1 FROM user_game_genre k JOIN user_game_genre c ON k.gameId=? AND c.gameId=? " +
                "WHERE k.present IS NOT c.present OR EXISTS (SELECT genreId FROM user_game_genre_member WHERE " +
                "gameId=k.gameId EXCEPT SELECT genreId FROM user_game_genre_member WHERE gameId=c.gameId) OR EXISTS " +
                "(SELECT genreId FROM user_game_genre_member WHERE gameId=c.gameId EXCEPT SELECT genreId FROM " +
                "user_game_genre_member WHERE gameId=k.gameId)") { bind(it); it.step() })
            found += StoredTwiceDifference.GENRES
        // The screen order each game plays with, a game with none saved being unswapped: an order set on one only is a
        // difference too, so Show once never drops it from the game that stays (Codex release re-audit 8).
        if (db.usePrepared("SELECT 1 FROM (SELECT ? AS kept, ? AS copy) p " +
                "LEFT JOIN game_screen_order k ON k.gameId=p.kept LEFT JOIN game_screen_order c ON c.gameId=p.copy " +
                "WHERE COALESCE(k.swapped,0) IS NOT COALESCE(c.swapped,0)") { bind(it); it.step() })
            found += StoredTwiceDifference.SCREEN_ORDER
        return found
    }

    private suspend fun collections(db: PooledConnection, kept: UUID, copy: UUID): List<StoredTwiceCollection> =
        db.usePrepared("SELECT m.collectionId, COALESCE(k.revision,0), COALESCE(k.present,0) " +
            "FROM library_collection_member m JOIN library_collection c ON c.collectionId=m.collectionId AND c.active=1 " +
            "LEFT JOIN library_collection_member k ON k.collectionId=m.collectionId AND k.gameId=? " +
            // Every collection the copy is in: up to the most a library can have (Codex release re-audit 4).
            "WHERE m.gameId=? AND m.present=1 ORDER BY m.collectionId LIMIT " +
            "${LibraryCollectionTransactions.MAX_COLLECTIONS}") {
            it.bindText(1, kept.toString()); it.bindText(2, copy.toString())
            buildList {
                while (it.step()) add(StoredTwiceCollection(UUID.fromString(it.getText(0)), it.getLong(1), it.getLong(2) == 1L))
            }
        }

    private suspend fun head(db: PooledConnection): String? =
        db.usePrepared("SELECT browseId FROM library_browse_head WHERE scopeKind='local_library'") {
            if (it.step()) it.getText(0) else null
        }

    companion object {
        const val MAX = 48
        /** The most copies shown once the person's list reads, 48 more each time they ask. */
        const val MAX_SHOWN = MAX * 100
        /** Before every game ID: [pairsAfter]'s start. */
        private val FIRST = UUID(0, 0)
        private const val SPLIT_PARAMETER = 3
        private const val DEVICE_STORAGE = "com.android.externalstorage.documents"

        /** Whether a folder's recorded provider and tree are this device's own storage (see [onDeviceStorage]). */
        fun deviceFolder(authority: String, tree: String): Boolean = authority == DEVICE_STORAGE ||
            (OwnedGameStorage.isOwnAuthority(authority) && tree.isNotEmpty() && !NetworkShares.isShare(tree))

        fun open(context: Context): GameAliases = GameAliases(DurableStore.open(context.applicationContext, "goldenage-retro.db"))
        internal fun forTesting(store: DurableStore) = GameAliases(store)

        /** One side's columns, in [side]'s order. */
        private val SIDE = listOf("gameId", "platformId", "title", "origin", "unavailable", "favorite", "hidden", "favRev",
            "hidRev", "link", "authority", "folder")

        /**
         * Shown local games whose file has a current hash: the browse reader's folder rules, a direct local identity,
         * and a copy already decided (shown once or split) left out.
         */
        private val SHOWN = shown(proof = true)

        /**
         * The same games without the content proof: a copy the person (or the preference for this device) already
         * decided to show once stays findable when its file's size or time changed since its hash, so Show both and
         * the automatic return are never cut off by a stale proof (Codex release re-audit 4). Deciding a new pair
         * still needs [SHOWN]'s current proof.
         */
        private val DECIDED = shown(proof = false)

        private fun shown(proof: Boolean) = "WITH shown AS (SELECT e.gameId AS gameId, e.platformId AS platformId, " +
            "e.displayTitle AS title, e.titleOrigin AS origin, e.unavailable AS unavailable, s.favorite AS favorite, " +
            "s.hidden AS hidden, COALESCE(s.favoriteRevision,0) AS favRev, COALESCE(s.hiddenRevision,0) AS hidRev, " +
            "i.linkRevision AS link, COALESCE(r.providerAuthority,'') AS authority, " +
            "COALESCE(r.treeDocumentId,'') AS folder, ${if (proof) "h.sha256" else "NULL"} AS sha " +
            "FROM library_browse_entry e " +
            "JOIN scan_generation g ON g.generationId=e.sourceGenerationId " +
            "JOIN library_root r ON r.rootId=g.rootId " +
            (if (proof) "JOIN scan_observation o ON o.generationId=e.sourceGenerationId AND " +
                "o.documentId=e.sourceDocumentId " +
                "JOIN game_content_hash h ON h.rootId=g.rootId AND h.documentId=e.sourceDocumentId AND " +
                "h.sizeBytes=o.sizeBytes AND h.lastModifiedMillis=o.lastModifiedMillis " else "") +
            "JOIN game_identity i ON i.gameId=e.gameId AND i.kind='local_library' AND i.canonicalGameId IS NULL " +
            "AND i.tombstoned=0 LEFT JOIN library_game_state s ON s.gameId=e.gameId " +
            "WHERE e.browseId=? AND e.platformId IS NOT NULL AND ${LibraryFolderScopeQueries.SHOWN_ENTRY} " +
            "AND NOT EXISTS (SELECT 1 FROM game_alias al WHERE al.copyGameId=e.gameId AND al.split=1))"
    }
}
