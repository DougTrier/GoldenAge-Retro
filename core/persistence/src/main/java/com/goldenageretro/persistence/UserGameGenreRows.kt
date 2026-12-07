/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PooledConnection
import androidx.room.PrimaryKey
import androidx.sqlite.SQLiteStatement

/**
 * One game's own genre choice (`metadata.genre.user`, baseline 124), apart from any source. [present] false is a reset:
 * the game inherits again, with no members, and [genreRevision] stays as the tombstone later requests are checked
 * against. Present with no members is an explicit choice of no genre. Bound to the identity link it was made for.
 */
@Entity(tableName = "user_game_genre", foreignKeys = [ForeignKey(entity = GameIdentityRow::class,
    parentColumns = ["gameId"], childColumns = ["gameId"], onDelete = ForeignKey.RESTRICT)])
internal data class UserGameGenreRow(@PrimaryKey val gameId: String, val present: Boolean, val catalogVersion: Int,
    val identityLinkRevision: Long, val genreRevision: Long, val committedAtMillis: Long)

/** One canonical genre ([GenreWords.IDS]) of a present choice; it goes with its game's choice. */
@Entity(tableName = "user_game_genre_member", primaryKeys = ["gameId", "genreId"],
    foreignKeys = [ForeignKey(entity = UserGameGenreRow::class, parentColumns = ["gameId"], childColumns = ["gameId"],
        onDelete = ForeignKey.CASCADE)])
internal data class UserGameGenreMemberRow(val gameId: String, val genreId: String)

/**
 * The exact command a committed choice answered, beside its shared [OperationReceipt]: retained, rotated and removed
 * only with that receipt, so the one shared receipt policy governs it.
 */
@Entity(tableName = "user_game_genre_receipt", foreignKeys = [ForeignKey(entity = OperationReceipt::class,
    parentColumns = ["operationId"], childColumns = ["operationId"], onDelete = ForeignKey.CASCADE)])
internal data class UserGameGenreReceiptRow(@PrimaryKey val operationId: String, val gameId: String,
    val digest: String, val identityLinkRevision: Long, val expectedGenreRevision: Long, val catalogVersion: Int,
    val present: Boolean, val resultGenreRevision: Long, val committedAtMillis: Long, val encodedBytes: Long)

/**
 * A [UserGameGenreRow] as read inside a transaction, without narrowing: [typed] is true only when presence is the
 * integer 0 or 1 and catalog, link, revision and time are integers, the last three positive. SQLite's INTEGER
 * affinity does not ensure this, so nothing is converted until it holds.
 */
internal data class StoredUserGenres(val present: Boolean, val catalogVersion: Long, val link: Long,
    val revision: Long, val committedAtMillis: Long, val typed: Boolean)

/** Binds [values] to this statement's parameters in order: text, whole numbers and truth values only. */
internal fun SQLiteStatement.bindUserGenreValues(vararg values: Any) = values.forEachIndexed { index, value ->
    when (value) {
        is String -> bindText(index + 1, value)
        is Long -> bindLong(index + 1, value)
        is Int -> bindLong(index + 1, value.toLong())
        is Boolean -> bindLong(index + 1, if (value) 1 else 0)
        else -> throw IllegalArgumentException("Unsupported parameter type")
    }
}

/** Reads of one game's stored choice, its members and its identity, inside the caller's transaction. */
internal object UserGameGenreStored {
    /** Column positions of [current]'s query, after present, catalogVersion and identityLinkRevision. */
    private const val REVISION_COLUMN = 3
    private const val TIME_COLUMN = 4
    private const val TYPED_COLUMN = 5

    /** The stored row of [gameId] with its actual types checked in SQL, before any value is interpreted. */
    suspend fun current(db: PooledConnection, gameId: String): StoredUserGenres? = db.usePrepared(
        "SELECT present,catalogVersion,identityLinkRevision,genreRevision,committedAtMillis," +
            "typeof(present)='integer' AND present IN (0,1) AND typeof(catalogVersion)='integer' " +
            "AND typeof(identityLinkRevision)='integer' AND identityLinkRevision>0 " +
            "AND typeof(genreRevision)='integer' AND genreRevision>0 " +
            "AND typeof(committedAtMillis)='integer' AND committedAtMillis>0 FROM user_game_genre WHERE gameId=?",
    ) { sql ->
        sql.bindText(1, gameId)
        if (!sql.step()) null
        else StoredUserGenres(sql.getLong(0) == 1L, sql.getLong(1), sql.getLong(2), sql.getLong(REVISION_COLUMN),
            sql.getLong(TIME_COLUMN), sql.getLong(TYPED_COLUMN) == 1L)
    }

    /**
     * The sorted members of [gameId], reading at most one past the catalog. An ID not stored as TEXT is never decoded
     * (C2: a BLOB's bytes could spell a known genre); it is given as [NOT_TEXT], which no catalog ID can equal, so
     * [wellFormed] refuses the whole choice.
     */
    suspend fun members(db: PooledConnection, gameId: String): List<String> = db.usePrepared(
        "SELECT genreId,typeof(genreId)='text' FROM user_game_genre_member WHERE gameId=? ORDER BY genreId LIMIT ?",
    ) { sql ->
        sql.bindUserGenreValues(gameId, UserGameGenreCommands.MAX_GENRES + 1L)
        buildList { while (sql.step()) add(if (sql.getLong(1) == 1L) sql.getText(0) else NOT_TEXT) }
    }

    /** Batch read of stored user-genre headers for up to [EffectiveGenreSearch.MAX_GAMES] IDs in one SQL query. */
    suspend fun currentBatch(db: PooledConnection, gameIds: List<String>): Map<String, StoredUserGenres> {
        if (gameIds.isEmpty()) return emptyMap()
        require(gameIds.size <= EffectiveGenreSearch.MAX_GAMES)
        val marks = gameIds.joinToString(",") { "?" }
        return db.usePrepared(
            "SELECT gameId,present,catalogVersion,identityLinkRevision,genreRevision,committedAtMillis," +
                "typeof(present)='integer' AND present IN (0,1) AND typeof(catalogVersion)='integer' " +
                "AND typeof(identityLinkRevision)='integer' AND identityLinkRevision>0 " +
                "AND typeof(genreRevision)='integer' AND genreRevision>0 " +
                "AND typeof(committedAtMillis)='integer' AND committedAtMillis>0 " +
                "FROM user_game_genre WHERE gameId IN ($marks)",
        ) { sql ->
            gameIds.forEachIndexed { idx, id -> sql.bindText(idx + 1, id) }
            buildMap {
                while (sql.step()) {
                    put(
                        sql.getText(0),
                        StoredUserGenres(
                            sql.getLong(1) == 1L,
                            sql.getLong(2),
                            sql.getLong(3),
                            sql.getLong(4),
                            sql.getLong(5),
                            sql.getLong(6) == 1L,
                        ),
                    )
                }
            }
        }
    }

    /** Batch read of sorted user-genre members for [gameIds], enforcing the exact per-game cap and TEXT guard. */
    suspend fun membersBatch(db: PooledConnection, gameIds: List<String>): Map<String, List<String>> {
        if (gameIds.isEmpty()) return emptyMap()
        require(gameIds.size <= EffectiveGenreSearch.MAX_GAMES)
        val marks = gameIds.joinToString(",") { "?" }
        val limitPerGame = UserGameGenreCommands.MAX_GENRES + 1
        val maxRows = gameIds.size.toLong() * limitPerGame + 1L
        return db.usePrepared(
            "SELECT gameId,genreId,typeof(genreId)='text' FROM user_game_genre_member " +
                "WHERE gameId IN ($marks) ORDER BY gameId,genreId LIMIT ?",
        ) { sql ->
            gameIds.forEachIndexed { idx, id -> sql.bindText(idx + 1, id) }
            sql.bindLong(gameIds.size + 1, maxRows)
            val result = HashMap<String, MutableList<String>>(gameIds.size)
            while (sql.step()) {
                val id = sql.getText(0)
                val list = result.getOrPut(id) { mutableListOf() }
                if (list.size < limitPerGame) {
                    list.add(if (sql.getLong(2) == 1L) sql.getText(1) else NOT_TEXT)
                }
            }
            result
        }
    }

    /** Stands for a member ID not stored as TEXT: it has a space, which no canonical genre ID has. */
    private const val NOT_TEXT = " not text"

    /** [gameId]'s link revision while it is a live, canonical local/provider identity (no alias, no tombstone). */
    suspend fun canonicalLink(db: PooledConnection, gameId: String): Long? {
        if (!GameProviderCommands.canonicalUuid(gameId)) return null
        val uuid = try {
            java.util.UUID.fromString(gameId)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return UnifiedLibraryGameAdmission.canonicalLink(db, uuid)
    }

    /** One game's stored choice, its identity checked and its contents validated, never guessed. */
    suspend fun read(db: PooledConnection, gameId: String): UserGenreRead {
        val stored = current(db, gameId) ?: return UserGenreRead.Absent
        val members = members(db, gameId)
        return when {
            !wellFormed(stored, members) -> UserGenreRead.Unreadable
            canonicalLink(db, gameId) != stored.link -> UserGenreRead.IdentityChanged
            else -> UserGenreRead.Choice(if (stored.present) members else null, GenreWords.VERSION, stored.link,
                stored.revision, stored.committedAtMillis)
        }
    }

    /**
     * True when [stored] and its [members] are a choice this version wrote: typed, at the catalog version compared
     * before any narrowing, with known genres only, and no members after a reset.
     */
    fun wellFormed(stored: StoredUserGenres, members: List<String>): Boolean =
        stored.typed && stored.catalogVersion == GenreWords.VERSION.toLong() &&
            members.size <= UserGameGenreCommands.MAX_GENRES && members.all { it in GenreWords.IDS } &&
            (stored.present || members.isEmpty())
}
