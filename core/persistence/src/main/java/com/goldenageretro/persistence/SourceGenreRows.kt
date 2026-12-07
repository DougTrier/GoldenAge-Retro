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
import androidx.room.Index
import androidx.room.PooledConnection
import androidx.room.PrimaryKey
import androidx.room.execSQL
import java.util.UUID

/** Independent marker: provider revocation need not advance the shared metadata revision (434). */
@Entity(tableName = "source_genre_meta")
internal data class SourceGenreMetaRow(@PrimaryKey val id: Int, val revision: Long)

/** Desired preference and retained authorization history, including after ordinary provider removal. */
@Entity(tableName = "source_genre_authority")
internal data class SourceGenreAuthorityRow(@PrimaryKey val providerId: String, val sourceId: String,
    val enabled: Boolean, val epoch: Long, val changedRevision: Long, val everConfigured: Boolean)

/** Complete source observation at one canonical link; explicit empty has a row and no members. */
@Entity(tableName = "source_game_genre", primaryKeys = ["providerId", "gameId"],
    indices = [Index(value = ["gameId"])], foreignKeys = [
        ForeignKey(entity = SourceGenreAuthorityRow::class, parentColumns = ["providerId"],
            childColumns = ["providerId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"],
            childColumns = ["gameId"], onDelete = ForeignKey.RESTRICT),
    ])
internal data class SourceGameGenreRow(val providerId: String, val gameId: String, val sourceEpoch: Long,
    val genreRevision: Long, val identityLinkRevision: Long, val catalogVersion: Int,
    val mappingVersion: Int, val observedAtMillis: Long)

/** Retain numeric provenance and its canonical mapping; repeated canonical genres still form one set. */
@Entity(tableName = "source_game_genre_member", primaryKeys = ["providerId", "gameId", "sourceGenreId"],
    foreignKeys = [ForeignKey(entity = SourceGameGenreRow::class, parentColumns = ["providerId", "gameId"],
        childColumns = ["providerId", "gameId"], onDelete = ForeignKey.CASCADE)])
internal data class SourceGameGenreMemberRow(val providerId: String, val gameId: String,
    val sourceGenreId: Int, val genreId: String)

/** Domain corruption only; storage/recovery/cancellation failures are never converted to absent metadata. */
internal class SourceGenreCorrupt : IllegalStateException("Source genre state is unreadable")

/** Bounded raw reads and revocation in the actual caller's existing transaction. No vault or network work. */
internal object SourceGenreRows {
    private val provider get() = SourceGameGenres.PROVIDER.toString()
    private const val SOURCE = ScreenScraperGenreAdmission.SOURCE_ID
    const val MAX_AUTHORITIES = 128L

    fun valid(condition: Boolean) { if (!condition) throw SourceGenreCorrupt() }

    /** The ordinary writer lane's marker: an empty namespace is initialized lazily here, exactly as before (434). */
    suspend fun marker(db: PooledConnection): Long {
        existingMarker(db)?.let { return it }
        requireEmptyNamespace(db)
        db.execSQL("INSERT INTO source_genre_meta VALUES(1,0)")
        return 0
    }

    /**
     * Read-only marker for fixed readers (436): the same validation as [marker], and a genuinely empty namespace is
     * the reviewed zero marker. It never initializes; partial, extra or malformed namespace data is corrupt.
     */
    suspend fun observedMarker(db: PooledConnection): Long {
        existingMarker(db)?.let { return it }
        requireEmptyNamespace(db)
        return 0
    }

    /** The single validated marker row, or null when there is none; a second or malformed row is corrupt. */
    private suspend fun existingMarker(db: PooledConnection): Long? =
        db.usePrepared("SELECT id,revision,typeof(revision) FROM source_genre_meta LIMIT 2") {
            if (!it.step()) null else {
                valid(it.getLong(0) == 1L && it.getText(2) == "integer")
                val revision = it.getLong(1)
                valid(revision >= 0 && !it.step())
                revision
            }
        }

    /** Without a marker, every source table must be empty; otherwise the namespace is partial and corrupt. */
    private suspend fun requireEmptyNamespace(db: PooledConnection) {
        db.usePrepared("SELECT (SELECT COUNT(*) FROM source_genre_meta)+" +
            "(SELECT COUNT(*) FROM source_genre_authority)+(SELECT COUNT(*) FROM source_game_genre)+" +
            "(SELECT COUNT(*) FROM source_game_genre_member)") { valid(it.step() && it.getLong(0) == 0L) }
    }

    suspend fun authority(db: PooledConnection, marker: Long): SourceGenreAuthorityRow? = db.usePrepared(
        "SELECT substr(sourceId,1,33),enabled,epoch,changedRevision,everConfigured," +
            "typeof(sourceId)='text' AND length(sourceId)<=32 AND typeof(enabled)='integer' AND enabled IN(0,1) " +
            "AND typeof(epoch)='integer' AND typeof(changedRevision)='integer' " +
            "AND typeof(everConfigured)='integer' AND everConfigured IN(0,1) " +
            "FROM source_genre_authority WHERE providerId=?",
    ) {
        it.bindText(1, provider)
        if (!it.step()) null else {
            valid(it.getLong(5) == 1L && it.getText(0) == SOURCE && it.getLong(2) > 0 &&
                it.getLong(3) in 1..marker)
            SourceGenreAuthorityRow(provider, SOURCE, it.getLong(1) == 1L, it.getLong(2), it.getLong(3),
                it.getLong(4) == 1L)
        }
    }

    suspend fun state(db: PooledConnection, meta: StoreMeta): SourceGenreState = stateAt(db, meta, marker(db), readOnly = false)

    /** [state] for fixed readers (436): the same checks over [observedMarker]; it never writes. */
    suspend fun observedState(db: PooledConnection, meta: StoreMeta): SourceGenreState =
        stateAt(db, meta, observedMarker(db), readOnly = true)

    private suspend fun stateAt(db: PooledConnection, meta: StoreMeta, marker: Long, readOnly: Boolean): SourceGenreState {
        val source = authority(db, marker)
        val connection = if (readOnly) {
            ProviderTransactions.observedRead(db, meta, SourceGameGenres.PROVIDER).record
        } else {
            ProviderTransactions.read(db, meta, SourceGameGenres.PROVIDER).record
        }
        val ever = source?.everConfigured == true || connection != null
        val available = if (connection == null) !ever else compatible(connection)
        return SourceGenreState(UUID.fromString(meta.generation), meta.epoch, source?.epoch ?: 0, marker,
            connection?.revision ?: 0, source?.enabled ?: false, ever, available)
    }

    private fun compatible(row: ProviderRecord): Boolean {
        val expected = checkNotNull(ProviderConnection.create(SourceGameGenres.PROVIDER, "ScreenScraper", true,
            "https://api.screenscraper.fr", ProviderNetworkScope.PublicInternet, ProviderAuthentication.Basic))
        val before = expected.credentialScope()
        val actual = row.configuration.credentialScope()
        return row.reference != null && row.configuration.enabled && before != null && actual != null &&
            before.contentEquals(actual)
    }

    suspend fun current(db: PooledConnection, game: UUID, marker: Long): SourceGameGenreRow? = db.usePrepared(
        "SELECT sourceEpoch,genreRevision,identityLinkRevision,catalogVersion,mappingVersion,observedAtMillis," +
            "typeof(sourceEpoch)='integer' AND typeof(genreRevision)='integer' " +
            "AND typeof(identityLinkRevision)='integer' AND typeof(catalogVersion)='integer' " +
            "AND typeof(mappingVersion)='integer' AND typeof(observedAtMillis)='integer' " +
            "FROM source_game_genre WHERE providerId=? AND gameId=?",
    ) {
        it.bindText(1, provider); it.bindText(2, game.toString())
        if (!it.step()) null else {
            valid(it.getLong(6) == 1L && it.getLong(0) > 0 && it.getLong(1) in 1..marker &&
                it.getLong(2) > 0 && it.getLong(3) == GenreWords.VERSION.toLong() &&
                it.getLong(4) == ScreenScraperGenreMap.VERSION.toLong() && it.getLong(5) >= 0)
            SourceGameGenreRow(provider, game.toString(), it.getLong(0), it.getLong(1), it.getLong(2),
                GenreWords.VERSION, ScreenScraperGenreMap.VERSION, it.getLong(5))
        }
    }

    suspend fun observation(db: PooledConnection, row: SourceGameGenreRow): GenreProvenance.SourceGenres {
        val pairs = db.usePrepared("SELECT sourceGenreId,substr(genreId,1,65)," +
            "typeof(sourceGenreId)='integer' AND typeof(genreId)='text' AND length(genreId)<=64 " +
            "FROM source_game_genre_member WHERE providerId=? AND gameId=? ORDER BY sourceGenreId LIMIT 65") {
            it.bindText(1, provider); it.bindText(2, row.gameId)
            buildList {
                while (it.step()) {
                    valid(it.getLong(2) == 1L && it.getLong(0) in 1..Int.MAX_VALUE.toLong())
                    add(it.getLong(0).toInt() to it.getText(1))
                }
            }
        }
        valid(pairs.size <= ScreenScraperGenreMap.MAX_ENTRIES)
        val mapped = ScreenScraperGenreMap.map(pairs.map { it.first }) as? ScreenScraperGenreMap.Observation.Complete
            ?: throw SourceGenreCorrupt()
        valid(mapped.unmappedSourceIds.isEmpty() && pairs.all { (id, genre) ->
            val one = ScreenScraperGenreMap.map(listOf(id)) as? ScreenScraperGenreMap.Observation.Complete
            one != null && one.unmappedSourceIds.isEmpty() && one.canonicalIds == setOf(genre)
        })
        return GenreProvenance.SourceGenres(SOURCE, row.sourceEpoch, row.gameId, row.catalogVersion,
            mapped.canonicalIds, row.genreRevision, row.observedAtMillis)
    }

    /** Batch read of stored source-genre headers for up to [EffectiveGenreSearch.MAX_GAMES] IDs in one SQL query. */
    suspend fun currentBatch(
        db: PooledConnection,
        gameIds: List<String>,
        marker: Long,
    ): Map<String, SourceGameGenreRow> {
        if (gameIds.isEmpty()) return emptyMap()
        require(gameIds.size <= EffectiveGenreSearch.MAX_GAMES)
        val marks = gameIds.joinToString(",") { "?" }
        return db.usePrepared(
            "SELECT gameId,sourceEpoch,genreRevision,identityLinkRevision,catalogVersion,mappingVersion," +
                "observedAtMillis,typeof(sourceEpoch)='integer' AND typeof(genreRevision)='integer' " +
                "AND typeof(identityLinkRevision)='integer' AND typeof(catalogVersion)='integer' " +
                "AND typeof(mappingVersion)='integer' AND typeof(observedAtMillis)='integer' " +
                "FROM source_game_genre WHERE providerId=? AND gameId IN ($marks)",
        ) { sql ->
            sql.bindText(1, provider)
            gameIds.forEachIndexed { idx, id -> sql.bindText(idx + 2, id) }
            buildMap {
                while (sql.step()) {
                    val gid = sql.getText(0)
                    valid(
                        sql.getLong(7) == 1L && sql.getLong(1) > 0 && sql.getLong(2) in 1..marker &&
                            sql.getLong(3) > 0 && sql.getLong(4) == GenreWords.VERSION.toLong() &&
                            sql.getLong(5) == ScreenScraperGenreMap.VERSION.toLong() && sql.getLong(6) >= 0,
                    )
                    put(
                        gid,
                        SourceGameGenreRow(
                            provider, gid, sql.getLong(1), sql.getLong(2), sql.getLong(3),
                            GenreWords.VERSION, ScreenScraperGenreMap.VERSION, sql.getLong(6),
                        ),
                    )
                }
            }
        }
    }

    /** Batch read and exact validation of source-genre observations for [rows] in one SQL query. */
    suspend fun observationsBatch(
        db: PooledConnection,
        rows: Collection<SourceGameGenreRow>,
    ): Map<String, GenreProvenance.SourceGenres> {
        if (rows.isEmpty()) return emptyMap()
        val byId = rows.associateBy { it.gameId }
        val ids = byId.keys.toList()
        require(ids.size <= EffectiveGenreSearch.MAX_GAMES)
        val marks = ids.joinToString(",") { "?" }
        val maxRows = ids.size.toLong() * (ScreenScraperGenreMap.MAX_ENTRIES + 1L) + 1L
        val pairsById = HashMap<String, MutableList<Pair<Int, String>>>(ids.size)
        db.usePrepared(
            "SELECT gameId,sourceGenreId,substr(genreId,1,65)," +
                "typeof(sourceGenreId)='integer' AND typeof(genreId)='text' AND length(genreId)<=64 " +
                "FROM source_game_genre_member WHERE providerId=? AND gameId IN ($marks) " +
                "ORDER BY gameId,sourceGenreId LIMIT ?",
        ) { sql ->
            sql.bindText(1, provider)
            ids.forEachIndexed { idx, id -> sql.bindText(idx + 2, id) }
            sql.bindLong(ids.size + 2, maxRows)
            while (sql.step()) {
                val gid = sql.getText(0)
                valid(sql.getLong(3) == 1L && sql.getLong(1) in 1..Int.MAX_VALUE.toLong())
                val list = pairsById.getOrPut(gid) { mutableListOf() }
                valid(list.size < ScreenScraperGenreMap.MAX_ENTRIES)
                list.add(sql.getLong(1).toInt() to sql.getText(2))
            }
        }
        return buildMap(rows.size) {
            for ((gid, row) in byId) {
                val pairs = pairsById[gid].orEmpty()
                valid(pairs.size <= ScreenScraperGenreMap.MAX_ENTRIES)
                val mapped = ScreenScraperGenreMap.map(pairs.map { it.first })
                    as? ScreenScraperGenreMap.Observation.Complete
                    ?: throw SourceGenreCorrupt()
                valid(
                    mapped.unmappedSourceIds.isEmpty() && pairs.all { (id, genre) ->
                        val one = ScreenScraperGenreMap.map(listOf(id))
                            as? ScreenScraperGenreMap.Observation.Complete
                        one != null && one.unmappedSourceIds.isEmpty() && one.canonicalIds == setOf(genre)
                    },
                )
                put(
                    gid,
                    GenreProvenance.SourceGenres(
                        SOURCE, row.sourceEpoch, row.gameId, row.catalogVersion,
                        mapped.canonicalIds, row.genreRevision, row.observedAtMillis,
                    ),
                )
            }
        }
    }

    suspend fun canRevoke(db: PooledConnection, id: UUID): Boolean {
        if (id != SourceGameGenres.PROVIDER) return true
        val revision = marker(db)
        val row = authority(db, revision)
        val room = row != null || db.usePrepared("SELECT COUNT(*) FROM source_genre_authority") {
            valid(it.step()); it.getLong(0) < MAX_AUTHORITIES
        }
        return room && revision < Long.MAX_VALUE && (row?.epoch ?: 0) < Long.MAX_VALUE
    }

    /** Same ordinary transaction as credential/scope revocation; retain desired preference and history. */
    suspend fun revoke(db: PooledConnection, id: UUID) {
        if (id != SourceGameGenres.PROVIDER) return
        val revision = marker(db)
        val row = authority(db, revision)
        valid(revision < Long.MAX_VALUE && (row?.epoch ?: 0) < Long.MAX_VALUE)
        replaceAuthority(db, row?.enabled ?: false, (row?.epoch ?: 0) + 1, revision + 1, ever = true)
        removeObservations(db)
        advance(db, revision + 1)
    }

    suspend fun replaceAuthority(db: PooledConnection, enabled: Boolean, epoch: Long, revision: Long, ever: Boolean) {
        db.usePrepared("INSERT INTO source_genre_authority VALUES(?,?,?,?,?,?) ON CONFLICT(providerId) " +
            "DO UPDATE SET enabled=excluded.enabled,epoch=excluded.epoch,changedRevision=excluded.changedRevision," +
            "everConfigured=excluded.everConfigured") {
            it.bindUserGenreValues(provider, SOURCE, enabled, epoch, revision, ever); it.step()
        }
    }
    suspend fun removeObservations(db: PooledConnection) {
        db.usePrepared("DELETE FROM source_game_genre WHERE providerId=?") { it.bindText(1, provider); it.step() }
    }
    suspend fun advance(db: PooledConnection, revision: Long) {
        db.usePrepared("UPDATE source_genre_meta SET revision=? WHERE id=1") { it.bindLong(1, revision); it.step() }
    }
}
