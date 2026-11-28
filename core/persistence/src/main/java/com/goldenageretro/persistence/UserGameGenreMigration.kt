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

/** The schema versions around the user genre tables (baseline 124), and the tables themselves. */
internal object UserGameGenreMigration {
    /** The last schema without the user genre tables. */
    const val FROM = 54

    /** The first schema with them: also where the logical fingerprint starts to include them. */
    const val TO = 55

    /** The three tables, exactly as Room creates them from [UserGameGenreRow] and its siblings. */
    val CREATE = listOf(
        "CREATE TABLE user_game_genre (gameId TEXT NOT NULL, present INTEGER NOT NULL, " +
            "catalogVersion INTEGER NOT NULL, identityLinkRevision INTEGER NOT NULL, genreRevision INTEGER NOT NULL, " +
            "committedAtMillis INTEGER NOT NULL, PRIMARY KEY(gameId), FOREIGN KEY(gameId) REFERENCES " +
            "game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT)",
        "CREATE TABLE user_game_genre_member (gameId TEXT NOT NULL, genreId TEXT NOT NULL, " +
            "PRIMARY KEY(gameId, genreId), FOREIGN KEY(gameId) REFERENCES user_game_genre(gameId) " +
            "ON UPDATE NO ACTION ON DELETE CASCADE)",
        "CREATE TABLE user_game_genre_receipt (operationId TEXT NOT NULL, gameId TEXT NOT NULL, " +
            "digest TEXT NOT NULL, identityLinkRevision INTEGER NOT NULL, expectedGenreRevision INTEGER NOT NULL, " +
            "catalogVersion INTEGER NOT NULL, present INTEGER NOT NULL, resultGenreRevision INTEGER NOT NULL, " +
            "committedAtMillis INTEGER NOT NULL, encodedBytes INTEGER NOT NULL, PRIMARY KEY(operationId), " +
            "FOREIGN KEY(operationId) REFERENCES operation_receipt(operationId) ON UPDATE NO ACTION ON DELETE CASCADE)",
    )
}

/**
 * Adds three empty tables for the user's own genre choices (baseline 124). Additive only: no existing table, row or
 * foreign-key check is touched, and no game is given a genre. Runs only in a staged generation, never in place.
 */
internal object SchemaFiftyFourToFiftyFive : Migration(UserGameGenreMigration.FROM, UserGameGenreMigration.TO) {
    override fun migrate(connection: SQLiteConnection) {
        UserGameGenreMigration.CREATE.forEach(connection::execSQL)
    }
}
