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

/** Copied-generation schema60 adds inspection-only selection drafts; no existing game/choice row is rewritten. */
internal object SchemaFiftyNineToSixty : Migration(59, 60) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE library_selection_context (contextId TEXT NOT NULL," +
            "specification TEXT NOT NULL,revision INTEGER NOT NULL,encodedBytes INTEGER NOT NULL,PRIMARY KEY(contextId))")
        connection.execSQL("CREATE TABLE library_selection_target (contextId TEXT NOT NULL,gameId TEXT NOT NULL," +
            "identityLinkRevision INTEGER NOT NULL,PRIMARY KEY(contextId,gameId),FOREIGN KEY(contextId) " +
            "REFERENCES library_selection_context(contextId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE TABLE library_selection_receipt (operationId TEXT NOT NULL,contextId TEXT NOT NULL," +
            "digest TEXT NOT NULL,resultRevision INTEGER NOT NULL,sequence INTEGER NOT NULL,PRIMARY KEY(operationId))")
    }
}
