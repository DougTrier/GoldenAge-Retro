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

/** Additive copied-generation upgrade; legacy birth dates remain unknown rather than invented. */
internal object SchemaSixtyThreeToSixtyFour : Migration(63, 64) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE game_library_birth (gameId TEXT NOT NULL, firstSeenMillis INTEGER NOT NULL, " +
            "birthRevision INTEGER NOT NULL, PRIMARY KEY(gameId), FOREIGN KEY(gameId) REFERENCES game_identity(gameId) " +
            "ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE TABLE game_provider_library_binding (instanceId TEXT NOT NULL, " +
            "gameItemId TEXT NOT NULL, gameId TEXT NOT NULL, bindingRevision INTEGER NOT NULL, " +
            "PRIMARY KEY(instanceId,gameItemId), FOREIGN KEY(instanceId) REFERENCES game_provider_instance(instanceId) " +
            "ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(gameId) REFERENCES game_identity(gameId) " +
            "ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_game_provider_library_binding_gameId ON game_provider_library_binding(gameId)")
        ProviderLibraryGuards.install(connection)
    }
}
