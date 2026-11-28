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

/**
 * Exact addressed rows for provider library state.
 * Performs strict validation and guards before decoding.
 */
internal object ProviderLibraryStored {

    suspend fun birth(db: PooledConnection, gameId: UUID): GameLibraryBirthRow? = db.usePrepared(
        "SELECT " +
        "CASE WHEN (typeof(firstSeenMillis)='integer' AND firstSeenMillis>=0) THEN firstSeenMillis ELSE -1 END, " +
        "CASE WHEN (typeof(birthRevision)='integer' AND birthRevision>0 AND birthRevision<=(SELECT revision FROM store_meta WHERE id=1)) THEN birthRevision ELSE -1 END " +
        "FROM game_library_birth WHERE gameId = ?"
    ) {
        it.bindText(1, gameId.toString())
        if (!it.step()) return@usePrepared null

        val firstSeenMillis = it.getLong(0)
        val birthRevision = it.getLong(1)
        if (firstSeenMillis < 0L || birthRevision <= 0L) {
            throw IllegalStateException("Corrupt game_library_birth types/bounds")
        }

        GameLibraryBirthRow(gameId.toString(), firstSeenMillis, birthRevision)
    }

    private suspend fun identityDecoder(db: PooledConnection, gameId: UUID): Long? = db.usePrepared(
        "SELECT " +
        "CASE WHEN (typeof(kind)='text' AND length(CAST(kind AS BLOB))>0 AND length(CAST(kind AS BLOB))<=64) THEN kind ELSE NULL END, " +
        "CASE WHEN (canonicalGameId IS NULL OR (typeof(canonicalGameId)='text' AND length(CAST(canonicalGameId AS BLOB))=36)) THEN canonicalGameId ELSE 'CORRUPT' END, " +
        "CASE WHEN (typeof(linkRevision)='integer' AND linkRevision>0 AND linkRevision<=(SELECT revision FROM store_meta WHERE id=1)) THEN linkRevision ELSE -1 END, " +
        "CASE WHEN (typeof(tombstoned)='integer' AND tombstoned IN (0,1)) THEN tombstoned ELSE -1 END " +
        "FROM game_identity WHERE gameId = ?"
    ) {
        it.bindText(1, gameId.toString())
        if (!it.step()) throw IllegalStateException("Missing identity for game")

        if (it.isNull(0)) throw IllegalStateException("Corrupt kind type or bounds in game_identity")
        val kind = it.getText(0)
        if (!GameProviderCommands.validText(kind, 64, 64)) throw IllegalStateException("Corrupt kind text in game_identity")

        val canonicalGameId = if (it.isNull(1)) null else it.getText(1)
        if (canonicalGameId == "CORRUPT") throw IllegalStateException("Corrupt canonicalGameId in game_identity")
        if (canonicalGameId != null && !GameProviderCommands.canonicalUuid(canonicalGameId)) {
            throw IllegalStateException("Corrupt canonicalGameId format")
        }

        val linkRevision = it.getLong(2)
        val tombstoned = it.getLong(3)
        if (linkRevision <= 0L || tombstoned < 0L) {
            throw IllegalStateException("Corrupt numerics or boolean flag in game_identity")
        }

        // strict direct provider_library only; valid other kind/alias/tombstone returns null
        if (tombstoned == 1L || kind != "provider_library" || canonicalGameId != null) return@usePrepared null

        linkRevision
    }

    suspend fun binding(db: PooledConnection, instanceId: UUID, gameItemId: String): GameProviderLibraryBindingRow? {
        if (!GameProviderCommands.validText(gameItemId, ProviderStoreLimits.MAX_ITEM_POINTS, ProviderStoreLimits.MAX_ITEM_BYTES) || gameItemId.length > 1024) {
            throw IllegalStateException("Invalid caller gameItemId bounds")
        }
        val row = db.usePrepared(
            "SELECT " +
            "CASE WHEN (typeof(gameId)='text' AND length(CAST(gameId AS BLOB))=36) THEN gameId ELSE NULL END, " +
            "CASE WHEN (typeof(bindingRevision)='integer' AND bindingRevision>0 AND bindingRevision<=(SELECT revision FROM store_meta WHERE id=1)) THEN bindingRevision ELSE -1 END " +
            "FROM game_provider_library_binding WHERE instanceId = ? AND gameItemId = ?"
        ) {
            it.bindText(1, instanceId.toString())
            it.bindText(2, gameItemId)
            if (!it.step()) return@usePrepared null

            if (it.isNull(0)) throw IllegalStateException("Corrupt gameId type/length in binding")
            val gameIdText = it.getText(0)
            if (!GameProviderCommands.canonicalUuid(gameIdText)) throw IllegalStateException("Corrupt gameId format in binding")

            val bindingRevision = it.getLong(1)
            if (bindingRevision <= 0L) throw IllegalStateException("Corrupt bindingRevision in binding")

            GameProviderLibraryBindingRow(instanceId.toString(), gameItemId, gameIdText, bindingRevision)
        } ?: return null
        val instance = checkNotNull(GameProviderStored.instance(db, instanceId)) { "Missing instance for binding" }
        db.usePrepared("SELECT CASE WHEN typeof(revision)='integer' AND revision>=0 THEN revision ELSE -1 END " +
            "FROM store_meta WHERE id=1") { meta ->
            check(meta.step()) { "Missing store metadata" }
            val revision = meta.getLong(0)
            check(revision >= 0 && instance.configurationRevision <= revision) { "Source configuration ahead of store" }
        }
        val gameId = UUID.fromString(row.gameId)
        identityDecoder(db, gameId)
        if (birth(db, gameId) == null) throw IllegalStateException("Missing birth for binding")
        return row
    }

    suspend fun canonicalLink(db: PooledConnection, gameId: UUID): Long? {
        val linkRev = identityDecoder(db, gameId) ?: return null
        if (birth(db, gameId) == null) throw IllegalStateException("Missing birth for direct provider identity")

        val bindingKey = db.usePrepared(
            "SELECT " +
            "CASE WHEN (typeof(instanceId)='text' AND length(CAST(instanceId AS BLOB))=36) THEN instanceId ELSE NULL END, " +
            "CASE WHEN (typeof(gameItemId)='text' AND length(CAST(gameItemId AS BLOB))>0 AND length(CAST(gameItemId AS BLOB))<=4096) THEN gameItemId ELSE NULL END " +
            "FROM game_provider_library_binding WHERE gameId = ? LIMIT 1"
        ) { stmt ->
            stmt.bindText(1, gameId.toString())
            if (!stmt.step()) return@usePrepared null

            if (stmt.isNull(0)) throw IllegalStateException("Corrupt instanceId type/length in binding")
            val instanceIdText = stmt.getText(0)
            if (!GameProviderCommands.canonicalUuid(instanceIdText)) throw IllegalStateException("Corrupt instanceId format in binding")

            if (stmt.isNull(1)) throw IllegalStateException("Corrupt gameItemId bounds")
            val itemId = stmt.getText(1)

            UUID.fromString(instanceIdText) to itemId
        } ?: return null
        val retained = binding(db, bindingKey.first, bindingKey.second)
            ?: throw IllegalStateException("Missing binding for found key")
        check(retained.gameId == gameId.toString()) { "Binding gameId mismatch" }
        return linkRev
    }

    suspend fun birthCount(db: PooledConnection): Long = db.usePrepared(
        "SELECT typeof(COUNT(*)), COUNT(*) FROM (SELECT 1 FROM game_library_birth LIMIT 100001)"
    ) {
        if (!it.step() || it.getText(0) != "integer") throw IllegalStateException("Failed to count births")
        val c = it.getLong(1)
        if (c < 0L) throw IllegalStateException("Negative count")
        c
    }

    suspend fun bindingCount(db: PooledConnection): Long = db.usePrepared(
        "SELECT typeof(COUNT(*)), COUNT(*) FROM (SELECT 1 FROM game_provider_library_binding LIMIT 100001)"
    ) {
        if (!it.step() || it.getText(0) != "integer") throw IllegalStateException("Failed to count bindings")
        val c = it.getLong(1)
        if (c < 0L) throw IllegalStateException("Negative count")
        c
    }

    suspend fun gameBindingCount(db: PooledConnection, gameId: UUID): Long = db.usePrepared(
        "SELECT typeof(COUNT(*)), COUNT(*) FROM (SELECT 1 FROM game_provider_library_binding WHERE gameId = ? LIMIT 100001)"
    ) {
        it.bindText(1, gameId.toString())
        if (!it.step() || it.getText(0) != "integer") throw IllegalStateException("Failed to count game bindings")
        val c = it.getLong(1)
        if (c < 0L) throw IllegalStateException("Negative count")
        c
    }
}
