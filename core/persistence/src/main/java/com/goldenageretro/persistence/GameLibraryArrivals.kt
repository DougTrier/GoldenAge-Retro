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
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import java.util.UUID

/** First canonical admission order, independent of file dates, rescans and wall-clock changes. */
@Entity(tableName = "game_library_arrival", foreignKeys = [
    ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"], childColumns = ["gameId"],
        onDelete = ForeignKey.RESTRICT)], indices = [Index(value = ["firstArrivalEpoch"])])
internal data class GameLibraryArrivalRow(@PrimaryKey val gameId: String, val firstArrivalEpoch: Long)

/** Called only after a new canonical identity insert, inside that identity owner's existing transaction. */
internal object GameLibraryArrivals {
    const val ESTIMATED_BYTES = 256L

    suspend fun recordNew(db: PooledConnection, gameId: UUID) {
        check(GameLibraryArrivalGuards.valid(db)) { "Arrival guards unavailable" }
        val epoch = checkNotNull(ProjectionEvidenceEpoch.current(db)) { "Arrival clock unavailable" }
        check(epoch > 0) { "Arrival clock exhausted" }
        db.usePrepared("INSERT INTO game_library_arrival(gameId,firstArrivalEpoch) VALUES (?,?)") {
            it.bindText(1, gameId.toString()); it.bindLong(2, epoch); it.step()
        }
        db.usePrepared("SELECT changes()") { check(it.step() && it.getLong(0) == 1L) }
        db.usePrepared("SELECT firstArrivalEpoch,typeof(firstArrivalEpoch) FROM game_library_arrival WHERE gameId=?") {
            it.bindText(1, gameId.toString())
            check(it.step() && it.getText(1) == "integer" && it.getLong(0) == epoch && !it.step())
        }
        check(GameLibraryArrivalGuards.valid(db)) { "Arrival guards changed" }
    }
}

/** Additive empty table: existing unknown local arrival stays unknown; old provider birth rows stay exact. */
private const val ARRIVAL_FROM = 69

internal object SchemaSixtyNineToSeventy : Migration(ARRIVAL_FROM, GameLibraryArrivalGuards.TO) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS `game_library_arrival` (`gameId` TEXT NOT NULL, " +
            "`firstArrivalEpoch` INTEGER NOT NULL, PRIMARY KEY(`gameId`), FOREIGN KEY(`gameId`) " +
            "REFERENCES `game_identity`(`gameId`) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_game_library_arrival_firstArrivalEpoch` " +
            "ON `game_library_arrival` (`firstArrivalEpoch`)")
        GameLibraryArrivalGuards.install(connection)
    }
}
