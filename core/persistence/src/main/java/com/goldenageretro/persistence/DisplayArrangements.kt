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
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * One confirmed screen arrangement per display configuration, with a single Undo level.
 * The arrangement text is opaque here: the hardware module owns its codec, and this store validates
 * only its own contract. See docs/baselines/IMPLEMENTATION-BASELINE-12.md §6.
 */
@Entity(tableName = "display_arrangement")
internal data class DisplayArrangementRow(@PrimaryKey val configurationDigest: String, val encoded: String,
    val previousEncoded: String?, val revision: Long, val operationId: String, val operationDigest: String)

/** Empty on migration, so every earlier fingerprint is preserved; no existing row is touched. */
internal object SchemaFortyFourToFortyFive : Migration(44, 45) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE display_arrangement (configurationDigest TEXT NOT NULL, encoded TEXT NOT NULL, previousEncoded TEXT, revision INTEGER NOT NULL, operationId TEXT NOT NULL, operationDigest TEXT NOT NULL, PRIMARY KEY(configurationDigest))")
    }
}

/** One stored screen arrangement for one display configuration, with the one it replaced for undo. */
data class DisplayArrangementRecord(val configurationDigest: String, val encoded: String, val previousEncoded: String?,
    val revision: Long, val operationId: UUID)

/** What confirming an arrangement did; only Recorded and AlreadyRecorded mean it is stored. */
sealed interface DisplayArrangementResult {
    data class Recorded(val record: DisplayArrangementRecord) : DisplayArrangementResult
    /** The same confirm, retried after a lost reply. Nothing was written twice. */
    data class AlreadyRecorded(val record: DisplayArrangementRecord) : DisplayArrangementResult
    /** The expected revision is stale; a newer confirm is kept and nothing was written. */
    data class Conflict(val current: DisplayArrangementRecord?) : DisplayArrangementResult
    /** The operation ID was already used for a different confirm. Nothing was written. */
    data object OperationMismatch : DisplayArrangementResult
    data object Ineligible : DisplayArrangementResult
    data object StoreChanged : DisplayArrangementResult
    /** The write could not be proven; it was rolled back and nothing is claimed saved. */
    data object ConstraintRefused : DisplayArrangementResult
}

/** The confirmed screen arrangements, one per display configuration, on the shared store. */
class DisplayArrangements internal constructor(private val store: DurableStore, private val ownerGeneration: UUID) {

    suspend fun confirm(configurationDigest: String, encoded: String, previousEncoded: String?, expectedRevision: Long,
        operationId: UUID): DisplayArrangementResult {
        if (!digestShape(configurationDigest) || !textShape(encoded) || (previousEncoded != null && !textShape(previousEncoded)) ||
            expectedRevision !in 0 until Long.MAX_VALUE - 1) return DisplayArrangementResult.Ineligible
        val digest = operationDigest(configurationDigest, encoded, previousEncoded, expectedRevision)
        val caller = currentCoroutineContext()
        return try { store.assetTransaction { meta ->
            caller.ensureActive()
            if (meta.generation != ownerGeneration.toString()) return@assetTransaction DisplayArrangementResult.StoreChanged
            val current = row(this, configurationDigest)
            if (current != null && current.operationId == operationId.toString()) {
                return@assetTransaction if (current.operationDigest == digest) DisplayArrangementResult.AlreadyRecorded(current.record())
                    else DisplayArrangementResult.OperationMismatch
            }
            if ((current?.revision ?: 0L) != expectedRevision) return@assetTransaction DisplayArrangementResult.Conflict(current?.record())
            val next = DisplayArrangementRow(configurationDigest, encoded, previousEncoded, expectedRevision + 1, operationId.toString(), digest)
            if (current == null) {
                usePrepared("INSERT INTO display_arrangement(configurationDigest,encoded,previousEncoded,revision,operationId,operationDigest) VALUES (?,?,?,?,?,?)") {
                    bind(it, next); it.step()
                }
            } else {
                usePrepared("UPDATE display_arrangement SET encoded=?2,previousEncoded=?3,revision=?4,operationId=?5,operationDigest=?6 WHERE configurationDigest=?1 AND revision=?7") {
                    bind(it, next); it.bindLong(7, current.revision); it.step()
                }
            }
            if (usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) } != 1L)
                throw android.database.sqlite.SQLiteConstraintException("Arrangement write not acknowledged")
            if (row(this, configurationDigest) != next) throw android.database.sqlite.SQLiteConstraintException("Arrangement readback mismatch")
            caller.ensureActive()
            DisplayArrangementResult.Recorded(next.record())
        } } catch (_: MalformedArrangement) { DisplayArrangementResult.ConstraintRefused }
        catch (_: android.database.SQLException) { DisplayArrangementResult.ConstraintRefused }
    }

    /** The current record, or null when none exists. Malformed stored bytes throw rather than read as absent. */
    suspend fun read(configurationDigest: String): DisplayArrangementRecord? {
        require(digestShape(configurationDigest))
        return store.assetTransaction { row(this, configurationDigest)?.record() }
    }

    private fun bind(statement: androidx.sqlite.SQLiteStatement, row: DisplayArrangementRow) {
        statement.bindText(1, row.configurationDigest); statement.bindText(2, row.encoded)
        if (row.previousEncoded == null) statement.bindNull(3) else statement.bindText(3, row.previousEncoded)
        statement.bindLong(4, row.revision); statement.bindText(5, row.operationId); statement.bindText(6, row.operationDigest)
    }

    private fun DisplayArrangementRow.record() = DisplayArrangementRecord(configurationDigest, encoded, previousEncoded, revision, UUID.fromString(operationId))

    private suspend fun row(db: PooledConnection, configurationDigest: String): DisplayArrangementRow? =
        db.usePrepared("SELECT encoded,previousEncoded,revision,operationId,operationDigest,typeof(encoded),typeof(previousEncoded),typeof(revision),typeof(operationId),typeof(operationDigest) FROM display_arrangement WHERE configurationDigest=?") {
            it.bindText(1, configurationDigest)
            if (!it.step()) return@usePrepared null
            if (it.getText(5) != "text" || it.getText(6) !in setOf("text", "null") || it.getText(7) != "integer" ||
                it.getText(8) != "text" || it.getText(9) != "text") throw MalformedArrangement()
            val row = DisplayArrangementRow(configurationDigest, it.getText(0), if (it.isNull(1)) null else it.getText(1),
                it.getLong(2), it.getText(3), it.getText(4))
            val id = runCatching { UUID.fromString(row.operationId) }.getOrNull()
            if (!textShape(row.encoded) || (row.previousEncoded != null && !textShape(row.previousEncoded)) || row.revision !in 1 until Long.MAX_VALUE ||
                id?.toString() != row.operationId || !digestShape(row.operationDigest)) throw MalformedArrangement()
            row
        }

    companion object {
        const val MAX_ENCODED_BYTES = 8 * 1024
        private const val STORE_NAME = "goldenage-retro.db"

        /** The arrangement store in the same app-private database as every other durable choice. */
        suspend fun open(context: Context): DisplayArrangements {
            val store = DurableStore.open(context.applicationContext, STORE_NAME)
            return DisplayArrangements(store, store.snapshot().generation)
        }

        internal suspend fun forStore(store: DurableStore) = DisplayArrangements(store, store.snapshot().generation)

        /** The key the caller files a configuration under: SHA-256 of its configuration key text. */
        fun configurationDigest(configurationKey: String): String = sha256(configurationKey)

        private fun digestShape(value: String) = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
        private fun textShape(value: String) = value.isNotEmpty() && value.toByteArray(Charsets.UTF_8).size <= MAX_ENCODED_BYTES

        private fun sha256(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

        /** Length-prefixed, so no rearrangement of fields can produce another confirm's digest. */
        private fun operationDigest(configurationDigest: String, encoded: String, previousEncoded: String?, expectedRevision: Long) =
            sha256(listOf(configurationDigest, encoded, previousEncoded, expectedRevision.toString())
                .joinToString("") { value -> value?.let { "${it.length}:$it" } ?: "~" })
    }
}

internal class MalformedArrangement : RuntimeException()
