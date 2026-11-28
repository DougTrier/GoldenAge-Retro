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

/** Copied-generation-only schema59: keep every legacy choice while adding revision-preserving clears and system scope. */
internal object SchemaFiftyEightToFiftyNine : Migration(58, 59) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE game_emulator_choice_new (gameId TEXT NOT NULL,routeId TEXT," +
            "revision INTEGER NOT NULL,routeFingerprint TEXT,askEveryTime INTEGER,PRIMARY KEY(gameId))")
        connection.execSQL("INSERT INTO game_emulator_choice_new(gameId,routeId,revision) " +
            "SELECT gameId,routeId,revision FROM game_emulator_choice")
        connection.execSQL("DROP TABLE game_emulator_choice")
        connection.execSQL("ALTER TABLE game_emulator_choice_new RENAME TO game_emulator_choice")
        connection.execSQL("CREATE TABLE system_emulator_choice (platformId TEXT NOT NULL,routeId TEXT," +
            "revision INTEGER NOT NULL,routeFingerprint TEXT,askEveryTime INTEGER,PRIMARY KEY(platformId))")
        connection.execSQL("CREATE TABLE launch_choice_receipt (operationId TEXT NOT NULL,digest TEXT NOT NULL," +
            "gameRevision INTEGER NOT NULL,systemRevision INTEGER NOT NULL,sequence INTEGER NOT NULL,PRIMARY KEY(operationId))")
    }
}
