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
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * One game's screen order (IMPLEMENTATION-BASELINE-558, LIVE-SWAP-INTERFACES-551 §6.3; INV-77): [swapped] true means the
 * game appears where the current configuration shows the library. It names no display label, signature or configuration,
 * so it cannot rewrite or pin physical identity, and it keeps its meaning after screens are identified again, docked or
 * restored on another device. The arrangement (display_arrangement, "gra1" text) is a separate record it never touches.
 */
@Entity(tableName = "game_screen_order")
internal data class GameScreenOrderRow(@PrimaryKey val gameId: String, val swapped: Boolean, val revision: Long)

/** The bounded acknowledgment of one order write: an uncertain save is resolved from it, never written again. */
@Entity(tableName = "game_screen_order_receipt")
internal data class GameScreenOrderReceiptRow(@PrimaryKey val operationId: String, val digest: String,
    val revision: Long, val sequence: Long)

/** Two additive empty tables; only a copied generation 67 is migrated, and no existing row is read or written. */
internal object GameScreenOrderMigration {
    const val FROM = 67
    const val TO = 68

    /** Exactly the table SQL Room exports for schema 68, so a fresh and a migrated store have the same shape. */
    val CREATE = listOf(
        "CREATE TABLE IF NOT EXISTS `game_screen_order` (`gameId` TEXT NOT NULL, `swapped` INTEGER NOT NULL, " +
            "`revision` INTEGER NOT NULL, PRIMARY KEY(`gameId`))",
        "CREATE TABLE IF NOT EXISTS `game_screen_order_receipt` (`operationId` TEXT NOT NULL, `digest` TEXT NOT NULL, " +
            "`revision` INTEGER NOT NULL, `sequence` INTEGER NOT NULL, PRIMARY KEY(`operationId`))",
    )
}

internal object SchemaSixtySevenToSixtyEight : Migration(GameScreenOrderMigration.FROM, GameScreenOrderMigration.TO) {
    override fun migrate(connection: SQLiteConnection) { GameScreenOrderMigration.CREATE.forEach(connection::execSQL) }
}

/**
 * One game's screen order as read in one transaction, bound to the store generation and epoch it came from. A game that
 * never had one is not swapped at revision 0: the configuration's games display.
 */
data class GameScreenOrder(val generation: UUID, val epoch: Long, val gameId: String, val swapped: Boolean,
    val revision: Long)

/**
 * Sets [swapped] for the game against the exact order a surface showed, so a repeated or late press can change it at most
 * once. The unchanged [operationId] must be kept when resolving an uncertain save; never retry with a fresh one.
 */
data class GameScreenOrderCommand(val operationId: UUID, val expected: GameScreenOrder, val swapped: Boolean) {
    internal fun digest(): String {
        require(UUID.fromString(expected.gameId).toString() == expected.gameId)
        require(expected.epoch > 0 && expected.revision >= 0)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            fun text(value: String) {
                val encoded = value.toByteArray(Charsets.UTF_8)
                output.writeInt(encoded.size); output.write(encoded)
            }
            output.writeInt(1)
            text(expected.generation.toString()); output.writeLong(expected.epoch)
            text(expected.gameId); output.writeLong(expected.revision)
            output.writeBoolean(swapped)
        }
        check(bytes.size() <= 256)
        return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

/** Durable is current, not merely a historical successful write; every other outcome claims nothing saved. */
sealed interface GameScreenOrderResult {
    data class Durable(val order: GameScreenOrder, val operationId: UUID) : GameScreenOrderResult
    /** The shown order is stale (a newer write, or another store generation); nothing was written. */
    data class Conflict(val current: GameScreenOrder) : GameScreenOrderResult
    /** This operation committed, and a newer write has replaced it since. */
    data class Superseded(val current: GameScreenOrder) : GameScreenOrderResult
    /** The outcome cannot be proven; resolve it with the same operation ID. */
    data class Unknown(val operationId: UUID) : GameScreenOrderResult
    data object InvalidCommand : GameScreenOrderResult
    data object OperationIdReused : GameScreenOrderResult
    data object RevisionExhausted : GameScreenOrderResult
}

/**
 * Per-game screen order on the launcher's shared store, with the same write rules as the emulator choice
 * ([LaunchPreferences]): one durable transaction, the shown revision compared before writing, a bounded receipt per
 * operation, and clearing written as "not swapped" at the next revision, never a deleted row.
 */
class GameScreenOrders internal constructor(private val store: DurableStore) {
    /** The game's current order. A game the store does not know, or a malformed row, is an error, never the default. */
    suspend fun read(gameId: String): GameScreenOrder {
        require(UUID.fromString(gameId).toString() == gameId)
        currentCoroutineContext().ensureActive()
        return store.assetTransaction { meta -> GameScreenOrderRows.read(this, meta, gameId) }
    }

    /** Compare the shown revision inside the writer's transaction; accepted work keeps the store's usual durability. */
    suspend fun choose(command: GameScreenOrderCommand): GameScreenOrderResult {
        val digest = try { command.digest() } catch (_: IllegalArgumentException) {
            return GameScreenOrderResult.InvalidCommand
        }
        currentCoroutineContext().ensureActive()
        return try {
            store.callerBoundTransaction { meta -> GameScreenOrderRows.choose(this, meta, command, digest) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // An exception cannot prove COMMIT rolled back. Keep the operation identity for exact resolution.
            GameScreenOrderResult.Unknown(command.operationId)
        }
    }

    /** Read an earlier operation's acknowledgment without replaying or creating a write. */
    suspend fun resolve(command: GameScreenOrderCommand): GameScreenOrderResult {
        val digest = try { command.digest() } catch (_: IllegalArgumentException) {
            return GameScreenOrderResult.InvalidCommand
        }
        currentCoroutineContext().ensureActive()
        return try {
            store.assetTransaction { meta -> GameScreenOrderRows.resolve(this, meta, command, digest) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            GameScreenOrderResult.Unknown(command.operationId)
        }
    }
}

/** Bounded order and receipt reads, and one compare-and-set write (baseline 558). */
internal object GameScreenOrderRows {
    private const val RECEIPTS = 128L

    suspend fun read(db: PooledConnection, meta: StoreMeta, gameId: String): GameScreenOrder {
        // Only a game the store knows has an order; a stray ID is refused, never given a row.
        db.usePrepared("SELECT COUNT(*) FROM game_identity WHERE gameId=?") {
            it.bindText(1, gameId)
            check(it.step() && it.getLong(0) == 1L) { "Unknown game" }
        }
        val generation = UUID.fromString(meta.generation).also { check(it.toString() == meta.generation) }
        check(meta.epoch > 0)
        return db.usePrepared(
            "SELECT swapped,revision,typeof(swapped),typeof(revision) FROM game_screen_order WHERE gameId=?"
        ) {
            it.bindText(1, gameId)
            if (!it.step()) GameScreenOrder(generation, meta.epoch, gameId, false, 0) else {
                check(it.getText(2) == "integer" && it.getLong(0) in 0..1) { "Malformed screen order" }
                check(it.getText(3) == "integer" && it.getLong(1) > 0) { "Malformed screen order revision" }
                val order = GameScreenOrder(generation, meta.epoch, gameId, it.getLong(0) == 1L, it.getLong(1))
                check(!it.step())
                order
            }
        }
    }

    suspend fun choose(db: PooledConnection, meta: StoreMeta, command: GameScreenOrderCommand,
        digest: String): GameScreenOrderResult {
        val expected = command.expected
        val current = read(db, meta, expected.gameId)
        if (current.generation != expected.generation || current.epoch != expected.epoch) {
            return GameScreenOrderResult.Conflict(current)
        }
        val receipt = receipt(db, command.operationId)
        if (receipt != null) {
            if (receipt.first != digest) return GameScreenOrderResult.OperationIdReused
            return if (receipt.second == current.revision) GameScreenOrderResult.Durable(current, command.operationId)
                else GameScreenOrderResult.Superseded(current)
        }
        if (current.revision != expected.revision) return GameScreenOrderResult.Conflict(current)
        if (current.revision == Long.MAX_VALUE) return GameScreenOrderResult.RevisionExhausted
        val sequence = db.usePrepared(
            "SELECT coalesce(max(sequence),0),typeof(coalesce(max(sequence),0)) FROM game_screen_order_receipt"
        ) {
            check(it.step() && it.getText(1) == "integer")
            it.getLong(0).also { value -> check(value >= 0 && !it.step()) }
        }
        if (sequence == Long.MAX_VALUE) return GameScreenOrderResult.RevisionExhausted
        val revision = current.revision + 1
        // Only this game's own row: the arrangement and every other game's order are never read or written here.
        LibraryProjectionQueries.execute(db,
            "INSERT INTO game_screen_order(gameId,swapped,revision) VALUES (?,?,?) " +
                "ON CONFLICT(gameId) DO UPDATE SET swapped=excluded.swapped,revision=excluded.revision",
            listOf(current.gameId, if (command.swapped) 1L else 0L, revision))
        LibraryProjectionQueries.execute(db,
            "INSERT INTO game_screen_order_receipt(operationId,digest,revision,sequence) VALUES (?,?,?,?)",
            listOf(command.operationId.toString(), digest, revision, sequence + 1))
        db.usePrepared("DELETE FROM game_screen_order_receipt WHERE sequence<=?") {
            it.bindLong(1, sequence + 1 - RECEIPTS); it.step()
        }
        val after = read(db, meta, current.gameId)
        check(after.revision == revision && after.swapped == command.swapped)
        return GameScreenOrderResult.Durable(after, command.operationId)
    }

    /** Read-only confirmation: a caller's Durable value alone cannot manufacture a committed operation. */
    suspend fun resolve(db: PooledConnection, meta: StoreMeta, command: GameScreenOrderCommand,
        digest: String): GameScreenOrderResult {
        val expected = command.expected
        val current = read(db, meta, expected.gameId)
        if (current.generation != expected.generation || current.epoch != expected.epoch) {
            return GameScreenOrderResult.Conflict(current)
        }
        val stored = receipt(db, command.operationId) ?: return GameScreenOrderResult.Unknown(command.operationId)
        if (stored.first != digest) return GameScreenOrderResult.OperationIdReused
        return if (stored.second == current.revision) GameScreenOrderResult.Durable(current, command.operationId)
            else GameScreenOrderResult.Superseded(current)
    }

    private suspend fun receipt(db: PooledConnection, id: UUID): Pair<String, Long>? = db.usePrepared(
        "SELECT digest,revision,length(digest),typeof(revision),typeof(digest) FROM game_screen_order_receipt " +
            "WHERE operationId=?"
    ) {
        it.bindText(1, id.toString())
        if (!it.step()) null else {
            check(it.getText(4) == "text" && it.getLong(2) == 64L && it.getText(3) == "integer")
            val digest = it.getText(0).also { value -> check(value.matches(Regex("[0-9a-f]{64}"))) }
            val value = digest to it.getLong(1)
            check(value.second > 0 && !it.step())
            value
        }
    }
}
