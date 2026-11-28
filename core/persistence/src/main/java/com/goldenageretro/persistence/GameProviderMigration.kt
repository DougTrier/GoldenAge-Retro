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

/** The provider-table schema boundary, shared by migration registration and recovery inventory (baseline226). */
internal object GameProviderMigration {
    const val FROM = 56
    const val TO = 57
}

/** Add empty provider-owned tables; all schema56 content and user choices remain untouched (baseline226). */
internal object SchemaFiftySixToFiftySeven : Migration(GameProviderMigration.FROM, GameProviderMigration.TO) {
    override fun migrate(connection: SQLiteConnection) {
        instances(connection)
        targets(connection)
        preferences(connection)
        receipts(connection)
    }

    private fun instances(connection: SQLiteConnection) {
        connection.execSQL("""
            CREATE TABLE game_provider_instance (
                instanceId TEXT NOT NULL, kind TEXT NOT NULL, label TEXT NOT NULL,
                configurationRevision INTEGER NOT NULL, PRIMARY KEY(instanceId))
        """.trimIndent())
    }

    private fun targets(connection: SQLiteConnection) {
        connection.execSQL("""
            CREATE TABLE game_provider_target (
                targetId TEXT NOT NULL, gameId TEXT NOT NULL, instanceId TEXT NOT NULL, itemId TEXT NOT NULL,
                observedLabel TEXT NOT NULL, locator BLOB NOT NULL, locatorDigest TEXT NOT NULL,
                configurationRevision INTEGER NOT NULL, observationRevision INTEGER NOT NULL, PRIMARY KEY(targetId),
                FOREIGN KEY(gameId) REFERENCES game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT,
                FOREIGN KEY(instanceId) REFERENCES game_provider_instance(instanceId)
                    ON UPDATE NO ACTION ON DELETE RESTRICT)
        """.trimIndent())
        connection.execSQL("""
            CREATE UNIQUE INDEX index_game_provider_target_instanceId_itemId
                ON game_provider_target(instanceId, itemId)
        """.trimIndent())
        connection.execSQL("CREATE INDEX index_game_provider_target_gameId ON game_provider_target(gameId)")
        connection.execSQL("""
            CREATE UNIQUE INDEX index_game_provider_target_targetId_gameId ON game_provider_target(targetId, gameId)
        """.trimIndent())
    }

    private fun preferences(connection: SQLiteConnection) {
        connection.execSQL("""
            CREATE TABLE game_provider_preference (
                gameId TEXT NOT NULL, targetId TEXT, identityLinkRevision INTEGER NOT NULL,
                choiceRevision INTEGER NOT NULL, PRIMARY KEY(gameId),
                FOREIGN KEY(gameId) REFERENCES game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT,
                FOREIGN KEY(targetId, gameId) REFERENCES game_provider_target(targetId, gameId)
                    ON UPDATE NO ACTION ON DELETE RESTRICT)
        """.trimIndent())
        connection.execSQL("""
            CREATE INDEX index_game_provider_preference_targetId_gameId ON game_provider_preference(targetId, gameId)
        """.trimIndent())
    }

    private fun receipts(connection: SQLiteConnection) {
        connection.execSQL("""
            CREATE TABLE game_provider_receipt (
                operationId TEXT NOT NULL, kind TEXT NOT NULL, gameId TEXT, instanceId TEXT, targetId TEXT,
                resultRevision INTEGER NOT NULL, committedAtMillis INTEGER NOT NULL, PRIMARY KEY(operationId),
                FOREIGN KEY(operationId) REFERENCES operation_receipt(operationId)
                    ON UPDATE NO ACTION ON DELETE CASCADE,
                FOREIGN KEY(gameId) REFERENCES game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT,
                FOREIGN KEY(instanceId) REFERENCES game_provider_instance(instanceId)
                    ON UPDATE NO ACTION ON DELETE RESTRICT,
                FOREIGN KEY(targetId) REFERENCES game_provider_target(targetId) ON UPDATE NO ACTION ON DELETE RESTRICT)
        """.trimIndent())
        connection.execSQL("CREATE INDEX index_game_provider_receipt_gameId ON game_provider_receipt(gameId)")
        connection.execSQL("CREATE INDEX index_game_provider_receipt_instanceId ON game_provider_receipt(instanceId)")
        connection.execSQL("CREATE INDEX index_game_provider_receipt_targetId ON game_provider_receipt(targetId)")
    }
}
