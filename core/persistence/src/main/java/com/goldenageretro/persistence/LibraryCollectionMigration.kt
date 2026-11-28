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

/** Copied-generation additive migration only; existing source, user choices and receipt history are untouched. */
internal object SchemaSixtyTwoToSixtyThree : Migration(62, 63) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE library_collection (collectionId TEXT NOT NULL, name TEXT NOT NULL, " +
            "draftName TEXT NOT NULL, nameRevision INTEGER NOT NULL, draftRevision INTEGER NOT NULL, " +
            "revision INTEGER NOT NULL, position INTEGER NOT NULL, orderRevision INTEGER NOT NULL, " +
            "active INTEGER NOT NULL, activeRevision INTEGER NOT NULL, createdAtMillis INTEGER NOT NULL, " +
            "PRIMARY KEY(collectionId))")
        connection.execSQL("CREATE INDEX index_library_collection_position_collectionId " +
            "ON library_collection(position,collectionId)")
        connection.execSQL("CREATE TABLE library_collection_member (collectionId TEXT NOT NULL, gameId TEXT NOT NULL, " +
            "identityLinkRevision INTEGER NOT NULL, present INTEGER NOT NULL, revision INTEGER NOT NULL, " +
            "PRIMARY KEY(collectionId,gameId), FOREIGN KEY(collectionId) REFERENCES library_collection(collectionId) " +
            "ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(gameId) REFERENCES game_identity(gameId) " +
            "ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_collection_member_gameId ON library_collection_member(gameId)")
        connection.execSQL("CREATE INDEX index_library_collection_member_collectionId_present_gameId " +
            "ON library_collection_member(collectionId,present,gameId)")
        connection.execSQL("CREATE TABLE library_collection_epoch (id INTEGER NOT NULL, revision INTEGER NOT NULL, " +
            "PRIMARY KEY(id))")
        connection.execSQL("CREATE TABLE library_collection_receipt (operationId TEXT NOT NULL, collectionId TEXT NOT NULL, " +
            "digest TEXT NOT NULL, fieldKind TEXT NOT NULL, resultRevision INTEGER NOT NULL, outcome TEXT NOT NULL, " +
            "PRIMARY KEY(operationId), FOREIGN KEY(operationId) REFERENCES operation_receipt(operationId) " +
            "ON UPDATE NO ACTION ON DELETE CASCADE)")
        connection.execSQL("CREATE INDEX index_library_collection_receipt_collectionId " +
            "ON library_collection_receipt(collectionId)")
        LibraryCollectionEpoch.install(connection)
    }
}
