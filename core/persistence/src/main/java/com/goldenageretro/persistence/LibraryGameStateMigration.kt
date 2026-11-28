/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/** Add empty user-owned game state without editing source, browse or existing choices. */
internal object SchemaFortyOneToFortyTwo : Migration(41,42) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE library_game_state (gameId TEXT NOT NULL, favorite INTEGER, hidden INTEGER, identityLinkRevision INTEGER NOT NULL, favoriteRevision INTEGER NOT NULL, hiddenRevision INTEGER NOT NULL, stateRevision INTEGER NOT NULL, PRIMARY KEY(gameId), FOREIGN KEY(gameId) REFERENCES game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE TABLE library_game_state_epoch (id INTEGER NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(id))")
        connection.execSQL("CREATE TABLE library_game_state_receipt (operationId TEXT NOT NULL, gameId TEXT NOT NULL, digest TEXT NOT NULL, fieldKind TEXT NOT NULL, identityLinkRevision INTEGER NOT NULL, expectedFieldRevision INTEGER NOT NULL, resultFieldRevision INTEGER NOT NULL, resultStateRevision INTEGER NOT NULL, committedAtMillis INTEGER NOT NULL, encodedBytes INTEGER NOT NULL, PRIMARY KEY(operationId), FOREIGN KEY(gameId) REFERENCES game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_game_state_receipt_gameId ON library_game_state_receipt(gameId)")
        connection.execSQL("CREATE TABLE library_game_state_undo (operationId TEXT NOT NULL, gameId TEXT NOT NULL, fieldKind TEXT NOT NULL, beforeValue INTEGER, beforeFieldRevision INTEGER NOT NULL, afterFieldRevision INTEGER NOT NULL, identityLinkRevision INTEGER NOT NULL, PRIMARY KEY(operationId), FOREIGN KEY(operationId) REFERENCES undo_operation(operationId) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(gameId) REFERENCES game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_game_state_undo_gameId ON library_game_state_undo(gameId)")
        LibraryGameStateEpoch.install(connection)
    }
}
