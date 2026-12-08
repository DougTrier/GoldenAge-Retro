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
import androidx.room.PooledConnection
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(tableName = "system_emulator_choice")
internal data class SystemEmulatorChoiceRow(@PrimaryKey val platformId: String, val routeId: String?,
    val revision: Long, val routeFingerprint: String?, val askEveryTime: Boolean?)

@Entity(tableName = "launch_choice_receipt")
internal data class LaunchChoiceReceiptRow(@PrimaryKey val operationId: String, val digest: String,
    val gameRevision: Long, val systemRevision: Long, val sequence: Long)

/** Bounded current preference/receipt reads and one atomic game/system write (baseline264). */
internal object LaunchChoiceRows {
    private const val RECEIPTS = 128L
    private val absent = LaunchPreference(null, null, null, 0)

    suspend fun snapshot(db: PooledConnection, meta: StoreMeta, gameId: String,
        platformId: String, trial: Boolean = false): LaunchChoiceSnapshot {
        // The current library, not an old chooser's title/system, owns the classification used for this write.
        val head = LibraryBrowseQueries.head(db) ?: error("No current library")
        db.usePrepared("SELECT platformId,length(platformId),typeof(platformId) FROM library_browse_entry WHERE browseId=? AND gameId=?") {
            it.bindText(1, head.browseId); it.bindText(2, gameId)
            check(it.step())
            // A Needs review trial is read for the system being tried, which the library does not hold yet (INV-796).
            if (!trial) {
                check(!it.isNull(0) && it.getText(2) == "text" && it.getLong(1) in 1..128)
                check(SearchLibrary.canonicalSystem(it.getText(0)) == platformId)
            }
            check(!it.step())
        }
        val generation = UUID.fromString(meta.generation).also { check(it.toString() == meta.generation) }
        check(meta.epoch > 0)
        return LaunchChoiceSnapshot(generation, meta.epoch, gameId, platformId,
            UUID.fromString(head.browseId), head.revision,
            // The game's own choice belongs to its library system, so a trial uses only the tried system's default.
            if (trial) absent else preference(db, "game_emulator_choice", "gameId", gameId),
            preference(db, "system_emulator_choice", "platformId", platformId))
    }

    private suspend fun preference(db: PooledConnection, table: String, key: String,
        id: String): LaunchPreference = db.usePrepared(
        "SELECT routeId,routeFingerprint,askEveryTime,revision,typeof(revision),length(routeId)," +
            "length(routeFingerprint),typeof(askEveryTime),typeof(routeId),typeof(routeFingerprint) FROM $table WHERE $key=?"
    ) {
        it.bindText(1, id)
        if (!it.step()) absent else {
            check(it.getText(4) == "integer" && it.getLong(3) > 0)
            check(it.isNull(0) || it.getText(8) == "text" && it.getLong(5) in 1..64)
            check(it.isNull(1) || it.getText(9) == "text" && it.getLong(6) == 64L)
            check(it.isNull(2) || it.getText(7) == "integer" && it.getLong(2) in 0..1)
            val route = if (it.isNull(0)) null else it.getText(0)
            val fingerprint = if (it.isNull(1)) null else it.getText(1)
            check(fingerprint == null || route != null && fingerprint.matches(Regex("[0-9a-f]{64}")))
            val value = LaunchPreference(route, fingerprint,
                if (it.isNull(2)) null else it.getLong(2) == 1L, it.getLong(3))
            check(!it.step())
            value
        }
    }

    suspend fun choose(db: PooledConnection, meta: StoreMeta, command: LaunchChoiceCommand,
        digest: String): LaunchChoiceResult {
        val expected = command.expected
        val current = snapshot(db, meta, expected.gameId, expected.platformId)
        if (current.generation != expected.generation || current.epoch != expected.epoch ||
            current.browseId != expected.browseId || current.browseRevision != expected.browseRevision) {
            return LaunchChoiceResult.Conflict(current)
        }
        val receipt = receipt(db, command.operationId)
        if (receipt != null) {
            if (receipt.first != digest) return LaunchChoiceResult.OperationIdReused
            return if (receipt.second == current.game.revision && receipt.third == current.system.revision) {
                LaunchChoiceResult.Durable(current, command.operationId)
            } else LaunchChoiceResult.Superseded(current)
        }
        if (current.game.revision != expected.game.revision || current.system.revision != expected.system.revision) {
            return LaunchChoiceResult.Conflict(current)
        }
        if (current.game.revision == Long.MAX_VALUE ||
            command.scope == LaunchChoiceScope.System && current.system.revision == Long.MAX_VALUE) {
            return LaunchChoiceResult.RevisionExhausted
        }
        val sequence = db.usePrepared("SELECT coalesce(max(sequence),0),typeof(coalesce(max(sequence),0)) FROM launch_choice_receipt") {
            check(it.step() && it.getText(1) == "integer")
            it.getLong(0).also { value -> check(value >= 0 && !it.step()) }
        }
        if (sequence == Long.MAX_VALUE) return LaunchChoiceResult.RevisionExhausted
        val gameRevision = current.game.revision + 1
        val systemRevision = if (command.scope == LaunchChoiceScope.System) current.system.revision + 1
            else current.system.revision
        if (command.scope == LaunchChoiceScope.Game) {
            write(db, "game_emulator_choice", "gameId", current.gameId, command.routeId,
                command.routeFingerprint, command.askEveryTime, gameRevision)
        } else {
            write(db, "system_emulator_choice", "platformId", current.platformId, command.routeId,
                command.routeFingerprint, command.askEveryTime, systemRevision)
            // Explicit System scope includes this game. Keep a tombstone so an older game prompt cannot revive it.
            write(db, "game_emulator_choice", "gameId", current.gameId, null, null, null, gameRevision)
        }
        LibraryProjectionQueries.execute(db,
            "INSERT INTO launch_choice_receipt(operationId,digest,gameRevision,systemRevision,sequence) VALUES (?,?,?,?,?)",
            listOf(command.operationId.toString(), digest, gameRevision, systemRevision, sequence + 1))
        db.usePrepared("DELETE FROM launch_choice_receipt WHERE sequence<=?") {
            it.bindLong(1, sequence + 1 - RECEIPTS); it.step()
        }
        val after = snapshot(db, meta, current.gameId, current.platformId)
        check(after.game.revision == gameRevision && after.system.revision == systemRevision)
        return LaunchChoiceResult.Durable(after, command.operationId)
    }

    /** Read-only confirmation: a caller's Durable value alone cannot manufacture a committed operation. */
    suspend fun resolve(db: PooledConnection, meta: StoreMeta, command: LaunchChoiceCommand,
        digest: String): LaunchChoiceResult {
        val expected = command.expected
        val current = snapshot(db, meta, expected.gameId, expected.platformId)
        if (current.generation != expected.generation || current.epoch != expected.epoch ||
            current.browseId != expected.browseId || current.browseRevision != expected.browseRevision) {
            return LaunchChoiceResult.Conflict(current)
        }
        val stored = receipt(db, command.operationId) ?: return LaunchChoiceResult.Unknown(command.operationId)
        if (stored.first != digest) return LaunchChoiceResult.OperationIdReused
        return if (stored.second == current.game.revision && stored.third == current.system.revision) {
            LaunchChoiceResult.Durable(current, command.operationId)
        } else LaunchChoiceResult.Superseded(current)
    }

    private suspend fun receipt(db: PooledConnection, id: UUID): Triple<String, Long, Long>? = db.usePrepared(
        "SELECT digest,gameRevision,systemRevision,length(digest),typeof(gameRevision),typeof(systemRevision),typeof(digest) " +
            "FROM launch_choice_receipt WHERE operationId=?"
    ) {
        it.bindText(1, id.toString())
        if (!it.step()) null else {
            check(it.getText(6) == "text" && it.getLong(3) == 64L &&
                it.getText(4) == "integer" && it.getText(5) == "integer")
            val digest = it.getText(0).also { value -> check(value.matches(Regex("[0-9a-f]{64}"))) }
            val value = Triple(digest, it.getLong(1), it.getLong(2))
            check(value.second > 0 && value.third >= 0 && !it.step())
            value
        }
    }

    private suspend fun write(db: PooledConnection, table: String, key: String, id: String,
        route: String?, fingerprint: String?, ask: Boolean?, revision: Long) {
        LibraryProjectionQueries.execute(db,
            "INSERT INTO $table($key,routeId,revision,routeFingerprint,askEveryTime) VALUES (?,?,?,?,?) " +
                "ON CONFLICT($key) DO UPDATE SET routeId=excluded.routeId,revision=excluded.revision," +
                "routeFingerprint=excluded.routeFingerprint,askEveryTime=excluded.askEveryTime",
            listOf(id, route, revision, fingerprint, ask?.let { if (it) 1L else 0L }))
    }

    /** Compatibility write: retain its current Ask override, invalidate unqualified route provenance, keep the revision. */
    suspend fun chooseLegacy(db: PooledConnection, gameId: String, routeId: String?) {
        val old = preference(db, "game_emulator_choice", "gameId", gameId)
        check(old.revision < Long.MAX_VALUE)
        write(db, "game_emulator_choice", "gameId", gameId, routeId, null,
            if (routeId == null) null else old.askEveryTime, old.revision + 1)
    }

    /** Read all saved per-system default route choices for the Emulators & Cores hub. */
    suspend fun allSystemDefaults(db: PooledConnection): Map<String, LaunchPreference> {
        val out = LinkedHashMap<String, LaunchPreference>()
        db.usePrepared(
            "SELECT platformId,routeId,routeFingerprint,askEveryTime,revision FROM system_emulator_choice"
        ) { stmt ->
            while (stmt.step()) {
                val platformId = stmt.getText(0)
                val route = if (stmt.isNull(1)) null else stmt.getText(1)
                val fp = if (stmt.isNull(2)) null else stmt.getText(2)
                val ask = if (stmt.isNull(3)) null else stmt.getLong(3) == 1L
                val rev = stmt.getLong(4)
                out[platformId] = LaunchPreference(route, fp, ask, rev)
            }
        }
        return out
    }

    /** Save or clear a single system's default route atomically with a monotonic revision. */
    suspend fun setSystemDefault(db: PooledConnection, platformId: String, routeId: String?,
        routeFingerprint: String?): Boolean {
        val current = preference(db, "system_emulator_choice", "platformId", platformId)
        if (current.revision == Long.MAX_VALUE) return false
        write(db, "system_emulator_choice", "platformId", platformId, routeId, routeFingerprint,
            if (routeId == null) null else false, current.revision + 1)
        return true
    }
}
