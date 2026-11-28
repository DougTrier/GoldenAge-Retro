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

/** Four additive empty tables; only copied generation65→66 is migrated. No genres are inferred or adopted. */
internal object SourceGenreMigration {
    const val FROM = 65
    const val TO = 66
    val CREATE = listOf(
        "CREATE TABLE source_genre_meta (id INTEGER NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(id))",
        "CREATE TABLE source_genre_authority (providerId TEXT NOT NULL, sourceId TEXT NOT NULL, " +
            "enabled INTEGER NOT NULL, epoch INTEGER NOT NULL, changedRevision INTEGER NOT NULL, " +
            "everConfigured INTEGER NOT NULL, PRIMARY KEY(providerId))",
        "CREATE TABLE source_game_genre (providerId TEXT NOT NULL, gameId TEXT NOT NULL, sourceEpoch INTEGER NOT NULL, " +
            "genreRevision INTEGER NOT NULL, identityLinkRevision INTEGER NOT NULL, catalogVersion INTEGER NOT NULL, " +
            "mappingVersion INTEGER NOT NULL, observedAtMillis INTEGER NOT NULL, PRIMARY KEY(providerId,gameId), " +
            "FOREIGN KEY(providerId) REFERENCES source_genre_authority(providerId) ON UPDATE NO ACTION ON DELETE RESTRICT, " +
            "FOREIGN KEY(gameId) REFERENCES game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT)",
        "CREATE INDEX index_source_game_genre_gameId ON source_game_genre(gameId)",
        "CREATE TABLE source_game_genre_member (providerId TEXT NOT NULL, gameId TEXT NOT NULL, " +
            "sourceGenreId INTEGER NOT NULL, genreId TEXT NOT NULL, PRIMARY KEY(providerId,gameId,sourceGenreId), " +
            "FOREIGN KEY(providerId,gameId) REFERENCES source_game_genre(providerId,gameId) " +
            "ON UPDATE NO ACTION ON DELETE CASCADE)",
    )
}

internal object SchemaSixtyFiveToSixtySix : Migration(SourceGenreMigration.FROM, SourceGenreMigration.TO) {
    override fun migrate(connection: SQLiteConnection) { SourceGenreMigration.CREATE.forEach(connection::execSQL) }
}
